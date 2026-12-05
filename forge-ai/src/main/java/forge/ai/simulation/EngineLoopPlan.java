package forge.ai.simulation;

import forge.ai.RunawayLoop;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CounterEnumType;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

import java.util.List;
import java.util.function.Predicate;

/**
 * Three combos that are an engine and a payoff, not a loop of mana:
 * <ul>
 * <li><b>Leyline of the Void with Helm of Obedience.</b> The Helm mills the opponent until a creature is milled, and the
 * Leyline exiles every card instead of putting it into the graveyard, so no creature ever comes: the whole library is
 * milled for X = 1.</li>
 * <li><b>Spike Feeder with Archangel of Thune.</b> Removing a counter for two life is a counter put back on Spike Feeder by
 * the Archangel, and one more on every other creature: round and round until the Archangel is big enough to kill.</li>
 * <li><b>Aetherworks Marvel with Woodweaver's Puzzleknot.</b> Marvel needs six energy: the Puzzleknot gives three as it
 * enters, three more as it is sacrificed, and the Marvel one more for it going to the graveyard.</li>
 * </ul>
 * One step at a time, like the other plans, at an empty stack in the AI's own main phase.
 */
public final class EngineLoopPlan {
    private static final int LIMIT = 60;
    private static final String LEYLINE = "Leyline of the Void";
    private static final String HELM = "Helm of Obedience";
    private static final String FEEDER = "Spike Feeder";
    private static final String ARCHANGEL = "Archangel of Thune";
    private static final String MARVEL = "Aetherworks Marvel";
    private static final String KNOT = "Woodweaver's Puzzleknot";

    private EngineLoopPlan() {
    }

    static SpellAbility next(final Player ai, final List<SpellAbility> candidates, final Predicate<SpellAbility> approve) {
        final forge.game.phase.PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!ph.isPlayerTurn(ai) || !ai.getGame().getStack().isEmpty()
                || !(ph.is(PhaseType.MAIN1) || ph.is(PhaseType.MAIN2))) {
            return null;
        }
        final SpellAbility helm = helm(ai, candidates, approve);
        if (helm != null) {
            return helm;
        }
        final SpellAbility feeder = feeder(ai, candidates, approve);
        return feeder != null ? feeder : marvel(ai, candidates, approve);
    }

    private static Player target(final Player ai) {
        for (final Player opp : ai.getOpponents()) {
            if (opp.getLife() > 0 && !opp.getCardsIn(ZoneType.Library).isEmpty()) {
                return opp;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------------------------------------ Helm

    private static SpellAbility helm(final Player ai, final List<SpellAbility> candidates, final Predicate<SpellAbility> approve) {
        final Card helm = LoopRunner.inPlay(ai, HELM);
        final Player opp = target(ai);
        if (helm == null || opp == null || helm.isTapped() || !hasLeyline(ai)) {
            return null;
        }
        final SpellAbility mill = LoopRunner.activated(candidates, helm, ApiType.Repeat);
        if (mill == null || RunawayLoop.exceeded(mill, LIMIT)) {
            return null;
        }
        if (LoopRunner.aimedAtPlayer(ai, mill, opp) == null) {
            return null;
        }
        mill.setXManaCostPaid(1);
        if (!approve.test(mill)) {
            return null;
        }
        VetoLog.note(ai, "helm-loop | the Helm for X=1 empties a library of " + opp.getCardsIn(ZoneType.Library).size());
        return mill;
    }

    /** Whether a Leyline of the Void of the AI's is in play (an opponent's cards go to exile, not to the graveyard). */
    private static boolean hasLeyline(final Player ai) {
        return LoopRunner.inPlay(ai, LEYLINE) != null;
    }

    // ------------------------------------------------------------------------------------------------ Feeder

    private static SpellAbility feeder(final Player ai, final List<SpellAbility> candidates, final Predicate<SpellAbility> approve) {
        final Card feeder = LoopRunner.inPlay(ai, FEEDER);
        final Card angel = LoopRunner.inPlay(ai, ARCHANGEL);
        final Player opp = target(ai);
        if (feeder == null || angel == null || opp == null || feeder.getCounters(CounterEnumType.P1P1) < 1) {
            return null;
        }
        // a blocker that can legally block the Archangel stops all of its damage, however big it is, unless it tramples
        int need = opp.getLife();
        for (final Card c : opp.getCreaturesInPlay()) {
            if (c.isUntapped() && forge.game.combat.CombatUtil.canBlock(angel, c)) {
                if (!angel.hasKeyword(forge.game.keyword.Keyword.TRAMPLE)) {
                    return null; // the Archangel can not get through: no use in growing it
                }
                need += Math.max(0, c.getNetToughness());
            }
        }
        if (angel.getNetPower() >= need) {
            return null; // big enough: the attack is the AI's own
        }
        for (final SpellAbility sa : candidates) {
            if (sa == null || sa.getHostCard() != feeder || !sa.isActivatedAbility() || sa.getApi() != ApiType.GainLife
                    || RunawayLoop.exceeded(sa, LIMIT)) {
                continue;
            }
            sa.setActivatingPlayer(ai);
            sa.resetTargets();
            if (approve.test(sa)) {
                VetoLog.note(ai, "feeder-loop | Archangel at " + angel.getNetPower() + " of " + need);
                return sa;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------------------------------------ Marvel

    private static SpellAbility marvel(final Player ai, final List<SpellAbility> candidates, final Predicate<SpellAbility> approve) {
        final Card marvel = LoopRunner.inPlay(ai, MARVEL);
        if (marvel == null || ai.getCardsIn(ZoneType.Library).isEmpty()) {
            return null;
        }
        final int energy = ai.getCounters(CounterEnumType.ENERGY);
        if (energy >= 6) {
            if (marvel.isTapped()) {
                return null;
            }
            final SpellAbility peek = LoopRunner.activated(candidates, marvel, ApiType.PeekAndReveal);
            if (peek != null && !RunawayLoop.exceeded(peek, LIMIT)) {
                peek.setActivatingPlayer(ai);
                peek.resetTargets();
                if (approve.test(peek)) {
                    VetoLog.note(ai, "marvel-loop | six energy: the Marvel");
                    return peek;
                }
            }
            return null;
        }
        final Card knot = LoopRunner.inPlay(ai, KNOT);
        if (knot != null) {
            // sacrificed: three energy, and one more from the Marvel for it going to the graveyard
            for (final SpellAbility sa : candidates) {
                if (sa != null && sa.getHostCard() == knot && sa.isActivatedAbility() && sa.getApi() == ApiType.GainLife
                        && !RunawayLoop.exceeded(sa, LIMIT)) {
                    sa.setActivatingPlayer(ai);
                    sa.resetTargets();
                    if (approve.test(sa)) {
                        VetoLog.note(ai, "marvel-loop | the Puzzleknot is sacrificed, energy " + energy);
                        return sa;
                    }
                }
            }
            return null;
        }
        if (LoopRunner.inHand(ai, KNOT)) {
            final SpellAbility cast = LoopRunner.castFromHand(ai, candidates, KNOT);
            if (cast != null) {
                cast.setActivatingPlayer(ai);
                cast.resetTargets();
                if (approve.test(cast)) {
                    VetoLog.note(ai, "marvel-loop | the Puzzleknot comes in for three energy");
                    return cast;
                }
            }
        }
        return null;
    }
}
