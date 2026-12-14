package forge.ai.simulation;

import forge.ai.RunawayLoop;
import forge.card.mana.ManaCostShard;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.cost.CostPartMana;
import forge.game.cost.CostTap;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbility;
import forge.game.zone.ZoneType;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * Aggravated Assault, and every permanent like it: "{3}{R}{R}: untap all creatures you control". With creatures that tap for
 * mana (and lands that are creatures, after a Life // Death or a Natural Affinity) the creatures make more mana than the
 * untap costs, so tap them all, pay the untap, and go round again: mana for the hand, and for the Assault an extra combat
 * phase with every round. Recognised by what the cards do, not by their names. One step at a time, like the other mana loops,
 * and only with something to spend the mana on ({@link ManaLoopPlan#goal}).
 * <ul>
 * <li><b>The loop</b>: the untapped creatures that make mana tap for it while the pool is short of the cost; when the pool pays the
 * cost (its colours too), the untap is activated.</li>
 * <li><b>The set-up</b>: a spell in the hand that makes the AI's lands creatures (all lands, a creature type in the animate) is cast
 * when the lands that are left pay the untap once, and the lands make more than it costs. The lands must have been there since
 * the turn began: a land that came this turn is summoning sick and does not tap.</li>
 * </ul>
 * Not covered: the animating modes of a Charm (Rude Awakening), and the lands that untap when damage is dealt.
 */
public final class UntapAllLoopPlan {
    private static final int LIMIT = 60;

    private UntapAllLoopPlan() {
    }

    static SpellAbility next(final Player ai, final List<SpellAbility> candidates, final Predicate<SpellAbility> approve) {
        final forge.game.phase.PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!ph.isPlayerTurn(ai) || !ai.getGame().getStack().isEmpty() || !(ph.is(PhaseType.MAIN1) || ph.is(PhaseType.MAIN2))) {
            return null;
        }
        final int goal = ManaLoopPlan.goal(ai);
        if (goal <= 0 || ai.getManaPool().totalMana() >= goal) {
            return null;
        }
        final SpellAbility untap = engine(ai);
        if (untap == null) {
            return null;
        }
        final List<Card> makers = makers(ai);
        if (!positive(ai, makers, untap)) {
            return setUp(ai, candidates, approve, untap);
        }
        if (!startable(ai, makers, untap)) {
            return null; // most of them are tapped: the first untap cannot be paid, and tapping the rest would waste them
        }
        if (ai.getManaPool().totalMana() >= ManaLoopPlan.untapCost(ai, untap) && poolHasColours(ai, untap)) {
            if (!RunawayLoop.exceeded(untap, LIMIT)) {
                untap.setActivatingPlayer(ai);
                untap.resetTargets();
                if (approve.test(untap)) {
                    VetoLog.note(ai, "untap-all-loop | " + untap.getHostCard().getName() + " pool " + ai.getManaPool().totalMana() + " of " + goal);
                    return untap;
                }
            }
            return null;
        }
        // the colour the pool lacks first, then any
        for (int pass = 0; pass < 2; pass++) {
            for (final Card c : makers) {
                final SpellAbility tap = tapForMana(c);
                if (tap == null || c.isTapped() || c.isSick() || RunawayLoop.exceeded(tap, LIMIT)
                        || pass == 0 && !makesWantedColour(ai, tap, untap)) {
                    continue;
                }
                tap.setActivatingPlayer(ai);
                if (approve.test(tap)) {
                    return tap;
                }
            }
        }
        return null;
    }

    /** An ability of a permanent of the AI's that untaps all its creatures for mana alone, or null. */
    private static SpellAbility engine(final Player ai) {
        for (final Card host : ai.getCardsIn(ZoneType.Battlefield)) {
            for (final SpellAbility sa : host.getSpellAbilities()) {
                final String valid = String.valueOf(sa.getParam("ValidCards"));
                if (sa.isActivatedAbility() && sa.getApi() == ApiType.UntapAll && !sa.usesTargeting()
                        && valid.contains("Creature") && valid.contains("YouCtrl") && !valid.contains("OppCtrl")
                        && sa.getPayCosts() != null && sa.getPayCosts().getTotalMana() != null
                        && sa.getPayCosts().getCostParts().stream().allMatch(p -> p instanceof CostPartMana)) {
                    return sa;
                }
            }
        }
        return null;
    }

    /** The creatures of the AI's that tap for mana alone. */
    private static List<Card> makers(final Player ai) {
        final List<Card> result = new ArrayList<>();
        for (final Card c : ai.getCreaturesInPlay()) {
            if (tapForMana(c) != null) {
                result.add(c);
            }
        }
        return result;
    }

    private static SpellAbility tapForMana(final Card host) {
        for (final SpellAbility sa : host.getManaAbilities()) {
            if (sa.getApi() == ApiType.Mana && sa.getPayCosts() != null && sa.getPayCosts().hasSpecificCostType(CostTap.class)
                    && sa.getPayCosts().getCostParts().size() == 1) {
                return sa;
            }
        }
        return null;
    }

    /** The creatures that can tap now make more than the untap costs, and enough of each colour of its cost. */
    private static boolean positive(final Player ai, final List<Card> makers, final SpellAbility untap) {
        int income = 0;
        final int[] sources = new int[5]; // W U B R G
        for (final Card c : makers) {
            if (c.isSick()) {
                continue;
            }
            final SpellAbility tap = tapForMana(c);
            income += ManaLoopPlan.produced(ai, c, tap);
            final int colours = ManaConversion.producedColors(tap);
            for (int i = 0; i < 5; i++) {
                if ((colours & (1 << i)) != 0) {
                    sources[i]++;
                }
            }
        }
        if (income <= ManaLoopPlan.untapCost(ai, untap)) {
            return false;
        }
        final int[] needed = new int[5];
        for (final ManaCostShard shard : untap.getPayCosts().getTotalMana()) {
            for (int i = 0; i < 5; i++) {
                if (shard.getColorMask() == (1 << i)) {
                    needed[i]++;
                }
            }
        }
        for (int i = 0; i < 5; i++) {
            if (sources[i] < needed[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether the first untap can be paid: the pool and the creatures that can tap now, not the ones that tap tomorrow. The
     * creatures that are tapped already come back with the untap, so {@link #positive} counts them and this does not.
     */
    private static boolean startable(final Player ai, final List<Card> makers, final SpellAbility untap) {
        int now = ai.getManaPool().totalMana();
        final int[] have = AuraUntapLoopPlan.inPool(ai);
        for (final Card c : makers) {
            final SpellAbility tap = tapForMana(c);
            if (tap == null || c.isTapped() || c.isSick()) {
                continue;
            }
            now += ManaLoopPlan.produced(ai, c, tap);
            final int colours = ManaConversion.producedColors(tap);
            for (int i = 0; i < 5; i++) {
                if ((colours & (1 << i)) != 0) {
                    have[i]++;
                }
            }
        }
        return now >= ManaLoopPlan.untapCost(ai, untap)
                && AuraUntapLoopPlan.lackingColours(AuraUntapLoopPlan.neededColours(untap), have) == 0;
    }

    private static boolean poolHasColours(final Player ai, final SpellAbility untap) {
        return AuraUntapLoopPlan.lackingColours(AuraUntapLoopPlan.neededColours(untap), AuraUntapLoopPlan.inPool(ai)) == 0;
    }

    /** Whether the tap makes a colour that the pool still lacks for the untap: every symbol of it counts, not just the first. */
    private static boolean makesWantedColour(final Player ai, final SpellAbility tap, final SpellAbility untap) {
        final int lacking = AuraUntapLoopPlan.lackingColours(AuraUntapLoopPlan.neededColours(untap), AuraUntapLoopPlan.inPool(ai));
        return (ManaConversion.producedColors(tap) & lacking) != 0;
    }

    // ------------------------------------------------------------------------------------------------ the set-up

    /** Whether the card turns all of its controller's lands into creatures: an animate of all lands, or a static that does. */
    static boolean animatesLands(final Card card) {
        try {
            for (final SpellAbility sa : card.getSpellAbilities()) {
                final String valid = String.valueOf(sa.getParam("ValidCards"));
                if (sa.getApi() == ApiType.AnimateAll && valid.startsWith("Land") && !valid.contains("OppCtrl")
                        && String.valueOf(sa.getParam("Types")).contains("Creature")) {
                    return true;
                }
            }
            for (final StaticAbility st : card.getStaticAbilities()) {
                if ("Continuous".equals(st.getParam("Mode")) && String.valueOf(st.getParam("Affected")).startsWith("Land")
                        && String.valueOf(st.getParam("AddType")).contains("Creature")) {
                    return true;
                }
            }
        } catch (final RuntimeException e) {
            return false;
        }
        return false;
    }

    /**
     * The spell that makes the lands creatures, when the lands left after it pay the untap once and the lands that have been
     * there since the turn began make more than it costs.
     */
    private static SpellAbility setUp(final Player ai, final List<SpellAbility> candidates, final Predicate<SpellAbility> approve,
            final SpellAbility untap) {
        int lands = 0;
        int untapped = 0;
        for (final Card c : ai.getCardsIn(ZoneType.Battlefield)) {
            if (c.isLand() && !c.isSick() && tapForMana(c) != null) {
                lands++;
                untapped += c.isTapped() ? 0 : 1;
            }
        }
        final int cost = ManaLoopPlan.untapCost(ai, untap);
        for (final SpellAbility cast : candidates) {
            final Card card = cast == null ? null : cast.getHostCard();
            if (card == null || !cast.isSpell() || !ai.equals(card.getController()) || !card.isInZone(ZoneType.Hand)
                    || card.isCreature() || !animatesLands(card)) {
                continue;
            }
            final int spellCost = cast.getPayCosts() == null || cast.getPayCosts().getTotalMana() == null ? 0
                    : cast.getPayCosts().getTotalMana().getCMC();
            if (lands <= cost || untapped - spellCost < cost) {
                continue;
            }
            cast.setActivatingPlayer(ai);
            cast.resetTargets();
            if (!RunawayLoop.exceeded(cast, LIMIT) && approve.test(cast)) {
                VetoLog.note(ai, "untap-all-loop | " + card.getName() + " makes the lands creatures for " + untap.getHostCard().getName());
                return cast;
            }
        }
        return null;
    }
}
