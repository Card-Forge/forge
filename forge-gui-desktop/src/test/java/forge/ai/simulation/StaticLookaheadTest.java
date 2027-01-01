package forge.ai.simulation;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.ai.PlayerControllerAi;
import forge.game.Game;
import forge.game.GameActionUtil;
import forge.game.GameEntity;
import forge.game.ability.AbilityKey;
import forge.game.card.Card;
import forge.game.card.CounterEnumType;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.PlayerActionConfirmMode;
import forge.game.replacement.ReplacementEffect;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * Rules-result tests for permanent blanket static effects (Teferi, Mage of Zhalfir, Urborg, Enchanted Evening,
 * Life and Limb, ...) in combination with the lookahead static checks done by GameActionUtil.getAlternativeCosts and
 * ReplacementHandler.getReplacementList. They only look at game results, never at how often anything is computed,
 * so they must pass both with and without the optimizations of those lookaheads.
 * <p>
 * Covers: alternative costs (flashback, escape), blanket types and subtypes on entering permanents, ETB counters and
 * their competing modifiers, optional and granted replacement effects, several permanents entering at once, and
 * chains in which one replacement effect changes the entering card so that a static ability and then another
 * replacement effect apply to it:
 * <pre>
 *   Clone (Copy layer) enters as a copy of a Saproling
 *     -&gt; Life and Limb makes every Saproling a Forest land
 *     -&gt; Root Maze (lands enter tapped) now applies to it
 * </pre>
 * At the first check the entering card is only a Clone, so no static ability affects it, but after the copy has been
 * applied the check has to be redone for the copy. Clone's copy is optional, so the tests that are about that chain
 * make the player always accept it ({@link #alwaysCopyWithClone}): they must never pass by Clone declining the copy.
 * <p>
 * Run with: mvn -pl forge-gui-desktop -am test -Dtest=StaticLookaheadTest -Dsurefire.failIfNoSpecifiedTests=false
 */
public class StaticLookaheadTest extends SimulationTest {

    private static final int REPEAT = 25;

    private Game setup(Player[] out) {
        Game game = initAndCreateGame();
        out[0] = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, out[0]);
        return game;
    }

    private Card enter(Game game, Player p, String name) {
        Card c = addCardToZone(name, p, ZoneType.Hand);
        // cards were put on the table directly, so the last known battlefield is still the empty one from game start;
        // a real game refreshes it as things happen, and Clone can only copy what is in it (CR 614.12a)
        game.copyLastState();
        Card onTable = game.getAction().moveToPlay(c, null, AbilityKey.newMap());
        game.getAction().checkStateEffects(true);
        return onTable == null ? c : onTable;
    }

    private static List<Card> battlefieldCardsNamed(Game game, String name) {
        List<Card> res = new ArrayList<>();
        for (Card c : game.getCardsIn(ZoneType.Battlefield)) {
            if (c.getName().equals(name)) {
                res.add(c);
            }
        }
        return res;
    }

    private static int saprolingTokens(Game game) {
        int n = 0;
        for (Card c : game.getCardsIn(ZoneType.Battlefield)) {
            if (c.isToken() && c.getType().hasSubtype("Saproling")) {
                n++;
            }
        }
        return n;
    }

    /**
     * Makes the player take Clone's optional "enter as a copy" replacement (and its copy confirmation) every time, instead of leaving it to the
     * AI's judgement. Only for a real game: a simulated game gets its own controllers.
     */
    private static void alwaysCopyWithClone(Player p) {
        p.dangerouslySetController(new PlayerControllerAi(p.getGame(), p, p.getLobbyPlayer()) {
            @Override
            public boolean confirmReplacementEffect(ReplacementEffect replacementEffect, SpellAbility effectSA,
                    GameEntity affected, String question) {
                if (!"Clone".equals(replacementEffect.getHostCard().getName())) {
                    return super.confirmReplacementEffect(replacementEffect, effectSA, affected, question);
                }
                if (effectSA != null) {
                    effectSA.setActivatingPlayer(replacementEffect.getHostCard().getController());
                }
                return true;
            }

            // CloneEffect asks a second time ("do you want to copy X?") and CloneAi only confirms with an AILogic
            @Override
            public boolean confirmAction(SpellAbility sa, PlayerActionConfirmMode mode, String message,
                    List<String> options, Card cardToShow, Map<String, Object> params) {
                if (sa != null && sa.isReplacementAbility() && "Clone".equals(sa.getHostCard().getName())) {
                    return true;
                }
                return super.confirmAction(sa, mode, message, options, cardToShow, params);
            }
        });
    }

    // ---- blanket static effects and the lookahead checks ----

    @Test
    public void testFlashbackCostStillOfferedUnderTeferiAndNothingLeaks() {
        Player[] p = new Player[1];
        Game game = setup(p);
        Card teferi = addCard("Teferi, Mage of Zhalfir", p[0]);
        Card spell = addCardToZone("Think Twice", p[0], ZoneType.Graveyard);
        Card creature = addCardToZone("Cadaver Imp", p[0], ZoneType.Graveyard);
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertTrue("Teferi grants Flash to a creature card in the graveyard", creature.hasKeyword("Flash"));
        AssertJUnit.assertFalse("but not to an instant", spell.hasKeyword("Flash"));

        SpellAbility base = spell.getFirstSpellAbility();
        List<SpellAbility> first = GameActionUtil.getAlternativeCosts(base, p[0], false);
        AssertJUnit.assertFalse("flashback option expected from the graveyard", first.isEmpty());
        for (int i = 0; i < REPEAT; i++) {
            AssertJUnit.assertEquals(first.size(), GameActionUtil.getAlternativeCosts(base, p[0], false).size());
        }
        GameActionUtil.getAlternativeCosts(creature.getFirstSpellAbility(), p[0], false);

        AssertJUnit.assertTrue(spell.isInZone(ZoneType.Graveyard));
        AssertJUnit.assertTrue(creature.isInZone(ZoneType.Graveyard));
        AssertJUnit.assertTrue("Flash still granted after the lookahead", creature.hasKeyword("Flash"));
        AssertJUnit.assertFalse(spell.hasKeyword("Flash"));
        AssertJUnit.assertTrue(teferi.isInZone(ZoneType.Battlefield));
    }

    @Test
    public void testEscapeCostStillOfferedUnderTeferi() {
        Player[] p = new Player[1];
        Game game = setup(p);
        addCard("Teferi, Mage of Zhalfir", p[0]);
        // a creature card with Escape in the graveyard: Teferi affects it, and Escape is an alternative cost
        Card uro = addCardToZone("Uro, Titan of Nature's Wrath", p[0], ZoneType.Graveyard);
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertTrue(uro.hasKeyword("Flash"));

        List<SpellAbility> alts = GameActionUtil.getAlternativeCosts(uro.getFirstSpellAbility(), p[0], false);
        AssertJUnit.assertFalse("escape option expected from the graveyard", alts.isEmpty());
        AssertJUnit.assertTrue(uro.isInZone(ZoneType.Graveyard));
        AssertJUnit.assertTrue("Flash still granted after the lookahead", uro.hasKeyword("Flash"));
    }

    @Test
    public void testLandEnteringUnderUrborgIsASwampAndEntersTappedWhenItShould() {
        Player[] p = new Player[1];
        Game game = setup(p);
        addCard("Urborg, Tomb of Yawgmoth", p[0]);
        game.getAction().checkStateEffects(true);

        Card tapLand = enter(game, p[0], "Dismal Backwater");
        AssertJUnit.assertTrue(tapLand.isInZone(ZoneType.Battlefield));
        AssertJUnit.assertTrue("Dismal Backwater enters tapped", tapLand.isTapped());
        AssertJUnit.assertTrue(tapLand.getType().hasSubtype("Swamp"));

        Card forest = enter(game, p[0], "Forest");
        AssertJUnit.assertFalse("a basic land must not enter tapped", forest.isTapped());
        AssertJUnit.assertTrue("Forest is also a Swamp", forest.getType().hasSubtype("Swamp"));
        AssertJUnit.assertTrue(forest.getType().hasSubtype("Forest"));
    }

    @Test
    public void testCreatureEnteringUnderUrborgIsUnaffected() {
        Player[] p = new Player[1];
        Game game = setup(p);
        addCard("Urborg, Tomb of Yawgmoth", p[0]);
        game.getAction().checkStateEffects(true);

        Card bear = enter(game, p[0], "Runeclaw Bear");
        AssertJUnit.assertTrue(bear.isInZone(ZoneType.Battlefield));
        AssertJUnit.assertTrue(bear.isCreature());
        AssertJUnit.assertFalse(bear.isLand());
        AssertJUnit.assertFalse(bear.getType().hasSubtype("Swamp"));
        AssertJUnit.assertFalse(bear.isTapped());
    }

    @Test
    public void testEnteringCreatureGetsBlanketTypeFromEnchantedEvening() {
        Player[] p = new Player[1];
        Game game = setup(p);
        addCard("Enchanted Evening", p[0]);
        game.getAction().checkStateEffects(true);

        Card bear = enter(game, p[0], "Runeclaw Bear");
        AssertJUnit.assertTrue(bear.isInZone(ZoneType.Battlefield));
        AssertJUnit.assertTrue("Enchanted Evening makes every permanent an enchantment", bear.isEnchantment());
        AssertJUnit.assertTrue(bear.isCreature());
    }

    @Test
    public void testEtbCountersStillAppliedUnderBlanketEffects() {
        Player[] p = new Player[1];
        Game game = setup(p);
        addCard("Enchanted Evening", p[0]);
        addCard("Urborg, Tomb of Yawgmoth", p[0]);
        game.getAction().checkStateEffects(true);

        Card hydra = enter(game, p[0], "Kalonian Hydra");
        AssertJUnit.assertTrue(hydra.isInZone(ZoneType.Battlefield));
        AssertJUnit.assertEquals("enters with four +1/+1 counters", 4, hydra.getCounters(CounterEnumType.P1P1));
        AssertJUnit.assertEquals(4, hydra.getNetPower());
        AssertJUnit.assertTrue(hydra.isEnchantment());
    }

    @Test
    public void testSeveralPermanentsEnteringOneAfterAnother() {
        Player[] p = new Player[1];
        Game game = setup(p);
        addCard("Urborg, Tomb of Yawgmoth", p[0]);
        addCard("Enchanted Evening", p[0]);
        game.getAction().checkStateEffects(true);

        for (int i = 0; i < 5; i++) {
            Card land = enter(game, p[0], "Forest");
            AssertJUnit.assertTrue(land.getType().hasSubtype("Swamp"));
            AssertJUnit.assertTrue(land.isEnchantment());
            Card bear = enter(game, p[0], "Runeclaw Bear");
            AssertJUnit.assertTrue(bear.isEnchantment());
            AssertJUnit.assertFalse(bear.getType().hasSubtype("Swamp"));
        }
        AssertJUnit.assertEquals(10, p[0].getCardsIn(ZoneType.Battlefield).size() - 2);
    }

    @Test
    public void testRepeatedChecksAreStableAndDoNotAccumulateEffects() {
        Player[] p = new Player[1];
        Game game = setup(p);
        addCard("Urborg, Tomb of Yawgmoth", p[0]);
        Card forest = addCard("Forest", p[0]);
        game.getAction().checkStateEffects(true);
        int subtypes = forest.getType().getSubtypes().size();
        for (int i = 0; i < REPEAT; i++) {
            game.getAction().checkStateEffects(true);
        }
        AssertJUnit.assertEquals(subtypes, forest.getType().getSubtypes().size());
        AssertJUnit.assertTrue(forest.getType().hasSubtype("Swamp"));
    }

    // ---- replacement effects that put counters on entering permanents ----

    private int hydraCounters(String... enchantments) {
        Player[] p = new Player[1];
        Game game = setup(p);
        for (String e : enchantments) {
            addCard(e, p[0]);
        }
        game.getAction().checkStateEffects(true);
        Card hydra = enter(game, p[0], "Kalonian Hydra");
        AssertJUnit.assertTrue(hydra.isInZone(ZoneType.Battlefield));
        return hydra.getCounters(CounterEnumType.P1P1);
    }

    @Test
    public void testEtbCountersWithoutModifiers() {
        AssertJUnit.assertEquals(4, hydraCounters());
    }

    @Test
    public void testEtbCountersWithHardenedScales() {
        AssertJUnit.assertEquals(5, hydraCounters("Hardened Scales"));
    }

    @Test
    public void testEtbCountersWithDoublingSeason() {
        AssertJUnit.assertEquals(8, hydraCounters("Doubling Season"));
    }

    @Test
    public void testEtbCountersWithBothCompetingModifiers() {
        // the player chooses the order: (4 + 1) * 2 or 4 * 2 + 1
        int counters = hydraCounters("Hardened Scales", "Doubling Season");
        AssertJUnit.assertTrue("unexpected counter count " + counters, counters == 9 || counters == 10);
    }

    // ---- optional replacement effects ----

    @Test
    public void testShockLandIsEitherTappedOrCostsTwoLife() {
        Player[] p = new Player[1];
        Game game = setup(p);
        addCard("Urborg, Tomb of Yawgmoth", p[0]);
        game.getAction().checkStateEffects(true);
        for (int i = 0; i < 4; i++) {
            int before = p[0].getLife();
            Card land = enter(game, p[0], "Steam Vents");
            AssertJUnit.assertTrue(land.isInZone(ZoneType.Battlefield));
            int paid = before - p[0].getLife();
            AssertJUnit.assertTrue("either tapped without paying, or untapped after paying 2 life",
                    (land.isTapped() && paid == 0) || (!land.isTapped() && paid == 2));
            AssertJUnit.assertTrue("Urborg still applies", land.getType().hasSubtype("Swamp"));
        }
    }

    // ---- replacement effects of other permanents (no static ability involved) ----

    @Test
    public void testOpponentsCreaturesEnterTappedButOwnDoNot() {
        Player[] p = new Player[1];
        Game game = setup(p);
        Player opp = game.getPlayers().get(0);
        addCard("Blind Obedience", p[0]);
        addCard("Enchanted Evening", p[0]);
        game.getAction().checkStateEffects(true);

        Card theirs = enter(game, opp, "Runeclaw Bear");
        Card mine = enter(game, p[0], "Runeclaw Bear");
        AssertJUnit.assertTrue("an opponent's creature enters tapped", theirs.isTapped());
        AssertJUnit.assertFalse("own creature does not", mine.isTapped());
        AssertJUnit.assertTrue(theirs.isEnchantment());
        AssertJUnit.assertTrue(mine.isEnchantment());
    }

    // ---- replacement effects granted by a static ability (the case the lookahead exists for) ----

    @Test
    public void testRiotGrantedByStaticAbilityIsStillApplied() {
        Player[] p = new Player[1];
        Game game = setup(p);
        addCard("Rhythm of the Wild", p[0]);
        game.getAction().checkStateEffects(true);

        for (int i = 0; i < 4; i++) {
            Card bear = enter(game, p[0], "Runeclaw Bear");
            AssertJUnit.assertTrue(bear.isInZone(ZoneType.Battlefield));
            boolean counter = bear.getCounters(CounterEnumType.P1P1) == 1;
            boolean haste = bear.hasKeyword("Haste");
            AssertJUnit.assertTrue("riot: exactly one of +1/+1 counter or haste (counter=" + counter + ", haste=" + haste + ")",
                    counter != haste);
        }
    }

    @Test
    public void testRiotCombinedWithHardenedScales() {
        Player[] p = new Player[1];
        Game game = setup(p);
        addCard("Rhythm of the Wild", p[0]);
        addCard("Hardened Scales", p[0]);
        game.getAction().checkStateEffects(true);

        Card bear = enter(game, p[0], "Runeclaw Bear");
        int counters = bear.getCounters(CounterEnumType.P1P1);
        boolean haste = bear.hasKeyword("Haste");
        // choosing the counter gives 1 + 1 under Hardened Scales, choosing haste gives none
        AssertJUnit.assertTrue("counters=" + counters + ", haste=" + haste,
                (counters == 2 && !haste) || (counters == 0 && haste));
    }

    // ---- several permanents entering at the same time ----

    @Test
    public void testPlanarBirthReturnsSeveralLandsAtOnceUnderBlanketEffects() {
        Player[] p = new Player[1];
        Game game = setup(p);
        Player opp = game.getPlayers().get(0);
        addCards("Plains", 3, p[0]);
        addCard("Urborg, Tomb of Yawgmoth", p[0]);
        addCard("Enchanted Evening", p[0]);
        addCardToZone("Forest", p[0], ZoneType.Graveyard);
        addCardToZone("Forest", p[0], ZoneType.Graveyard);
        addCardToZone("Island", opp, ZoneType.Graveyard);
        addCardToZone("Dismal Backwater", p[0], ZoneType.Graveyard); // not basic, must stay
        Card spell = addCardToZone("Planar Birth", p[0], ZoneType.Hand);
        game.getAction().checkStateEffects(true);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, p[0]);

        SpellAbility sa = spell.getSpellAbilities().get(0);
        GameSimulator sim = createSimulator(p[0]);
        sim.simulateSpellAbility(sa);
        Game simGame = sim.getSimulatedGameState();

        List<Card> forests = battlefieldCardsNamed(simGame, "Forest");
        List<Card> islands = battlefieldCardsNamed(simGame, "Island");
        AssertJUnit.assertEquals(2, forests.size());
        AssertJUnit.assertEquals(1, islands.size());
        AssertJUnit.assertEquals("the non-basic land stays in the graveyard", 0,
                battlefieldCardsNamed(simGame, "Dismal Backwater").size());
        List<Card> returned = new ArrayList<>(forests);
        returned.addAll(islands);
        for (Card land : returned) {
            AssertJUnit.assertTrue(land.getName() + " enters tapped", land.isTapped());
            AssertJUnit.assertTrue(land.getName() + " is a Swamp under Urborg", land.getType().hasSubtype("Swamp"));
            AssertJUnit.assertTrue(land.getName() + " is an enchantment under Enchanted Evening", land.isEnchantment());
        }
        AssertJUnit.assertEquals("the Island returns under its owner's control", islands.get(0).getOwner(),
                islands.get(0).getController());
    }

    // ---- copy effects, forced: Clone really enters as a copy ----

    @Test
    public void testCloneEntersAsCopyUnderBlanketEffects() {
        Player[] p = new Player[1];
        Game game = setup(p);
        addCard("Enchanted Evening", p[0]);
        addCard("Runeclaw Bear", p[0]);
        game.getAction().checkStateEffects(true);
        alwaysCopyWithClone(p[0]);

        Card clone = enter(game, p[0], "Clone");
        AssertJUnit.assertTrue("the copy was taken, so Clone stays", clone.isInZone(ZoneType.Battlefield));
        AssertJUnit.assertEquals("a Clone on the battlefield is a copy of the Bear", "Runeclaw Bear", clone.getName());
        AssertJUnit.assertTrue(clone.isCreature());
        AssertJUnit.assertTrue(clone.isEnchantment());
        AssertJUnit.assertEquals("the original Bear is untouched, plus the copy", 2,
                battlefieldCardsNamed(game, "Runeclaw Bear").size());
    }

    // ---- chains: Clone (Copy layer) -> Life and Limb (static) -> Root Maze (replacement) ----

    @Test
    public void testCopyBecomesLandThroughLifeAndLimbAndThenEntersTapped() {
        Player[] p = new Player[1];
        Game game = setup(p);
        addCard("Life and Limb", p[0]);
        addCard("Root Maze", p[0]);
        Card saproling = addToken("g_1_1_saproling", p[0]);
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertTrue("the Saproling to copy is a Forest land under Life and Limb", saproling.isLand());
        alwaysCopyWithClone(p[0]);

        Card clone = enter(game, p[0], "Clone");

        // no "or it died": the copy has to be taken, otherwise nothing of the chain was exercised
        AssertJUnit.assertTrue("Clone must have entered as a copy and stayed (0/0 Clone would have died)",
                clone.isInZone(ZoneType.Battlefield));
        AssertJUnit.assertTrue("Clone copied the Saproling token, was " + clone.getName(), clone.getType().hasSubtype("Saproling"));
        AssertJUnit.assertTrue("a copy of a Saproling is a land under Life and Limb", clone.isLand());
        AssertJUnit.assertTrue("and a Forest", clone.getType().hasSubtype("Forest"));
        AssertJUnit.assertTrue("it became a land only after copying, Root Maze must still apply", clone.isTapped());
    }

    @Test
    public void testCopyOfSaprolingStaysUntappedWithoutLifeAndLimb() {
        Player[] p = new Player[1];
        Game game = setup(p);
        addCard("Root Maze", p[0]);
        addToken("g_1_1_saproling", p[0]);
        game.getAction().checkStateEffects(true);
        alwaysCopyWithClone(p[0]);

        Card clone = enter(game, p[0], "Clone");

        AssertJUnit.assertTrue(clone.isInZone(ZoneType.Battlefield));
        AssertJUnit.assertTrue("Clone copied the Saproling token, was " + clone.getName(), clone.getType().hasSubtype("Saproling"));
        AssertJUnit.assertFalse("without Life and Limb it is no land", clone.isLand());
        AssertJUnit.assertFalse("so Root Maze must not tap it", clone.isTapped());
    }

    @Test
    public void testCopyBecomesLandThroughLifeAndLimbWithoutRootMazeStaysUntapped() {
        Player[] p = new Player[1];
        Game game = setup(p);
        addCard("Life and Limb", p[0]);
        addToken("g_1_1_saproling", p[0]);
        game.getAction().checkStateEffects(true);
        alwaysCopyWithClone(p[0]);

        Card clone = enter(game, p[0], "Clone");

        AssertJUnit.assertTrue(clone.isInZone(ZoneType.Battlefield));
        AssertJUnit.assertTrue(clone.isLand());
        AssertJUnit.assertTrue(clone.getType().hasSubtype("Forest"));
        AssertJUnit.assertFalse("only Root Maze taps it", clone.isTapped());
    }

    @Test
    public void testCopyOfOtherCreatureIsNotAffectedByLifeAndLimb() {
        Player[] p = new Player[1];
        Game game = setup(p);
        addCard("Life and Limb", p[0]);
        addCard("Root Maze", p[0]);
        addCard("Runeclaw Bear", p[0]);
        game.getAction().checkStateEffects(true);
        alwaysCopyWithClone(p[0]);

        Card clone = enter(game, p[0], "Clone");

        // the only creature is the Bear, so the copy is a Bear: no Saproling, no land, no Root Maze
        AssertJUnit.assertTrue(clone.isInZone(ZoneType.Battlefield));
        AssertJUnit.assertEquals("Runeclaw Bear", clone.getName());
        AssertJUnit.assertFalse(clone.isLand());
        AssertJUnit.assertFalse(clone.isTapped());
    }

    @Test
    public void testCloneWithNothingToCopyIsNeverALand() {
        Player[] p = new Player[1];
        Game game = setup(p);
        addCard("Life and Limb", p[0]);
        addCard("Root Maze", p[0]);
        game.getAction().checkStateEffects(true);
        alwaysCopyWithClone(p[0]);

        // no other creature: the copy has nothing to choose, so it is a 0/0 Clone that dies, and never a land
        Card clone = enter(game, p[0], "Clone");
        AssertJUnit.assertTrue(clone.isInZone(ZoneType.Graveyard));
        AssertJUnit.assertFalse(clone.isLand());
    }

    @Test
    public void testSaprolingTokensOfASimulatedSpellAreTappedLandsUnderLifeAndLimbAndRootMaze() {
        Player[] p = new Player[1];
        Game game = setup(p);
        addCard("Life and Limb", p[0]);
        addCard("Root Maze", p[0]);
        // mana for {1}{G}: Moxen are not Forests, so Life and Limb does not make them creatures (no summoning sickness)
        for (String mox : new String[] { "Mox Emerald", "Mox Jet" }) {
            addCard(mox, p[0]).setTapped(false);
        }
        Card migration = addCardToZone("Saproling Migration", p[0], ZoneType.Hand);
        game.getAction().checkStateEffects(true);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, p[0]);

        GameSimulator sim = createSimulator(p[0]);
        sim.simulateSpellAbility(migration.getSpellAbilities().get(0));
        Game simGame = sim.getSimulatedGameState();

        AssertJUnit.assertEquals("Saproling Migration (unkicked) makes two tokens, was it cast?", 2, saprolingTokens(simGame));
        for (Card c : simGame.getCardsIn(ZoneType.Battlefield)) {
            if (c.isToken() && c.getType().hasSubtype("Saproling")) {
                AssertJUnit.assertTrue("Saproling is a land under Life and Limb", c.isLand());
                AssertJUnit.assertTrue("Saproling token entered tapped (Root Maze)", c.isTapped());
            }
        }
    }
}
