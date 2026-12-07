package forge.ai.simulation;

import forge.ai.AiAttackController;
import forge.ai.ComputerUtilMana;
import forge.ai.RunawayLoop;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.combat.CombatUtil;
import forge.game.cost.CostPartMana;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.Trigger;
import forge.game.zone.ZoneType;

import java.util.List;
import java.util.function.Predicate;

/**
 * Aggravated Assault ("{3}{R}{R}: untap all creatures you control, and an additional combat phase and main phase") with
 * something that untaps the lands when the creatures attack or connect: Nature's Will and Sword of Feast and Famine untap them
 * on combat damage to a player, a Bear Umbra when its creature attacks. The lands pay for the next Assault, so every round of
 * attack, untap and Assault is another combat: the AI pays the Assault in its main phase while a creature that will set the
 * lands free again can attack, and the rounds go on until the opponent is dead. Recognised by what the cards do, not by their names.
 * <p>
 * It is only done where the attack is certain. A creature that untaps the lands when it deals damage has to connect, so no
 * creature of the opponent's may be able to block it (the plain attack logic then sends it), and the opponent may not be protected
 * from it (Teferi's Protection: the damage is prevented, the lands stay tapped); one that untaps them when it attacks
 * only has to be able to attack. Otherwise the lands would be tapped for an Assault and the attack might not follow. The damage
 * also has to go to a player: the attack logic sends its creatures at an opposing planeswalker unless it is going for the kill.
 */
public final class AssaultCombatPlan {
    private static final int LIMIT = 60;

    private AssaultCombatPlan() {
    }

    static SpellAbility next(final Player ai, final List<SpellAbility> candidates, final Predicate<SpellAbility> approve) {
        final forge.game.phase.PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!ph.isPlayerTurn(ai) || !ai.getGame().getStack().isEmpty() || !(ph.is(PhaseType.MAIN1) || ph.is(PhaseType.MAIN2))) {
            return null;
        }
        final Player opp = weakest(ai);
        final SpellAbility engine = opp == null ? null : engine(ai);
        if (engine == null || RunawayLoop.exceeded(engine, LIMIT) || !ComputerUtilMana.canPayManaCost(engine, ai, 0, false)
                || !freesTheLands(ai, opp)) {
            return null;
        }
        engine.setActivatingPlayer(ai);
        engine.resetTargets();
        if (approve.test(engine)) {
            VetoLog.note(ai, "assault-combat | " + engine.getHostCard().getName() + ": the lands come back in the combat");
            return engine;
        }
        return null;
    }

    private static Player weakest(final Player ai) {
        Player best = null;
        for (final Player p : ai.getOpponents()) {
            if (p.getLife() > 0 && (best == null || p.getLife() < best.getLife())) {
                best = p;
            }
        }
        return best;
    }

    /** An ability of a permanent of the AI's that untaps its creatures and adds a combat phase, for mana alone. */
    static SpellAbility engine(final Player ai) {
        for (final Card host : ai.getCardsIn(ZoneType.Battlefield)) {
            for (final SpellAbility sa : host.getSpellAbilities()) {
                final String valid = String.valueOf(sa.getParam("ValidCards"));
                if (!sa.isActivatedAbility() || sa.getApi() != ApiType.UntapAll || sa.usesTargeting() || !valid.contains("Creature")
                        || !valid.contains("YouCtrl") || valid.contains("OppCtrl") || sa.getPayCosts() == null
                        || !sa.getPayCosts().getCostParts().stream().allMatch(p -> p instanceof CostPartMana)) {
                    continue;
                }
                for (SpellAbility sub = sa.getSubAbility(); sub != null; sub = sub.getSubAbility()) {
                    if (sub.getApi() == ApiType.AddPhase && "Combat".equals(sub.getParam("ExtraPhase"))) {
                        return sa;
                    }
                }
            }
        }
        return null;
    }

    /** Whether a creature of the AI's that will untap its lands, as it attacks or when it connects, can do it now. */
    private static boolean freesTheLands(final Player ai, final Player opp) {
        for (final Card source : ai.getCardsIn(ZoneType.Battlefield)) {
            for (final Trigger t : source.getTriggers()) {
                final String mode = t.getParam("Mode");
                final boolean attacks = "Attacks".equals(mode);
                final boolean damage = ("DamageDone".equals(mode) || "DamageDoneOnce".equals(mode))
                        && "True".equals(t.getParam("CombatDamage")) && "Player".equals(t.getParam("ValidTarget"));
                if (!(attacks || damage) || !untapsLands(t)) {
                    continue;
                }
                final String valid = String.valueOf(t.getParam(attacks ? "ValidCard" : "ValidSource"));
                for (final Card c : ai.getCreaturesInPlay()) {
                    final boolean theOne = valid.contains("Self") ? c.equals(source)
                            : valid.contains("EquippedBy") ? c.getEquippedBy().contains(source) : valid.contains("Creature");
                    if (theOne && !c.isTapped() && !c.isSick() && !c.isPhasedOut() && CombatUtil.canAttack(c, opp)
                            && (attacks || !blockable(c, opp) && !AiAttackController.isDamageProtected(opp, c) && hitsAPlayer(ai))
                            && notHeldBack(ai, c)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Whether the attack logic would send the creature: a creature that can attack is not one that will, and one that is needed
     * to block (the opponent's creatures would kill the AI on the swing back without it) stays at home. Then the Assault would be
     * paid for lands that do not come back.
     */
    private static boolean notHeldBack(final Player ai, final Card c) {
        try {
            final List<Card> candidates = new forge.game.card.CardCollection();
            candidates.add(c);
            return new forge.ai.AiAttackController(ai).notNeededAsBlockers(new forge.game.card.CardCollection(), candidates).contains(c);
        } catch (final RuntimeException e) {
            return false;
        }
    }

    /**
     * Whether the attack logic would send the attack at a player. Without an all-out assault it prefers an opposing planeswalker
     * (or a battle) to the player, and combat damage to a planeswalker does not untap the lands of a Nature's Will: the Assault
     * would be paid and the lands stay tapped. Only for the damage trigger, one on attacking does not care whom the creature attacks.
     */
    private static boolean hitsAPlayer(final Player ai) {
        try {
            return new AiAttackController(ai).predictDefender() instanceof Player;
        } catch (final RuntimeException e) {
            return false;
        }
    }

    private static boolean blockable(final Card attacker, final Player opp) {
        for (final Card b : opp.getCreaturesInPlay()) {
            if (CombatUtil.canBlock(attacker, b)) {
                return true;
            }
        }
        return false;
    }

    /** Whether the trigger's abilities untap all the lands of its controller. */
    private static boolean untapsLands(final Trigger t) {
        try {
            for (SpellAbility sa = t.ensureAbility(); sa != null; sa = sa.getSubAbility()) {
                final String valid = String.valueOf(sa.getParam("ValidCards"));
                if (sa.getApi() == ApiType.UntapAll && valid.contains("Land") && valid.contains("YouCtrl")) {
                    return true;
                }
            }
        } catch (final RuntimeException e) {
            return false;
        }
        return false;
    }
}
