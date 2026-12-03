package forge.ai;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import org.testng.annotations.Test;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertTrue;

import forge.ai.simulation.FlatMcTestBase;
import forge.ai.ability.TapAi;
import forge.card.mana.ManaAtom;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.replacement.ReplacementEffect;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * LandPlanner (PR #12508): which land to play so that the hand can be cast as early as the colours allow.
 * <p>
 * Part 1 tests the arithmetic with hand-made sources and spells (no game, no cards): payment matching and the
 * schedule score. Part 2 reads sources off real cards. Part 3 asks the planner for real decisions.
 * The planner must stay a refinement: it answers only when one land is clearly better and otherwise returns null.
 */
public class LandPlannerTest extends FlatMcTestBase {
    private static final byte W = ManaAtom.WHITE, U = ManaAtom.BLUE, B = ManaAtom.BLACK, R = ManaAtom.RED,
            G = ManaAtom.GREEN, C = ManaAtom.COLORLESS;
    private static final double[] NO_DEMAND = new double[5];

    private static LandPlanner.Src src(final int mask, final int from) {
        return new LandPlanner.Src((byte) mask, from);
    }

    private static LandPlanner.Spell spell(final double weight, final int generic, final int... coloured) {
        final byte[] arr = new byte[coloured.length];
        for (int i = 0; i < arr.length; i++) {
            arr[i] = (byte) coloured[i];
        }
        return new LandPlanner.Spell("test", arr, generic, weight);
    }

    private static List<byte[]> costs(final int... masks) {
        final List<byte[]> out = new ArrayList<>();
        for (final int m : masks) {
            out.add(new byte[] { (byte) m });
        }
        return out;
    }

    // ===================================================================================== canPay

    @Test
    public void canPayOneColouredPip() {
        assertTrue(LandPlanner.canPay(costs(R), 0, Arrays.asList(src(R, 0))));
        assertFalse(LandPlanner.canPay(costs(R), 0, Arrays.asList(src(G, 0))), "wrong colour");
        assertFalse(LandPlanner.canPay(costs(R), 0, Collections.<LandPlanner.Src>emptyList()), "no source");
    }

    @Test
    public void colourlessSourceCannotPayAColouredPip() {
        assertFalse(LandPlanner.canPay(costs(R), 0, Arrays.asList(src(C, 0))));
        assertTrue(LandPlanner.canPay(costs(), 1, Arrays.asList(src(C, 0))), "but it pays generic mana");
    }

    @Test
    public void aDualLandPaysOnlyOneOfItsColoursAtATime() {
        final List<LandPlanner.Src> oneDual = Arrays.asList(src(R | G, 0));
        assertTrue(LandPlanner.canPay(costs(R), 0, oneDual));
        assertTrue(LandPlanner.canPay(costs(G), 0, oneDual));
        assertFalse(LandPlanner.canPay(costs(R, G), 0, oneDual), "{R}{G} needs two sources, a dual land is one");
    }

    @Test
    public void twoDualLandsCanPayTwoColours() {
        assertTrue(LandPlanner.canPay(costs(R, G), 0, Arrays.asList(src(R | G, 0), src(R | G, 0))));
    }

    @Test
    public void matchingFindsTheAssignmentThatWorks() {
        // R/G dual and a Forest for {R}{G}: the dual must pay R although it could also pay G
        assertTrue(LandPlanner.canPay(costs(R, G), 0, Arrays.asList(src(R | G, 0), src(G, 0))));
        // the other order must work as well
        assertTrue(LandPlanner.canPay(costs(R, G), 0, Arrays.asList(src(G, 0), src(R | G, 0))));
        // R/G dual and a Mountain for {G}{G}: only one G source exists
        assertFalse(LandPlanner.canPay(costs(G, G), 0, Arrays.asList(src(R | G, 0), src(R, 0))));
    }

    @Test
    public void hybridPipIsPaidByEitherColour() {
        final List<byte[]> hybrid = new ArrayList<>();
        hybrid.add(new byte[] { (byte) (G | W) });
        assertTrue(LandPlanner.canPay(hybrid, 0, Arrays.asList(src(W, 0))));
        assertTrue(LandPlanner.canPay(hybrid, 0, Arrays.asList(src(G, 0))));
        assertFalse(LandPlanner.canPay(hybrid, 0, Arrays.asList(src(B, 0))));
    }

    @Test
    public void genericManaUsesWhatTheColouredPartsLeaveOver() {
        // {2}{R}: the Mountain pays R, two other sources pay the generic part
        assertTrue(LandPlanner.canPay(costs(R), 2, Arrays.asList(src(R, 0), src(G, 0), src(U, 0))));
        // the same three sources cannot pay {3}{R}
        assertFalse(LandPlanner.canPay(costs(R), 3, Arrays.asList(src(R, 0), src(G, 0), src(U, 0))));
        // the only red source cannot be used for both the pip and the generic mana
        assertFalse(LandPlanner.canPay(costs(R), 1, Arrays.asList(src(R, 0))));
    }

    @Test
    public void severalSpellsMustShareTheSources() {
        // {R} and {R} with one Mountain: not together
        assertFalse(LandPlanner.canPay(costs(R, R), 0, Arrays.asList(src(R, 0), src(G, 0))));
        assertTrue(LandPlanner.canPay(costs(R, R), 0, Arrays.asList(src(R, 0), src(R, 0))));
    }

    // ===================================================================================== score (the schedule)

    @Test
    public void spellIsWorthItsWeightTimesTheDecayOfTheTurnItIsCastOn() {
        final List<LandPlanner.Spell> bolt = Arrays.asList(spell(100, 0, R));
        assertEquals(LandPlanner.score(Arrays.asList(src(R, 0)), bolt, NO_DEMAND), 100.0, 1e-9, "this turn");
        assertEquals(LandPlanner.score(Arrays.asList(src(R, 1)), bolt, NO_DEMAND), 70.0, 1e-9, "next turn");
        assertEquals(LandPlanner.score(Arrays.asList(src(R, 2)), bolt, NO_DEMAND), 50.0, 1e-9, "the turn after");
        assertEquals(LandPlanner.score(Arrays.asList(src(R, 3)), bolt, NO_DEMAND), 0.0, 1e-9, "beyond the horizon");
        assertEquals(LandPlanner.score(Arrays.asList(src(G, 0)), bolt, NO_DEMAND), 0.0, 1e-9, "wrong colour: never");
    }

    @Test
    public void aLandThatEntersTappedCostsTheTurn() {
        final List<LandPlanner.Spell> bolt = Arrays.asList(spell(100, 0, R));
        final double untapped = LandPlanner.score(Arrays.asList(src(R, 0)), bolt, NO_DEMAND);
        final double tapped = LandPlanner.score(Arrays.asList(src(R, 1)), bolt, NO_DEMAND);
        assertTrue(untapped - tapped >= LandPlanner.MIN_MARGIN, "the planner must be able to see the difference");
    }

    @Test
    public void twoSpellsOnOneSourceAreCastOnDifferentTurns() {
        final List<LandPlanner.Spell> two = Arrays.asList(spell(100, 0, R), spell(80, 0, R));
        assertEquals(LandPlanner.score(Arrays.asList(src(R, 0)), two, NO_DEMAND), 100 + 80 * 0.7, 1e-9,
                "one Mountain: the second {R} spell waits a turn");
        assertEquals(LandPlanner.score(Arrays.asList(src(R, 0), src(R, 0)), two, NO_DEMAND), 180.0, 1e-9,
                "two Mountains: both this turn");
    }

    @Test
    public void genericCostsAreIncluded() {
        final List<LandPlanner.Spell> s = Arrays.asList(spell(100, 2, R)); // {2}{R}
        assertEquals(LandPlanner.score(Arrays.asList(src(R, 0), src(C, 0), src(C, 0)), s, NO_DEMAND), 100.0, 1e-9);
        assertEquals(LandPlanner.score(Arrays.asList(src(R, 0), src(C, 0)), s, NO_DEMAND), 0.0, 1e-9);
        assertEquals(LandPlanner.score(Arrays.asList(src(R, 0), src(C, 0), src(C, 1)), s, NO_DEMAND), 70.0, 1e-9,
                "the third source arrives a turn later");
    }

    @Test
    public void libraryColourBonusFavoursFirstSourceOfADemandedColour() {
        final double[] wantsRed = { 0, 0, 0, 1, 0 };
        final List<LandPlanner.Spell> none = Collections.emptyList();
        assertEquals(LandPlanner.score(Arrays.asList(src(R, 0)), none, wantsRed), 18.0, 1e-9, "first source: 60%");
        assertEquals(LandPlanner.score(Arrays.asList(src(R, 0), src(R, 0)), none, wantsRed), 30.0, 1e-9, "second: full");
        assertEquals(LandPlanner.score(Arrays.asList(src(R, 0), src(R, 0), src(R, 0)), none, wantsRed), 30.0, 1e-9,
                "a third source adds nothing");
        assertEquals(LandPlanner.score(Arrays.asList(src(G, 0)), none, wantsRed), 0.0, 1e-9, "a colour nobody asks for");
    }

    @Test
    public void aDualLandCountsForBothColours() {
        final double[] wantsBoth = { 0, 0, 0, 1, 1 };
        final double dual = LandPlanner.score(Arrays.asList(src(R | G, 0)), Collections.<LandPlanner.Spell>emptyList(), wantsBoth);
        final double single = LandPlanner.score(Arrays.asList(src(R, 0)), Collections.<LandPlanner.Spell>emptyList(), wantsBoth);
        assertEquals(dual, 36.0, 1e-9);
        assertTrue(dual > single);
    }

    @Test
    public void libraryBonusOfAFirstSourceIsLargeEnoughToBreakATie() {
        // two lands that do the same for the hand but differ in library colours must be decidable by the library alone
        final double[] wantsRed = { 0, 0, 0, 1, 0 };
        final List<LandPlanner.Spell> none = Collections.emptyList();
        final double gain = LandPlanner.score(Arrays.asList(src(R, 0)), none, wantsRed)
                - LandPlanner.score(Arrays.asList(src(G, 0)), none, wantsRed);
        assertTrue(gain >= LandPlanner.MIN_MARGIN, "gain " + gain + " must reach the margin " + LandPlanner.MIN_MARGIN);
    }

    // ===================================================================================== reading the sources

    @Test
    public void basicLandIsOneSourceOfItsColour() {
        setUpGame();
        put("Forest", ai, ZoneType.Battlefield);
        final List<LandPlanner.Src> s = LandPlanner.battlefieldSources(ai);
        assertEquals(s.size(), 1);
        assertEquals(s.get(0).mask, G);
        assertEquals(s.get(0).from, 0);
    }

    @Test
    public void dualLandIsOneSourceThatMayBeEitherColour() {
        setUpGame();
        put("Tranquil Cove", ai, ZoneType.Battlefield); // W/U
        final List<LandPlanner.Src> s = LandPlanner.battlefieldSources(ai);
        assertEquals(s.size(), 1);
        assertEquals(s.get(0).mask, (byte) (W | U));
    }

    @Test
    public void bounceLandIsTwoSourcesAtOnce() {
        setUpGame();
        put("Azorius Chancery", ai, ZoneType.Battlefield); // {T}: add {W}{U}
        final List<LandPlanner.Src> s = LandPlanner.battlefieldSources(ai);
        assertEquals(s.size(), 2, "a bounce land makes both colours at the same time");
        assertTrue((s.get(0).mask | s.get(1).mask) == (W | U) && s.get(0).mask != s.get(1).mask);
    }

    @Test
    public void tappedLandCountsFromNextTurn() {
        setUpGame();
        final Card forest = put("Forest", ai, ZoneType.Battlefield);
        forest.setTapped(true);
        assertEquals(LandPlanner.battlefieldSources(ai).get(0).from, 1);
    }

    @Test
    public void summoningSickManaCreatureCountsFromNextTurn() {
        setUpGame();
        final Card elves = put("Llanowar Elves", ai, ZoneType.Battlefield);
        elves.setSickness(true);
        final List<LandPlanner.Src> s = LandPlanner.battlefieldSources(ai);
        assertEquals(s.size(), 1);
        assertEquals(s.get(0).from, 1);
    }

    @Test
    public void colourChosenOnResolutionMakesAllItsManaOneColour() {
        setUpGame();
        put("Nyx Lotus", ai, ZoneType.Battlefield);
        put("Leatherback Baloth", ai, ZoneType.Battlefield); // three green pips
        put("Merfolk of the Pearl Trident", ai, ZoneType.Battlefield); // one blue pip
        final List<LandPlanner.Src> s = LandPlanner.battlefieldSources(ai);
        assertTrue(LandPlanner.canPay(costs(G, G, G), 0, s), "devotion to green makes three green");
        assertFalse(LandPlanner.canPay(costs(G, U), 0, s), "the Lotus makes one colour, not green and blue");
    }

    @Test
    public void aFetchLandThatCanOnlyFindWastesMakesColourlessMana() {
        setUpGame();
        put("Wastes", ai, ZoneType.Library);
        final Card wilds = put("Evolving Wilds", ai, ZoneType.Hand);
        final List<LandPlanner.Src> s = LandPlanner.sourcesForLand(wilds, ai, Collections.singletonList(wilds), 0, true);
        assertEquals(s.size(), 1);
        assertEquals(s.get(0).mask, C);
        assertTrue(LandPlanner.canPay(costs(), 1, s), "it pays generic mana");
    }

    @Test
    public void permanentsWithoutManaAbilitiesAreNoSources() {
        setUpGame();
        put("Grizzly Bears", ai, ZoneType.Battlefield);
        assertTrue(LandPlanner.battlefieldSources(ai).isEmpty());
    }

    // ===================================================================================== reading the spells

    @Test
    public void spellsAreSortedBestFirstAndCoverTheHand() {
        setUpGame();
        put("Lightning Bolt", ai, ZoneType.Hand);
        put("Serra Angel", ai, ZoneType.Hand);
        put("Mountain", ai, ZoneType.Hand);
        final List<LandPlanner.Spell> s = LandPlanner.spellsWanted(ai);
        assertEquals(s.size(), 2, "lands are not spells");
        assertTrue(s.get(0).weight > s.get(1).weight, "the 5 mana angel is worth more than the bolt");
    }

    @Test
    public void costShardsBecomeMasksAndGenericMana() {
        setUpGame();
        put("Serra Angel", ai, ZoneType.Hand); // {3}{W}{W}
        final LandPlanner.Spell s = LandPlanner.spellsWanted(ai).get(0);
        assertEquals(s.generic, 3);
        assertEquals(s.coloured.length, 2);
        assertEquals(s.coloured[0], W);
    }

    @Test
    public void phyrexianAndXShardsAreNotPlannedAsColouredMana() {
        setUpGame();
        put("Gitaxian Probe", ai, ZoneType.Hand); // {U/P}
        final LandPlanner.Spell probe = LandPlanner.spellsWanted(ai).get(0);
        assertEquals(probe.coloured.length, 0, "paid with life");
        setUpGame();
        put("Fireball", ai, ZoneType.Hand); // {X}{R}
        final LandPlanner.Spell fireball = LandPlanner.spellsWanted(ai).get(0);
        assertEquals(fireball.coloured.length, 1, "X is planned as 0");
        assertEquals(fireball.coloured[0], R);
    }

    @Test
    public void twoGenericHybridIsPlannedAsTheExpensiveWay() {
        setUpGame();
        put("Spectral Procession", ai, ZoneType.Hand); // {2/W}{2/W}{2/W}
        final LandPlanner.Spell s = LandPlanner.spellsWanted(ai).get(0);
        assertEquals(s.coloured.length, 0);
        assertEquals(s.generic, 6, "never promises more than it can deliver");
    }

    @Test
    public void anAuraWithNothingToEnchantIsNotPlanned() {
        setUpGame();
        put("Daybreak Coronet", ai, ZoneType.Hand); // {W}: enchants only a creature that already has another Aura
        assertTrue(LandPlanner.spellsWanted(ai).isEmpty(), "no creature in play");
        put("Grizzly Bears", ai, ZoneType.Battlefield);
        assertTrue(LandPlanner.spellsWanted(ai).isEmpty(), "a creature without another Aura is no target for the Coronet");
    }

    @Test
    public void anAuraWithATargetIsPlanned() {
        setUpGame();
        put("Rancor", ai, ZoneType.Hand);
        assertTrue(LandPlanner.spellsWanted(ai).isEmpty(), "no creature in play");
        put("Grizzly Bears", ai, ZoneType.Battlefield);
        assertEquals(LandPlanner.spellsWanted(ai).size(), 1, "Rancor can enchant the Bears");
    }

    @Test
    public void aBuffAuraIsPlannedOnlyForTheAisOwnCreature() {
        setUpGame();
        put("Rancor", ai, ZoneType.Hand); // AttachAILogic Pump: the AI puts it on its own creature only
        put("Grizzly Bears", opp, ZoneType.Battlefield);
        assertTrue(LandPlanner.spellsWanted(ai).isEmpty(), "Rancor can enchant the opposing Bears, but the AI will not");
        put("Grizzly Bears", ai, ZoneType.Battlefield);
        assertEquals(LandPlanner.spellsWanted(ai).size(), 1, "its own Bears are a target");
    }

    @Test
    public void aCurseAuraIsPlannedOnlyForTheOpponentsCreature() {
        setUpGame();
        put("Pacifism", ai, ZoneType.Hand); // AttachAILogic Curse, and no IsCurse parameter on the spell
        put("Grizzly Bears", ai, ZoneType.Battlefield);
        assertTrue(LandPlanner.spellsWanted(ai).isEmpty(), "the AI does not Pacify its own creature");
        put("Grizzly Bears", opp, ZoneType.Battlefield);
        assertEquals(LandPlanner.spellsWanted(ai).size(), 1, "the opposing Bears are a target");
    }

    @Test
    public void aCurseAuraIsNotPlannedForAnOpposingHexproofCreature() {
        setUpGame();
        put("Pacifism", ai, ZoneType.Hand);
        put("Gladecover Scout", opp, ZoneType.Battlefield); // hexproof: matches ValidTgts, but Pacifism cannot target it
        assertTrue(LandPlanner.spellsWanted(ai).isEmpty(), "Pacifism cannot target the hexproof Scout");
        put("Grizzly Bears", opp, ZoneType.Battlefield);
        assertEquals(LandPlanner.spellsWanted(ai).size(), 1, "the opposing Bears are a legal target");
    }

    @Test
    public void colourHybridPipAcceptsEitherColour() {
        setUpGame();
        put("Kitchen Finks", ai, ZoneType.Hand); // {1}{G/W}{G/W}
        final LandPlanner.Spell s = LandPlanner.spellsWanted(ai).get(0);
        assertEquals(s.coloured.length, 2);
        assertEquals(s.coloured[0], (byte) (G | W));
    }

    @Test
    public void libraryDemandCountsColoursOfTheSpellsLeftInTheLibrary() {
        setUpGame();
        put("Lightning Bolt", 2, ai, ZoneType.Library);
        put("Grizzly Bears", 2, ai, ZoneType.Library);
        put("Mountain", 5, ai, ZoneType.Library); // lands do not count
        final double[] d = LandPlanner.libraryDemand(ai);
        assertEquals(d[3], 1.0, 1e-9, "red is in half of the spells: full demand");
        assertEquals(d[4], 1.0, 1e-9, "green too");
        assertEquals(d[0], 0.0, 1e-9, "nobody asks for white");
    }

    @Test
    public void libraryDemandScalesDown() {
        setUpGame();
        put("Lightning Bolt", 1, ai, ZoneType.Library);
        put("Grizzly Bears", 3, ai, ZoneType.Library);
        assertEquals(LandPlanner.libraryDemand(ai)[3], 0.5, 1e-9, "red in 1 of 4 spells");
    }

    @Test
    public void libraryDemandOfAnEmptyLibraryIsZero() {
        setUpGame();
        for (final double d : LandPlanner.libraryDemand(ai)) {
            assertEquals(d, 0.0, 1e-9);
        }
    }

    // ===================================================================================== choose()

    @Test
    public void playsTheUntappedLandWhenTheSpellCanBeCastNow() {
        setUpGame();
        put("Forest", ai, ZoneType.Battlefield);
        final Card cove = put("Tranquil Cove", ai, ZoneType.Hand);
        final Card forest = put("Forest", ai, ZoneType.Hand);
        put("Grizzly Bears", ai, ZoneType.Hand); // {1}{G}
        final Card chosen = LandPlanner.choose(ai, collection(cove, forest), c -> c == cove);
        assertSame(chosen, forest, "the tapland would cost the Bears a turn");
    }

    @Test
    public void playsTheLandThatMakesTheColourTheHandNeeds() {
        setUpGame();
        put("Island", ai, ZoneType.Battlefield);
        final Card mountain = put("Mountain", ai, ZoneType.Hand);
        final Card forest = put("Forest", ai, ZoneType.Hand);
        put("Lightning Bolt", ai, ZoneType.Hand);
        assertSame(LandPlanner.choose(ai, collection(mountain, forest), c -> false), mountain);
        assertSame(LandPlanner.choose(ai, collection(forest, mountain), c -> false), mountain, "order does not matter");
    }

    @Test
    public void libraryColoursDoNotDecideTheOrderWhenBothLandsGetPlayedAnyway() {
        setUpGame();
        final Card mountain = put("Mountain", ai, ZoneType.Hand);
        final Card forest = put("Forest", ai, ZoneType.Hand);
        put("Lightning Bolt", 6, ai, ZoneType.Library);
        // Both lands will be on the battlefield within the planner's horizon whichever comes first, so the library
        // colours cannot separate them: no opinion, and the caller's own rule decides.
        assertNull(LandPlanner.choose(ai, collection(mountain, forest), c -> false));
    }

    @Test
    public void aPlannedIslandLetsDrownedCatacombEnterUntapped() {
        setUpGame();
        final Card island = put("Island", ai, ZoneType.Hand);
        final Card forest = put("Forest", ai, ZoneType.Hand);
        final Card catacomb = put("Drowned Catacomb", ai, ZoneType.Hand);
        assertFalse(LandPlanner.entersTappedAfter(catacomb, ai, Arrays.asList(island), c -> true));
        assertTrue(LandPlanner.entersTappedAfter(catacomb, ai, Arrays.asList(forest), c -> true));
    }

    @Test
    public void plannedLandsMakeAFastLandEnterTapped() {
        setUpGame();
        put("Forest", ai, ZoneType.Battlefield);
        final Card swamp = put("Swamp", ai, ZoneType.Hand);
        final Card mountain = put("Mountain", ai, ZoneType.Hand);
        final Card cliffs = put("Blackcleave Cliffs", ai, ZoneType.Hand); // untapped with two or fewer other lands
        assertFalse(LandPlanner.entersTappedAfter(cliffs, ai, Arrays.asList(swamp), c -> false));
        assertTrue(LandPlanner.entersTappedAfter(cliffs, ai, Arrays.asList(swamp, mountain), c -> false));
    }

    @Test
    public void aLandThatSomethingElseTapsStaysTapped() {
        setUpGame();
        put("Island", ai, ZoneType.Battlefield); // the Catacomb's own condition would let it enter untapped
        final Card swamp = put("Swamp", ai, ZoneType.Hand);
        final Card catacomb = put("Drowned Catacomb", ai, ZoneType.Hand);
        assertTrue(LandPlanner.entersTappedAfter(catacomb, ai, Arrays.asList(swamp), c -> true));
    }

    @Test
    public void theOrderOfIslandAndDrownedCatacombDoesNotMatterForATwoDrop() {
        setUpGame();
        final Card island = put("Island", ai, ZoneType.Hand);
        final Card catacomb = put("Drowned Catacomb", ai, ZoneType.Hand);
        put("Baleful Strix", ai, ZoneType.Hand); // {U}{B}: castable next turn in either order
        assertNull(LandPlanner.choose(ai, collection(island, catacomb), c -> c == catacomb),
                "after the Island the Catacomb is untapped, so neither order is better");
    }

    @Test
    public void plannedLifePaymentsCountAgainstTheReserve() {
        setUpGame();
        ai.setLife(12, null); // the reserve is 10: room for one payment of 2
        assertTrue(LandPlanner.canPayToEnterUntapped(ai, 2, 0));
        assertFalse(LandPlanner.canPayToEnterUntapped(ai, 2, 2));
    }

    @Test
    public void saysNothingWhenTheLandsAreTooCloseToCall() {
        setUpGame();
        final Card mountain = put("Mountain", ai, ZoneType.Hand);
        final Card forest = put("Forest", ai, ZoneType.Hand);
        assertNull(LandPlanner.choose(ai, collection(mountain, forest), c -> false),
                "nothing in hand or library to decide on: the caller's own rule decides");
    }

    @Test
    public void saysNothingForTwoCopiesOfTheSameLand() {
        setUpGame();
        final Card a = put("Forest", ai, ZoneType.Hand);
        final Card b = put("Forest", ai, ZoneType.Hand);
        put("Grizzly Bears", ai, ZoneType.Hand);
        assertNull(LandPlanner.choose(ai, collection(a, b), c -> false));
    }

    @Test
    public void saysNothingForFewerThanTwoLands() {
        setUpGame();
        final Card a = put("Forest", ai, ZoneType.Hand);
        assertNull(LandPlanner.choose(ai, collection(a), c -> false));
        assertNull(LandPlanner.choose(ai, new CardCollection(), c -> false));
        assertNull(LandPlanner.choose(ai, null, c -> false));
    }

    @Test
    public void aBrokenPredicateNeverBreaksTheTurn() {
        setUpGame();
        final Card a = put("Forest", ai, ZoneType.Hand);
        final Card b = put("Mountain", ai, ZoneType.Hand);
        put("Lightning Bolt", ai, ZoneType.Hand);
        assertNull(LandPlanner.choose(ai, collection(a, b), c -> {
            throw new IllegalStateException("boom");
        }), "a refinement only: an exception means no opinion");
    }

    // ===================================================================================== pain, sickness, shocklands

    @Test
    public void aPainSourceCostsLifeOnlyWhenAPainlessOneCannotPayAlone() {
        final LandPlanner.Src canopy = new LandPlanner.Src((byte) (G | W), 0, (byte) (G | W));
        final LandPlanner.Src forest = src(G, 0);
        assertEquals(LandPlanner.painCost(Arrays.asList(canopy, forest), costs(G), 0), 0.0, 1e-9, "the Forest pays");
        assertEquals(LandPlanner.painCost(Arrays.asList(canopy, forest), costs(W), 1), LandPlanner.LIFE_COST, 1e-9,
                "white and one more: the Canopy pays one of them, with a life");
        assertEquals(LandPlanner.painCost(Arrays.asList(canopy, canopy), costs(W), 1), 2 * LandPlanner.LIFE_COST, 1e-9);
        assertEquals(LandPlanner.painCost(Arrays.asList(canopy, forest), costs(), 0), 0.0, 1e-9, "nothing is cast");
    }

    @Test
    public void anActivationCostsItsLifeOnceWhateverNumberOfItsManaIsSpent() {
        // Ancient Tomb makes two {C} and deals 2 damage: {1}{G} with a Forest uses one of them and still pays the 2
        final LandPlanner.Src tomb1 = new LandPlanner.Src((byte) C, 0, (byte) C, 7, 2);
        final LandPlanner.Src tomb2 = new LandPlanner.Src((byte) C, 0, (byte) C, 7, 2);
        assertEquals(LandPlanner.painCost(Arrays.asList(src(G, 0), tomb1, tomb2), costs(G), 1),
                2 * LandPlanner.LIFE_COST, 1e-9);
        assertEquals(LandPlanner.painCost(Arrays.asList(src(G, 0), tomb1, tomb2), costs(G), 2),
                2 * LandPlanner.LIFE_COST, 1e-9, "both of its mana for one activation: still 2");
        assertEquals(LandPlanner.painCost(Arrays.asList(src(G, 0), src(G, 0), tomb1, tomb2), costs(G), 1), 0.0, 1e-9,
                "two Forests pay it without the Tomb");
    }

    @Test
    public void manyPainfulSourcesAreNotFree() {
        final List<LandPlanner.Src> canopies = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            canopies.add(new LandPlanner.Src((byte) (G | W), 0, (byte) (G | W)));
        }
        assertEquals(LandPlanner.painCost(canopies, costs(W, W, W, W, W, W, W, W, W), 0),
                9 * LandPlanner.LIFE_COST, 1e-9, "nine of the ten hurt, and the tenth is not paid for");
    }

    @Test
    public void playsTheForestBeforeTheHorizonCanopyWhenOnlyGreenIsNeededNow() {
        // #13105: Slippery Bogle ({G/U}) now, Reprieve ({1}{W}) later: the Forest pays for the Bogle without a life
        setUpGame();
        final Card canopy = put("Horizon Canopy", ai, ZoneType.Hand);
        put("Horizon Canopy", ai, ZoneType.Hand);
        final Card forest = put("Forest", ai, ZoneType.Hand);
        put("Slippery Bogle", ai, ZoneType.Hand);
        put("Reprieve", ai, ZoneType.Hand);
        assertSame(LandPlanner.choose(ai, collection(canopy, forest), c -> false), forest);
    }

    @Test
    public void playsTheHorizonCanopyFirstWhenWhiteIsNeededNow() {
        setUpGame();
        final Card canopy = put("Horizon Canopy", ai, ZoneType.Hand);
        final Card forest = put("Forest", ai, ZoneType.Hand);
        put("Savannah Lions", ai, ZoneType.Hand); // {W}
        assertSame(LandPlanner.choose(ai, collection(canopy, forest), c -> false), canopy);
    }

    @Test
    public void playsTheCreatureLandFirstWhenTheHandHasOnlyTwoDrops() {
        // #13104: Dryad Arbor is summoning sick the turn it comes in, so it goes first and the Temple Garden
        // comes in untapped for 2 life on the turn that the Ledgewalkers are cast
        setUpGame();
        final Card arbor = put("Dryad Arbor", ai, ZoneType.Hand);
        final Card garden = put("Temple Garden", ai, ZoneType.Hand);
        put("Silhana Ledgewalker", 2, ai, ZoneType.Hand); // {1}{G}
        assertSame(LandPlanner.choose(ai, collection(arbor, garden), c -> c == garden), arbor);
    }

    private boolean wouldPay(final Card land, final int turn, final List<Card> played, final Set<Card> cast,
                             final int lifePaid) {
        return LandPlanner.wouldPayToEnterUntapped(ai, land, 2, turn, played, cast, lifePaid);
    }

    @Test
    public void noShocklandPaymentIsPlannedForAnInstant() {
        setUpGame();
        put("Island", ai, ZoneType.Battlefield);
        final Card grave = put("Watery Grave", ai, ZoneType.Hand);
        put("Counterspell", ai, ZoneType.Hand);
        assertFalse(wouldPay(grave, 1, Collections.<Card>emptyList(), Collections.<Card>emptySet(), 0),
                "TapAi does not pay for a spell that is held for the opponent's turn");
    }

    @Test
    public void aShocklandPaymentIsPlannedOnlyWhileItsSpellIsInHand() {
        setUpGame();
        put("Island", ai, ZoneType.Battlefield);
        final Card grave = put("Watery Grave", ai, ZoneType.Hand);
        final Card strix = put("Baleful Strix", ai, ZoneType.Hand); // {U}{B}
        assertTrue(wouldPay(grave, 1, Collections.<Card>emptyList(), Collections.<Card>emptySet(), 0));
        assertFalse(wouldPay(grave, 1, Collections.<Card>emptyList(), Collections.singleton(strix), 0),
                "the plan has cast the Strix already: nothing is left to pay for");
    }

    @Test
    public void aPlannedLandCountsAsUntappedManaForTheShocklandPayment() {
        setUpGame();
        final Card island = put("Island", ai, ZoneType.Hand);
        final Card grave = put("Watery Grave", ai, ZoneType.Hand);
        put("Baleful Strix", ai, ZoneType.Hand);
        assertFalse(wouldPay(grave, 0, Collections.<Card>emptyList(), Collections.<Card>emptySet(), 0),
                "one land does not cast a two-drop");
        assertTrue(wouldPay(grave, 1, Collections.singletonList(island), Collections.<Card>emptySet(), 0));
    }

    @Test
    public void aLandTappedNowCountsOnlyFromTheNextTurn() {
        setUpGame();
        put("Island", ai, ZoneType.Battlefield).setTapped(true);
        final Card grave = put("Watery Grave", ai, ZoneType.Hand);
        put("Baleful Strix", ai, ZoneType.Hand);
        assertFalse(wouldPay(grave, 0, Collections.<Card>emptyList(), Collections.<Card>emptySet(), 0));
        assertTrue(wouldPay(grave, 1, Collections.<Card>emptyList(), Collections.<Card>emptySet(), 0));
    }

    @Test
    public void aOneDropIsNoReasonToPayOnceThePlannedPaymentsLeaveLittleLife() {
        setUpGame();
        final Card grave = put("Watery Grave", ai, ZoneType.Hand);
        put("Typhoid Rats", ai, ZoneType.Hand); // {B}
        assertTrue(wouldPay(grave, 0, Collections.<Card>emptyList(), Collections.<Card>emptySet(), 0));
        assertFalse(wouldPay(grave, 1, Collections.<Card>emptyList(), Collections.<Card>emptySet(), 8),
                "12 life by then: above the reserve, but below what TapAi asks for a one-drop");
    }

    @Test
    public void theScheduleSaysWhichCardsAreCastBeforeATurn() {
        setUpGame();
        put("Lightning Bolt", ai, ZoneType.Hand);
        final List<LandPlanner.Spell> spells = LandPlanner.spellsWanted(ai);
        assertTrue(LandPlanner.before(Arrays.asList(src(R, 1)), spells, 1).cast.isEmpty());
        assertEquals(LandPlanner.before(Arrays.asList(src(R, 1)), spells, 2).cast.size(), 1);
    }

    @Test
    public void thePainOfEarlierTurnsIsAddedUp() {
        final LandPlanner.Src canopy = new LandPlanner.Src((byte) (G | W), 0, (byte) (G | W));
        final List<LandPlanner.Spell> two = Arrays.asList(spell(100, 0, W), spell(80, 0, W));
        assertEquals(LandPlanner.before(Arrays.asList(canopy), two, 0).painLife, 0, "nothing is cast yet");
        assertEquals(LandPlanner.before(Arrays.asList(canopy), two, 1).painLife, 1);
        assertEquals(LandPlanner.before(Arrays.asList(canopy), two, 2).painLife, 2, "one activation on each turn");
        assertEquals(LandPlanner.before(Arrays.asList(canopy, src(W, 0)), two, 1).painLife, 1,
                "two spells at once: the Plains pays one of them");
    }

    /**
     * The life the plan pays for a Temple Garden on its second turn, after {@code first} has paid for the Savannah
     * Lions on the first. The Garden is what lets the Silhana Ledgewalker be cast.
     */
    private int lifePlannedForTheGarden(final String first, final int life) {
        setUpGame();
        ai.setLife(life, null);
        put(first, ai, ZoneType.Battlefield);
        final Card garden = put("Temple Garden", ai, ZoneType.Hand);
        put("Savannah Lions", ai, ZoneType.Hand); // {W}
        put("Silhana Ledgewalker", ai, ZoneType.Hand); // {1}{G}
        return LandPlanner.entry(ai, garden, true, LandPlanner.battlefieldSources(ai), LandPlanner.spellsWanted(ai), 1,
                Collections.<Card>emptyList(), 0).life;
    }

    @Test
    public void lifeLostToAHorizonCanopyCountsAgainstALaterShockland() {
        assertEquals(lifePlannedForTheGarden("Horizon Canopy", 12), 0,
                "the Canopy leaves 11, and 2 more would go below the reserve of 10");
        assertEquals(lifePlannedForTheGarden("Horizon Canopy", 13), 2, "13 - 1 - 2 keeps the reserve");
        assertEquals(lifePlannedForTheGarden("Plains", 12), 2, "a painless land leaves room for the payment");
    }

    @Test
    public void tapAiDoesNotPayForAShocklandForAOneDropBelowFourteenLife() {
        setUpGame();
        ai.setLife(13, null);
        final Card garden = put("Temple Garden", ai, ZoneType.Hand);
        put("Savannah Lions", ai, ZoneType.Hand);
        SpellAbility payment = null;
        for (final ReplacementEffect re : garden.getReplacementEffects()) {
            payment = re.ensureAbility();
            if (payment != null && payment.hasParam("UnlessCost")) {
                break;
            }
        }
        assertTrue(payment != null);
        payment.setActivatingPlayer(ai);
        assertFalse(TapAi.shouldPayForLandEntry(ai, garden, payment, 2, 0));
    }

    @Test
    public void gleamingBastionsColouredAbilityExpiresAfterItsEntryTurnWithoutABasicLand() {
        setUpGame();
        final Card bastion = put("Gleaming Bastion", ai, ZoneType.Hand);
        final List<LandPlanner.Src> sources = LandPlanner.sourcesForLand(bastion, ai,
                Collections.singletonList(bastion), 0, true);
        assertEquals(sources.size(), 1);
        assertTrue(LandPlanner.canPay(costs(U), 0,
                Collections.singletonList(sources.get(0).forTurn(0))));
        assertFalse(LandPlanner.canPay(costs(U), 0,
                Collections.singletonList(sources.get(0).forTurn(1))));
    }

    @Test
    public void aBasicLandKeepsGleamingBastionsConditionalColourAvailable() {
        setUpGame();
        final Card bastion = put("Gleaming Bastion", ai, ZoneType.Hand);
        put("Island", ai, ZoneType.Battlefield); // the basic land keeps the second ability enabled after this turn
        final List<LandPlanner.Src> sources = LandPlanner.sourcesForLand(bastion, ai,
                Collections.singletonList(bastion), 0, true);
        assertTrue(LandPlanner.canPay(costs(U), 0,
                Collections.singletonList(sources.get(0).forTurn(1))));
    }


    @Test
    public void anUntappedBastionThatEnteredThisTurnHasItsColourOnlyThisTurn() {
        setUpGame();
        final Card bastion = put("Gleaming Bastion", ai, ZoneType.Battlefield);
        assertTrue(bastion.enteredThisTurn(), "the case under test");
        final List<LandPlanner.Src> sources = LandPlanner.battlefieldSources(ai);
        assertEquals(sources.size(), 1);
        assertEquals(sources.get(0).from, 0);
        assertTrue(LandPlanner.canPay(costs(U), 0, Collections.singletonList(sources.get(0).forTurn(0))));
        assertFalse(LandPlanner.canPay(costs(U), 0, Collections.singletonList(sources.get(0).forTurn(1))));
        assertTrue(LandPlanner.canPay(costs(), 1, Collections.singletonList(sources.get(0).forTurn(1))),
                "it still makes {C}");
    }

    @Test
    public void aTappedBastionThatEnteredThisTurnMakesNoColourNextTurn() {
        setUpGame();
        final Card bastion = put("Gleaming Bastion", ai, ZoneType.Battlefield);
        bastion.setTapped(true);
        assertTrue(bastion.enteredThisTurn(), "the case under test");
        final List<LandPlanner.Src> sources = LandPlanner.battlefieldSources(ai);
        assertEquals(sources.size(), 1);
        assertEquals(sources.get(0).from, 1);
        assertFalse(LandPlanner.canPay(costs(U), 0, Collections.singletonList(sources.get(0).forTurn(1))));
        assertFalse(LandPlanner.canPay(costs(W), 0, Collections.singletonList(sources.get(0).forTurn(1))));
        assertTrue(LandPlanner.canPay(costs(), 1, Collections.singletonList(sources.get(0).forTurn(1))));
    }

    @Test
    public void aBasicLandKeepsTheColourOfABastionOnTheBattlefield() {
        setUpGame();
        final Card bastion = put("Gleaming Bastion", ai, ZoneType.Battlefield);
        put("Mountain", ai, ZoneType.Battlefield); // basic, and no source of blue itself
        bastion.setTapped(true);
        final LandPlanner.Src source = LandPlanner.battlefieldSources(ai).stream()
                .filter(s -> s.from == 1).findFirst().get();
        assertTrue(LandPlanner.canPay(costs(U), 0, Collections.singletonList(source.forTurn(1))));
    }

    @Test
    public void coloursOfTheEntryTurnOnlyEarnNoLibraryBonus() {
        final double[] wantsBlue = { 0, 1, 0, 0, 0 };
        final LandPlanner.Src bastion = new LandPlanner.Src(C, 0, U, (byte) 0, 0, 1);
        assertEquals(LandPlanner.score(Arrays.asList(bastion), Collections.<LandPlanner.Spell>emptyList(), wantsBlue),
                0.0, 1e-9);
    }

    @Test
    public void aBasicLandPlayedLaterUnlocksTheColoursOfAPlannedBastion() {
        setUpGame();
        final Card bastion = put("Gleaming Bastion", ai, ZoneType.Hand);
        final Card mountain = put("Mountain", ai, ZoneType.Hand);
        final List<LandPlanner.Src> alone = LandPlanner.sourcesForLand(bastion, ai,
                Collections.singletonList(bastion), 0, true);
        final LandPlanner.Src after = LandPlanner.unlockedBy(alone, ai, Arrays.asList(bastion, mountain), 1).get(0);
        assertTrue(LandPlanner.canPay(costs(U), 0, Collections.singletonList(after.forTurn(1))));
        final double[] wantsBlue = { 0, 1, 0, 0, 0 };
        assertEquals(LandPlanner.score(Collections.singletonList(after), Collections.<LandPlanner.Spell>emptyList(),
                wantsBlue), 18.0, 1e-9, "now a lasting source of blue");
    }

    @Test
    public void anIslandUnlocksAVergeOnTheBattlefieldFromTheTurnItIsPlayed() {
        setUpGame();
        final Card verge = put("Gloomlake Verge", ai, ZoneType.Battlefield);
        final Card island = put("Island", ai, ZoneType.Hand);
        final List<LandPlanner.Src> before = LandPlanner.battlefieldSources(ai);
        assertFalse(LandPlanner.canPay(costs(B), 0, Collections.singletonList(before.get(0).forTurn(1))));
        final LandPlanner.Src after = LandPlanner.unlockedBy(before, ai, Collections.singletonList(island), 1).get(0);
        assertSame(after.host, verge);
        assertFalse(LandPlanner.canPay(costs(B), 0, Collections.singletonList(after.forTurn(0))), "not before");
        assertTrue(LandPlanner.canPay(costs(B), 0, Collections.singletonList(after.forTurn(1))));
    }

    @Test
    public void spireOfIndustrySeesAFreeArtifactInTheHand() {
        setUpGame();
        final Card spire = put("Spire of Industry", ai, ZoneType.Hand);
        put("Ornithopter", ai, ZoneType.Hand);
        final List<LandPlanner.Src> sources = LandPlanner.sourcesForLand(spire, ai,
                Collections.singletonList(spire), 0, true);
        assertTrue(LandPlanner.canPay(costs(R), 0,
                Collections.singletonList(sources.get(0).forTurn(0))));
    }

    @Test
    public void doesNotPlanToPayForAShocklandBelowTheLifeReserve() {
        // 11 - 2 is below the 10 life that TapAi keeps, so the Temple Garden would come in tapped: no plan around it
        setUpGame();
        ai.setLife(11, null);
        final Card arbor = put("Dryad Arbor", ai, ZoneType.Hand);
        final Card garden = put("Temple Garden", ai, ZoneType.Hand);
        put("Silhana Ledgewalker", 2, ai, ZoneType.Hand);
        // tapped either way the two lands tie on mana: the Garden is not chosen on a payment the plan refuses, and the summoning
        // sick Arbor goes first (#13104)
        assertEquals(LandPlanner.choose(ai, collection(arbor, garden), c -> c == garden), arbor,
                "tapped either way, the sick Arbor goes first");
    }

    @Test
    public void doesNotPlanToPayForAShocklandWhenTheOpponentThreatensTheLife() {
        // 20 life, but four Craw Wurms hit for 24 next turn: the reserve is higher than the life left after paying
        setUpGame();
        put("Craw Wurm", 4, opp, ZoneType.Battlefield);
        final Card arbor = put("Dryad Arbor", ai, ZoneType.Hand);
        final Card garden = put("Temple Garden", ai, ZoneType.Hand);
        put("Silhana Ledgewalker", 2, ai, ZoneType.Hand);
        assertEquals(LandPlanner.choose(ai, collection(arbor, garden), c -> c == garden), arbor,
                "the Garden is not planned as paid, so it ties with the sick Arbor, which goes first");
    }

    @Test
    public void landPlannerIsOnByDefault() {
        setUpGame();
        assertTrue(brain().getBoolProperty(AiProps.LAND_PLANNER));
    }
}