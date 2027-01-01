package forge.ai.simulation;

import forge.ai.RunawayLoop;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.combat.CombatUtil;
import forge.game.cost.CostPartMana;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.Trigger;
import forge.game.zone.ZoneType;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * A permanent that pumps and untaps the creatures of its controller whenever they cast a noncreature spell (Jeskai Ascendancy), with a
 * spell that gives a creature "{T}: return target nonland permanent to its owner's hand" (Retraction Helix) and a permanent that costs
 * nothing to cast again (Ornithopter, Tormod's Crypt):
 * <ol>
 * <li>the creature taps to return the free permanent to hand;</li>
 * <li>the free permanent is cast again: the pump and the untap trigger, and the creature is ready once more.</li>
 * </ol>
 * Round and round, each time with +1/+1 on every creature, until the best attacker is big enough for the opponent's life. Recognised by what
 * the cards do, not by their names. Nothing is done in the second main phase, and the library is never looted below a few cards.
 */
public final class AscendancyPlan {
    private static final int LIMIT = 60;
    private static final int BLOCKED_LIMIT = 12;
    private static final int LIBRARY_FLOOR = 8;

    private AscendancyPlan() {
    }

    static SpellAbility next(final Player ai, final List<SpellAbility> candidates, final Predicate<SpellAbility> approve) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!ph.isPlayerTurn(ai) || !ai.getGame().getStack().isEmpty() || !ph.is(PhaseType.MAIN1)
                || ai.getCardsIn(ZoneType.Library).size() < LIBRARY_FLOOR || !hasEngine(ai)) {
            return null;
        }
        Player opp = null;
        for (final Player p : ai.getOpponents()) {
            if (p.getLife() > 0 && (opp == null || p.getLife() < opp.getLife())) {
                opp = p;
            }
        }
        final Card attacker = bestAttacker(ai, opp);
        if (opp == null || attacker == null) {
            return null;
        }
        int limit = enoughPower(attacker, opp) ? 0 : blockedByAny(attacker, opp) ? BLOCKED_LIMIT : LIMIT;
        // big enough but tapped (it has just bounced the artifact): the next cast of the artifact untaps it, so that one is still due
        final boolean finishing = limit == 0 && attacker.isTapped();
        if (limit == 0 && !finishing) {
            return null; // big enough and ready: the attack is the AI's own
        }
        if (finishing) {
            limit = LIMIT;
        }
        final Card free = freePermanent(ai);
        final SpellAbility bounce = free == null || finishing ? null : bounce(ai, candidates, free);
        if (bounce != null) {
            final SpellAbility step = LoopRunner.aimed(ai, bounce, free, approve, limit);
            if (step != null) {
                VetoLog.note(ai, "ascendancy-loop | " + bounce.getHostCard().getName() + " returns " + free.getName());
                return step;
            }
        }
        for (final SpellAbility sa : candidates) {
            if (freeSpell(ai, sa) && (grantedBounce(ai, sa.getHostCard()) || helix(ai, candidates) != null) && !RunawayLoop.exceeded(sa, limit)) {
                sa.setActivatingPlayer(ai);
                sa.resetTargets();
                if (approve.test(sa)) {
                    VetoLog.note(ai, "ascendancy-loop | " + sa.getHostCard().getName() + " cast for nothing");
                    return sa;
                }
            }
        }
        final SpellAbility helix = free == null && !hasFreeSpellInHand(ai, candidates) ? null : helix(ai, candidates);
        if (helix != null && bounce == null && !finishing) {
            final Card creature = untappedCreature(ai);
            final SpellAbility step = creature == null ? null : LoopRunner.aimed(ai, helix, creature, approve, limit);
            if (step != null) {
                VetoLog.note(ai, "ascendancy-loop | " + helix.getHostCard().getName() + " on " + creature.getName());
                return step;
            }
        }
        return null;
    }

    /** A permanent of the AI's that pumps and untaps its creatures as it casts a noncreature spell. */
    private static boolean hasEngine(final Player ai) {
        for (final Card c : ai.getCardsIn(ZoneType.Battlefield)) {
            try {
                for (final Trigger t : c.getTriggers()) {
                    if (!"SpellCast".equals(t.getParam("Mode")) || !String.valueOf(t.getParam("ValidCard")).contains("nonCreature")
                            || !"You".equals(t.getParam("ValidActivatingPlayer"))) {
                        continue;
                    }
                    boolean pumps = false;
                    boolean untaps = false;
                    for (SpellAbility sa = t.ensureAbility(); sa != null; sa = sa.getSubAbility()) {
                        pumps |= sa.getApi() == ApiType.PumpAll;
                        untaps |= sa.getApi() == ApiType.UntapAll;
                    }
                    if (pumps && untaps) {
                        return true;
                    }
                }
            } catch (final RuntimeException e) {
                continue;
            }
        }
        return false;
    }

    /** A spell that gives a creature "{T}: return target nonland permanent to its owner's hand", in the AI's hand. */
    private static SpellAbility helix(final Player ai, final List<SpellAbility> candidates) {
        for (final SpellAbility sa : candidates) {
            final Card host = sa == null ? null : sa.getHostCard();
            if (host == null || !sa.isSpell() || !host.isInZone(ZoneType.Hand) || !ai.equals(host.getController())
                    || sa.getApi() != ApiType.Animate || !sa.usesTargeting() || !sa.hasParam("Abilities")) {
                continue;
            }
            final String ability = host.getSVar(sa.getParam("Abilities"));
            if (ability.startsWith("AB$ ChangeZone") && ability.contains("Destination$ Hand") && ability.contains("Cost$ T")) {
                return sa;
            }
        }
        return null;
    }

    /** Whether a creature of the AI's has the ability to return a nonland permanent to hand for a tap alone, tapped or not. */
    private static boolean grantedBounce(final Player ai, final Card free) {
        for (final Card c : ai.getCreaturesInPlay()) {
            for (final SpellAbility sa : c.getSpellAbilities()) {
                if (isBounce(ai, sa, free)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The ability returns a nonland permanent for a tap alone, and the free artifact is among the permanents it may target. */
    private static boolean isBounce(final Player ai, final SpellAbility sa, final Card free) {
        if (!returnsForATap(sa) || sa.getTargetRestrictions() == null || free == null) {
            return false;
        }
        if (free.isInZone(ZoneType.Battlefield)) {
            // the whole targeting check: valid targets, zone, shroud, controller restrictions
            sa.setActivatingPlayer(ai);
            sa.resetTargets();
            return sa.canTarget(free);
        }
        // an artifact still in hand can not be targeted yet: what its type allows is all that can be checked
        for (final String valid : sa.getTargetRestrictions().getValidTgts()) {
            if (free.isValid(valid, ai, sa.getHostCard(), sa)) {
                return true;
            }
        }
        return false;
    }

    private static boolean returnsForATap(final SpellAbility sa) {
        return sa.isActivatedAbility() && sa.getApi() == ApiType.ChangeZone && "Hand".equals(sa.getParam("Destination"))
                && "Battlefield".equals(sa.getParam("Origin")) && sa.usesTargeting() && sa.getPayCosts().hasTapCost()
                && sa.getPayCosts().getCostParts().size() == 1;
    }

    /** The untapped creature's ability to return a nonland permanent to hand for a tap alone (what the spell gave it). */
    private static SpellAbility bounce(final Player ai, final List<SpellAbility> candidates, final Card free) {
        for (final SpellAbility sa : candidates) {
            final Card host = sa == null ? null : sa.getHostCard();
            if (host != null && host.isCreature() && host.isInZone(ZoneType.Battlefield) && ai.equals(host.getController())
                    && host.isUntapped() && !host.isSick() && isBounce(ai, sa, free)) {
                return sa;
            }
        }
        return null;
    }

    /** Whether the ability costs nothing at all: no mana, nothing else. */
    private static boolean costsNothing(final SpellAbility sa) {
        if (sa == null || sa.getPayCosts() == null || sa.getPayCosts().hasXInAnyCostPart()) {
            return false;
        }
        return sa.getPayCosts().getCostParts().stream().allMatch(p -> p instanceof CostPartMana)
                && sa.getPayCosts().getTotalMana().isZero();
    }

    /** A noncreature, nonland permanent in play that costs nothing to cast again and does nothing as it enters. */
    private static Card freePermanent(final Player ai) {
        for (final Card c : ai.getCardsIn(ZoneType.Battlefield)) {
            if (!c.isToken() && !c.isCreature() && !c.isLand() && c.getCMC() == 0 && c.getTriggers().isEmpty()
                    && c.getFirstSpellAbility() != null && c.getFirstSpellAbility().isSpell() && costsNothing(c.getFirstSpellAbility())) {
                return c;
            }
        }
        return null;
    }

    private static boolean freeSpell(final Player ai, final SpellAbility sa) {
        final Card host = sa == null ? null : sa.getHostCard();
        return host != null && sa.isSpell() && !sa.isLandAbility() && host.isInZone(ZoneType.Hand) && ai.equals(host.getController())
                && !host.isCreature() && !host.isLand() && host.getCMC() == 0 && host.getTriggers().isEmpty() && costsNothing(sa);
    }

    private static boolean hasFreeSpellInHand(final Player ai, final List<SpellAbility> candidates) {
        for (final SpellAbility sa : candidates) {
            if (freeSpell(ai, sa)) {
                return true;
            }
        }
        return false;
    }

    private static Card untappedCreature(final Player ai) {
        Card best = null;
        for (final Card c : ai.getCreaturesInPlay()) {
            if (c.isUntapped() && !c.isSick() && (best == null || c.getNetPower() > best.getNetPower())) {
                best = c;
            }
        }
        return best;
    }

    /** The strongest creature that can attack the opponent: one that is tapped just now counts, the next Ascendancy trigger untaps it. */
    private static Card bestAttacker(final Player ai, final Player opp) {
        Card best = null;
        for (final Card c : ai.getCreaturesInPlay()) {
            if (!c.isPhasedOut() && !CombatUtil.isAttackerSick(c, opp) && CombatUtil.canAttackNextTurn(c, opp)
                    && (best == null || c.getNetPower() > best.getNetPower())) {
                best = c;
            }
        }
        return best;
    }

    private static List<Card> blockers(final Card attacker, final Player opp) {
        final List<Card> list = new ArrayList<>();
        for (final Card c : opp.getCreaturesInPlay()) {
            if (c.isUntapped() && CombatUtil.canBlock(attacker, c)) {
                list.add(c);
            }
        }
        return list;
    }

    private static boolean blockedByAny(final Card attacker, final Player opp) {
        return !blockers(attacker, opp).isEmpty() && !attacker.hasKeyword(Keyword.TRAMPLE);
    }

    /** Whether the attacker kills as it is: no blocker can stop it, or it tramples over all of them. */
    private static boolean enoughPower(final Card attacker, final Player opp) {
        int need = opp.getLife();
        if (blockedByAny(attacker, opp)) {
            return false;
        }
        for (final Card blocker : blockers(attacker, opp)) {
            need += Math.max(0, blocker.getNetToughness());
        }
        return attacker.getNetPower() >= need;
    }
}
