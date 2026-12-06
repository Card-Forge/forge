package forge.ai.ability;

import forge.ai.*;
import forge.game.Game;
import forge.game.GameObject;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CardPredicates;
import forge.game.combat.CombatUtil;
import forge.game.combat.Combat;
import forge.game.cost.Cost;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

import java.util.ArrayList;
import java.util.Arrays;
import forge.game.cost.CostPart;
import forge.game.cost.CostPartMana;
import forge.card.mana.ManaCost;
import java.util.HashMap;
import java.util.Map;
import java.util.List;

public class PumpAllAi extends PumpAiBase {

    /* (non-Javadoc)
     * @see forge.card.abilityfactory.SpellAiLogic#canPlayAI(forge.game.player.Player, java.util.Map, forge.card.spellability.SpellAbility)
     */
    @Override
    protected AiAbilityDecision checkApiLogic(final Player ai, final SpellAbility sa) {
        final Card source = sa.getHostCard();
        final Game game = ai.getGame();
        final Combat combat = game.getCombat();
        final Cost abCost = sa.getPayCosts();
        final String logic = sa.getParamOrDefault("AILogic", "");

        if (logic.equals("UntapCombatTrick")) {
            PhaseHandler ph = ai.getGame().getPhaseHandler();
            if (!(ph.is(PhaseType.COMBAT_DECLARE_BLOCKERS, ai)
                    || (!ph.isPlayerTurn(ai) && ph.is(PhaseType.COMBAT_DECLARE_ATTACKERS)))) {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
        }

        if (abCost != null && source.hasSVar("AIPreference")) {
            if (!ComputerUtilCost.checkSacrificeCost(ai, abCost, source, sa, true)) {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
        }
        
        final Player opp = ai.getStrongestOpponent();

        if (sa.usesTargeting()) {
            if (sa.canTarget(opp) && sa.isCurse()) {
                sa.resetTargets();
                sa.getTargets().add(opp);
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }

            if (sa.canTarget(ai) && !sa.isCurse()) {
                sa.resetTargets();
                sa.getTargets().add(ai);
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }
        }

        final int power = AbilityUtils.calculateAmount(source, sa.getParam("NumAtt"), sa);
        final int defense = AbilityUtils.calculateAmount(source, sa.getParam("NumDef"), sa);
        final List<String> keywords = sa.hasParam("KW") ? Arrays.asList(sa.getParam("KW").split(" & ")) : new ArrayList<>();
        final PhaseType phase = game.getPhaseHandler().getPhase();

        final String valid = sa.getParamOrDefault("ValidCards", "");

        CardCollection comp = CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), valid, source.getController(), source, sa);
        CardCollection human = CardLists.getValidCards(opp.getCardsIn(ZoneType.Battlefield), valid, source.getController(), source, sa);

        if (sa.isCurse()) {
            if (defense < 0) { // try to destroy creatures
                comp = CardLists.filter(comp, c -> {
                    if (c.getNetToughness() <= -defense) {
                        return true; // can kill indestructible creatures
                    }
                    return ComputerUtilCombat.getDamageToKill(c, false) <= -defense && !c.hasKeyword(Keyword.INDESTRUCTIBLE);
                }); // leaves all creatures that will be destroyed
                human = CardLists.filter(human, c -> {
                    if (c.getNetToughness() <= -defense) {
                        return true; // can kill indestructible creatures
                    }
                    return ComputerUtilCombat.getDamageToKill(c, false) <= -defense && !c.hasKeyword(Keyword.INDESTRUCTIBLE);
                }); // leaves all creatures that will be destroyed
            } // -X/-X end
            else if (power < 0) { // -X/-0
                if (phase.isAfter(PhaseType.COMBAT_DECLARE_BLOCKERS)
                        || phase.isBefore(PhaseType.COMBAT_DECLARE_ATTACKERS)
                        || game.getPhaseHandler().isPlayerTurn(sa.getActivatingPlayer())
                        || game.getReplacementHandler().isPreventCombatDamageThisTurn()) {
                    return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                }
                int totalPower = 0;
                for (Card c : human) {
                    if (combat == null || !combat.isAttacking(c)) {
                        continue;
                    }
                    totalPower += Math.min(c.getNetPower(), power * -1);
                    if (phase == PhaseType.COMBAT_DECLARE_BLOCKERS && combat.isUnblocked(c)) {
                        if (ComputerUtilCombat.lifeInDanger(sa.getActivatingPlayer(), combat)) {
                            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                        }
                        totalPower += Math.min(c.getNetPower(), power * -1);
                    }
                    if (totalPower >= power * -2) {
                        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                    }
                }
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            } // -X/-0 end
            
            if (comp.isEmpty() && ComputerUtil.activateForCost(sa, ai)) {
            	return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }

            // evaluate both lists and pass only if human creatures are more valuable
            boolean result = (ComputerUtilCard.evaluateCreatureList(comp) + 200) < ComputerUtilCard.evaluateCreatureList(human);
            return result ? new AiAbilityDecision(100, AiPlayDecision.WillPlay) : new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        } // end Curse

        // before the stack is looked at: a spell cast from an ability that is still resolving (Discover) has that ability on the stack
        if (!sa.isCurse() && lethalWithPump(ai, comp, sa, defense, power, keywords)) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay); // the attack that follows is lethal: worth it, even for free
        }

        if (!game.getStack().isEmpty()) {
            boolean result = pumpAgainstRemoval(ai, sa, comp);
            return result ? new AiAbilityDecision(100, AiPlayDecision.WillPlay) : new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        boolean result = ai.getCreaturesInPlay().anyMatch(c -> c.isValid(valid, source.getController(), source, sa)
                && ComputerUtilCard.shouldPumpCard(ai, sa, c, defense, power, keywords));
        if (!result && sa.isSpell() && sa.getHostCard().hasKeyword(Keyword.CASCADE)
                && (!(ai.getController() instanceof PlayerControllerAi)
                || ((PlayerControllerAi) ai.getController()).getAi().deckPlan(ai).combos.mayCascadeForTheFreeSpell(ai))) {
            // the free spell from cascade is worth the mana even when nothing is there to pump (Violent Outburst, #4210),
            // unless the deck plan keeps its cascade spells for the right moment (Living End)
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }
        return result ? new AiAbilityDecision(100, AiPlayDecision.WillPlay) : new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
    }

    /** One creature of the AI as an attacker of the pumped army. */
    private static final class Attacker {
        final Card pumped;
        final int damage;
        final int tax; // mana that it costs to attack with it (Ghostly Prison, Propaganda), 0 for most
        final int minBlockers; // 2 for menace
        final List<Card> blockers;

        Attacker(final Card pumped, final int damage, final int tax, final int minBlockers, final List<Card> blockers) {
            this.minBlockers = minBlockers;
            this.pumped = pumped;
            this.damage = damage;
            this.tax = tax;
            this.blockers = blockers;
        }
    }

    /** How many attackers a creature can block: one, one more for each "can block an additional creature", any number. */
    private static int blockingCapacity(final Card blocker) {
        return blocker.canBlockAny() ? Integer.MAX_VALUE : 1 + blocker.canBlockAdditional();
    }

    /**
     * The mana it costs to attack the opponent with this creature, -1 when it cannot be paid for by what the AI has: a cost that is
     * not plain generic mana (life, sacrifice, coloured mana) is not counted on.
     */
    private static int attackTax(final Player ai, final Card c, final Player opp) {
        final Cost cost = CombatUtil.getAttackCost(ai.getGame(), c, opp);
        if (cost == null || cost.isFree()) {
            return 0;
        }
        for (final CostPart part : cost.getCostParts()) {
            if (!(part instanceof CostPartMana) || ((CostPartMana) part).getMana().countX() > 0) {
                return -1;
            }
        }
        final ManaCost mana = cost.getTotalMana();
        return mana.isPureGeneric() ? mana.getCMC() : -1;
    }

    /**
     * Whether the creatures of the AI, with this pump, kill an opponent in an attack now: before combat on the AI's own turn. The
     * pumps are judged one creature at a time elsewhere, and a keyword for all of them (Akroma's Will: flying, vigilance, double
     * strike; or protection from each colour) is worth nothing to any one of them and everything to the whole army.
     * <p>
     * The attack has to be one that can be made: each attacker's tax (Ghostly Prison) is paid from the mana that is left after
     * the spell itself (none when it is cast for free), the attackers that fit first by damage. The opponent blocks as much as
     * the blockers can: one attacker for a blocker, more for one that can block additional creatures or any number of them, the
     * biggest attacker first and the blocker that fits the fewest attackers first. An attacker with trample still gets through
     * what its blocker cannot take. The numbers only ever err towards "not lethal".
     * Public so that the scenarios can ask it directly: a spell that the AI casts for another reason hides what this says.
     */
    public static boolean lethalWithPump(final Player ai, final List<Card> mine, final SpellAbility sa, final int defense,
                                          final int power, final List<String> keywords) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!ph.isPlayerTurn(ai) || !ph.getPhase().isBefore(PhaseType.COMBAT_DECLARE_ATTACKERS)) {
            return false;
        }
        // an opponent's spell or ability on the stack may answer the pump (a Fog, removal): wait for it; the AI's own ability
        // that is resolving (Discover, a cascade) is what casts this spell
        for (final forge.game.spellability.SpellAbilityStackInstance si : ai.getGame().getStack()) {
            if (si.getSpellAbility().getActivatingPlayer() != null && si.getSpellAbility().getActivatingPlayer().isOpponentOf(ai)) {
                return false;
            }
        }
        // what the spell or ability costs comes out of what the attack taxes can use: the mana of the ability, of a flashback or
        // foretell cost, whatever way it is cast; only a spell that an effect lets the AI cast (Discover, cascade) is taken to be free
        int budget = ComputerUtilMana.getAvailableManaEstimate(ai);
        final SpellAbility root = sa.getRootAbility();
        if (!root.isCastFromPlayEffect() && root.getPayCosts() != null) {
            budget -= root.getPayCosts().getTotalMana().getCMC();
        }
        budget = Math.max(0, budget); // attackers that cost nothing to attack with attack whatever is left
        for (final Player opp : ai.getOpponents()) {
            if (opp.getLife() <= 0 || !opp.canLoseLife()) {
                continue;
            }
            final List<Card> blockers = new ArrayList<>(opp.getCreaturesInPlay());
            final List<Attacker> attackers = new ArrayList<>();
            for (final Card c : mine) {
                if (!c.isCreature() || !CombatUtil.canAttack(c, opp)) {
                    continue;
                }
                final int tax = attackTax(ai, c, opp);
                if (tax < 0) {
                    continue; // its attack cost cannot be paid for
                }
                final Card pumped = ComputerUtilCard.getPumpedCreature(ai, sa, c, defense, power, keywords);
                final int damage = ComputerUtilCombat.damageIfUnblocked(pumped, opp, null, true);
                if (damage > 0) {
                    attackers.add(new Attacker(pumped, damage, tax, CombatUtil.getMinNumBlockersForAttacker(pumped, opp), CardLists.filter(blockers, CardPredicates.possibleBlockers(pumped))));
                }
            }
            attackers.sort((x, y) -> y.damage - x.damage);
            // the attackers whose taxes the mana pays for, biggest first
            final List<Attacker> attacking = new ArrayList<>();
            int left = budget;
            for (final Attacker a : attackers) {
                if (a.tax <= left) {
                    left -= a.tax;
                    attacking.add(a);
                }
            }
            if (damageThrough(attacking, blockers) >= opp.getLife()) {
                return true;
            }
        }
        return false;
    }

    /**
     * The damage that these attackers (biggest first) get through these blockers. An attacker is blocked by as many creatures as
     * it takes: at least what it needs to be blocked at all (two for menace, and when fewer are left it is not blocked), and for
     * a trampler as many as it takes to take all of its damage. Each blocker has its capacity to share between the attackers.
     */
    private static int damageThrough(final List<Attacker> attackers, final List<Card> blockers) {
        final Map<Card, Integer> room = new HashMap<>();
        for (final Card b : blockers) {
            room.put(b, blockingCapacity(b));
        }
        int total = 0;
        for (int i = 0; i < attackers.size(); i++) {
            final Attacker a = attackers.get(i);
            final boolean trample = a.pumped.hasKeyword(Keyword.TRAMPLE);
            final List<Card> free = new ArrayList<>();
            for (final Card b : a.blockers) {
                if (room.get(b) > 0) {
                    free.add(b);
                }
            }
            final int needed = Math.max(1, a.minBlockers);
            if (free.size() < needed) {
                total += a.damage; // it cannot be blocked: too few blockers are left for it
                continue;
            }
            if (trample) {
                free.sort((x, y) -> y.getNetToughness() - x.getNetToughness());
            } else {
                // the blockers that fit the fewest of the attackers still to come go first, the sturdier ones on a tie
                final Map<Card, Integer> flex = new HashMap<>();
                for (final Card b : free) {
                    int n = 0;
                    for (int j = i + 1; j < attackers.size(); j++) {
                        n += attackers.get(j).blockers.contains(b) ? 1 : 0;
                    }
                    flex.put(b, n);
                }
                free.sort((x, y) -> flex.get(x).equals(flex.get(y)) ? y.getNetToughness() - x.getNetToughness() : flex.get(x) - flex.get(y));
            }
            int absorbed = 0;
            for (int k = 0; k < free.size() && (k < needed || trample && absorbed < a.damage); k++) {
                final Card b = free.get(k);
                absorbed += Math.max(0, b.getNetToughness());
                if (room.get(b) != Integer.MAX_VALUE) {
                    room.put(b, room.get(b) - 1);
                }
            }
            if (trample) {
                total += Math.max(0, a.damage - absorbed);
            }
        }
        return total;
    }

    @Override
    public AiAbilityDecision chkDrawback(Player aiPlayer, SpellAbility sa) {
        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    @Override
    protected AiAbilityDecision doTriggerNoCost(Player ai, SpellAbility sa, boolean mandatory) {
        // it might help so take it
        if (!sa.usesTargeting() && !sa.isCurse() && sa.hasParam("ValidCards") && sa.getParam("ValidCards").contains("YouCtrl")) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }

        // important to call canPlay first so targets are added if needed
        AiAbilityDecision decision = canPlay(ai, sa);
        if (mandatory && !decision.decision().willingToPlay()) {
            return new AiAbilityDecision(50, AiPlayDecision.MandatoryPlay);
        }
        return decision;
    }

    boolean pumpAgainstRemoval(Player ai, SpellAbility sa, List<Card> comp) {
        final List<GameObject> objects = ComputerUtil.predictThreatenedObjects(sa.getActivatingPlayer(), sa, true);
        for (final Card c : comp) {
            if (objects.contains(c)) {
                return true;
            }
        }
        return false;
    }
}
