package forge.ai.ability;

import forge.ai.AITest;
import forge.ai.GraveyardPlan;
import forge.ai.SpellApiToAi;
import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CounterEnumType;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

public class MillAiTest extends AITest {
    private Player ai;
    private Player opponent;

    private SpellAbility setupScour(int ownLibrary, int opposingLibrary) {
        Game game = initAndCreateGame();
        ai = game.getPlayers().get(1);
        opponent = game.getPlayers().get(0);
        ai.setTeam(0);
        opponent.setTeam(1);
        fillLibrary(ai, ownLibrary);
        fillLibrary(opponent, opposingLibrary);
        addCard("Island", ai);
        Card scour = addCardToZone("Thought Scour", ai, ZoneType.Hand);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
        SpellAbility ability = scour.getSpellAbilities().get(0);
        ability.setActivatingPlayer(ai);
        return ability;
    }

    private void assertTarget(SpellAbility ability, Player expected) {
        AssertJUnit.assertTrue(SpellApiToAi.Converter.get(ability).canPlayWithSubs(ai, ability).willingToPlay());
        AssertJUnit.assertEquals(expected, ability.getTargets().getFirstTargetedPlayer());
    }

    private void replaceOwnLibraryWithIslands() {
        while (!ai.getCardsIn(ZoneType.Library).isEmpty()) {
            ai.getZone(ZoneType.Library).remove(ai.getCardsIn(ZoneType.Library).get(0));
        }
        for (int i = 0; i < 40; i++) {
            addCardToZone("Island", ai, ZoneType.Library);
        }
    }

    @Test
    public void graveyardSelfReturnNeedsPlausibleSpellSupport() {
        SpellAbility scour = setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        Card phoenix = addCardToZone("Arclight Phoenix", ai, ZoneType.Library);
        assertTarget(scour, opponent);
        addCardToZone("Lightning Bolt", ai, ZoneType.Hand);
        assertTarget(scour, opponent);
        addCardToZone("Shock", ai, ZoneType.Hand);
        assertTarget(scour, ai);
        Card rest = addCard("Rest in Peace", opponent);
        assertTarget(scour, opponent);
        opponent.getZone(ZoneType.Battlefield).remove(rest);
        ai.getZone(ZoneType.Library).remove(phoenix);
        addCardToZone("Arclight Phoenix", ai, ZoneType.Graveyard);
        int supported = GraveyardPlan.fuelValue(ai);
        ai.getZone(ZoneType.Hand).remove(ai.getCardsIn(ZoneType.Hand).stream()
                .filter(card -> card.getName().equals("Shock")).findFirst().orElseThrow());
        AssertJUnit.assertTrue(supported > GraveyardPlan.fuelValue(ai));
    }

    @Test
    public void graveyardSelfReturnNeedsEligibleExileFuel() {
        SpellAbility scour = setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        Card ichorid = addCardToZone("Ichorid", ai, ZoneType.Library);
        addCardToZone("Runeclaw Bear", ai, ZoneType.Library);
        assertTarget(scour, opponent);
        Card fuel = addCardToZone("Typhoid Rats", ai, ZoneType.Library);
        assertTarget(scour, ai);
        ai.getZone(ZoneType.Library).remove(fuel);
        ai.getZone(ZoneType.Library).remove(ichorid);
        addCardToZone("Ichorid", ai, ZoneType.Graveyard);
        int unsupported = GraveyardPlan.fuelValue(ai);
        addCardToZone("Typhoid Rats", ai, ZoneType.Graveyard);
        AssertJUnit.assertTrue(GraveyardPlan.fuelValue(ai) > unsupported);
    }

    @Test
    public void unconditionalGraveyardSelfReturnIsUseful() {
        SpellAbility scour = setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        Card squee = addCardToZone("Squee, Goblin Nabob", ai, ZoneType.Library);
        assertTarget(scour, ai);
        ai.getZone(ZoneType.Library).remove(squee);
        addCardToZone("Reassembling Skeleton", ai, ZoneType.Library);
        assertTarget(scour, ai);
    }

    @Test
    public void activatedSelfReturnRespectsExistingRestrictions() {
        SpellAbility scour = setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        Card ghoul = addCardToZone("Ashen Ghoul", ai, ZoneType.Library);
        assertTarget(scour, opponent);
        ai.getZone(ZoneType.Library).remove(ghoul);
        addCardToZone("Ashen Ghoul", ai, ZoneType.Graveyard);
        addCardToZone("Typhoid Rats", ai, ZoneType.Graveyard);
        addCardToZone("Typhoid Rats", ai, ZoneType.Graveyard);
        int unsupported = GraveyardPlan.fuelValue(ai);
        addCardToZone("Typhoid Rats", ai, ZoneType.Graveyard);
        AssertJUnit.assertTrue(GraveyardPlan.fuelValue(ai) > unsupported);
    }

    @Test
    public void unsupportedGraveyardConditionsAreNotAssumedUseful() {
        SpellAbility scour = setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        Card ghoul = addCardToZone("Silversmote Ghoul", ai, ZoneType.Library);
        assertTarget(scour, opponent);
        ai.getZone(ZoneType.Library).remove(ghoul);
        addCardToZone("Bridge from Below", ai, ZoneType.Library);
        assertTarget(scour, opponent);
    }

    @Test
    public void graveyardSelfReturnCanUseSpellSupportInLibrary() {
        SpellAbility scour = setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        addCardToZone("Arclight Phoenix", ai, ZoneType.Library);
        addCardToZone("Lightning Bolt", ai, ZoneType.Hand);
        addCardToZone("Shock", ai, ZoneType.Library);
        assertTarget(scour, ai);
    }

    @Test
    public void graveyardFlashbackCanSupportSpellCountReturn() {
        SpellAbility scour = setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        Card phoenix = addCardToZone("Arclight Phoenix", ai, ZoneType.Library);
        Card bolt = addCardToZone("Lightning Bolt", ai, ZoneType.Hand);
        Card used = addCardToZone("Shock", ai, ZoneType.Graveyard);
        assertTarget(scour, opponent);
        ai.getZone(ZoneType.Graveyard).remove(used);
        Card looting = addCardToZone("Faithless Looting", ai, ZoneType.Graveyard);
        assertTarget(scour, ai);
        ai.getZone(ZoneType.Hand).remove(bolt);
        assertTarget(scour, opponent);
        addCardToZone("Lightning Bolt", ai, ZoneType.Hand);
        ai.getZone(ZoneType.Library).remove(phoenix);
        addCardToZone("Arclight Phoenix", ai, ZoneType.Graveyard);
        int supported = GraveyardPlan.fuelValue(ai);
        ai.getZone(ZoneType.Graveyard).remove(looting);
        AssertJUnit.assertEquals(24, supported - GraveyardPlan.fuelValue(ai));
    }

    @Test
    public void graveyardFlashbackCanSupportNumberedDrawReturn() {
        SpellAbility scour = setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        Card snacker = addCardToZone("Sneaky Snacker", ai, ZoneType.Library);
        Card used = addCardToZone("Divination", ai, ZoneType.Graveyard);
        assertTarget(scour, opponent);
        ai.getZone(ZoneType.Graveyard).remove(used);
        Card looting = addCardToZone("Faithless Looting", ai, ZoneType.Graveyard);
        assertTarget(scour, ai);
        ai.getZone(ZoneType.Library).remove(snacker);
        addCardToZone("Sneaky Snacker", ai, ZoneType.Graveyard);
        int supported = GraveyardPlan.fuelValue(ai);
        ai.getZone(ZoneType.Graveyard).remove(looting);
        AssertJUnit.assertEquals(24, supported - GraveyardPlan.fuelValue(ai));
    }

    @Test
    public void graveyardSpellNeedsItsAdditionalFlashbackCost() {
        SpellAbility scour = setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        addCardToZone("Arclight Phoenix", ai, ZoneType.Library);
        addCardToZone("Lightning Bolt", ai, ZoneType.Hand);
        addCardToZone("Cabal Therapy", ai, ZoneType.Graveyard);
        assertTarget(scour, opponent);
        addCard("Typhoid Rats", ai);
        assertTarget(scour, ai);
    }

    @Test
    public void graveyardJumpStartNeedsDiscardFuel() {
        SpellAbility scour = setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        ai.getZone(ZoneType.Hand).remove(scour.getHostCard());
        addCardToZone("Arclight Phoenix", ai, ZoneType.Graveyard);
        addCardToZone("Lightning Bolt", ai, ZoneType.Library);
        addCardToZone("Shock", ai, ZoneType.Library);
        addCardToZone("Radical Idea", ai, ZoneType.Graveyard);
        int withoutDiscard = GraveyardPlan.fuelValue(ai);
        Card discard = addCardToZone("Island", ai, ZoneType.Hand);
        AssertJUnit.assertEquals(withoutDiscard + 12, GraveyardPlan.fuelValue(ai));
        ai.getZone(ZoneType.Hand).remove(discard);
        AssertJUnit.assertEquals(withoutDiscard, GraveyardPlan.fuelValue(ai));
    }

    @Test
    public void graveyardFlashbackCanSupportLaterNumberedDraw() {
        setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        addCardToZone("Sneaky Snacker", ai, ZoneType.Graveyard);
        Card looting = addCardToZone("Faithless Looting", ai, ZoneType.Graveyard);
        int full = GraveyardPlan.fuelValue(ai);
        ai.drawCards(3);
        AssertJUnit.assertEquals(full - 6, GraveyardPlan.fuelValue(ai));
        ai.getZone(ZoneType.Graveyard).remove(looting);
        AssertJUnit.assertEquals(0, GraveyardPlan.fuelValue(ai));
    }

    @Test
    public void graveyardEscapeCreatureCanSupportOtherSelfReturnTriggers() {
        setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        addCardToZone("Runeclaw Bear", ai, ZoneType.Hand);
        for (int i = 0; i < 6; i++) {
            addCardToZone("Island", ai, ZoneType.Graveyard);
        }
        Card vine = addCardToZone("Vengevine", ai, ZoneType.Graveyard);
        int withoutEscape = GraveyardPlan.fuelValue(ai);
        ai.getZone(ZoneType.Graveyard).remove(vine);
        AssertJUnit.assertEquals(withoutEscape, GraveyardPlan.fuelValue(ai));

        addCardToZone("Kroxa, Titan of Death's Hunger", ai, ZoneType.Graveyard);
        int base = GraveyardPlan.fuelValue(ai);
        vine = addCardToZone("Vengevine", ai, ZoneType.Graveyard);
        AssertJUnit.assertEquals(base + 12, GraveyardPlan.fuelValue(ai));
        ai.getZone(ZoneType.Graveyard).remove(vine);
        addCardToZone("Darklight Phoenix", ai, ZoneType.Graveyard);
        AssertJUnit.assertEquals(base + 12, GraveyardPlan.fuelValue(ai));
    }

    @Test
    public void graveyardSelfReturnDoesNotCountACastTwice() {
        SpellAbility scour = setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        addCardToZone("Arclight Phoenix", ai, ZoneType.Library);
        addCardToZone("Lightning Bolt", ai, ZoneType.Hand);
        scour.setHostCard(ai.getGame().getAction().moveToStack(scour.getHostCard(), scour));
        ai.getGame().getStack().getSpellsCastThisTurn().add(scour);
        AssertJUnit.assertFalse(GraveyardPlan.wantsFuel(ai, scour));
        addCardToZone("Shock", ai, ZoneType.Hand);
        AssertJUnit.assertTrue(GraveyardPlan.wantsFuel(ai, scour));
    }

    @Test
    public void spellCastSelfReturnNeedsEnoughMatchingSpells() {
        SpellAbility scour = setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        Card vine = addCardToZone("Vengevine", ai, ZoneType.Library);
        addCardToZone("Lightning Bolt", ai, ZoneType.Hand);
        Card first = addCardToZone("Runeclaw Bear", ai, ZoneType.Hand);
        assertTarget(scour, opponent);
        Card second = addCardToZone("Typhoid Rats", ai, ZoneType.Library);
        assertTarget(scour, ai);
        Card extra = addCardToZone("Grizzly Bears", ai, ZoneType.Hand);
        assertTarget(scour, ai);
        ai.getZone(ZoneType.Hand).remove(extra);
        SpellAbility cast = first.getFirstSpellAbility();
        cast.setActivatingPlayer(ai);
        cast.setHostCard(ai.getGame().getAction().moveToStack(first, cast));
        ai.getGame().getStack().getSpellsCastThisTurn().add(cast);
        assertTarget(scour, ai);
        cast = second.getFirstSpellAbility();
        cast.setActivatingPlayer(ai);
        cast.setHostCard(ai.getGame().getAction().moveToStack(second, cast));
        ai.getGame().getStack().getSpellsCastThisTurn().add(cast);
        assertTarget(scour, opponent);
        ai.getGame().getStack().getSpellsCastThisTurn().clear();
        addCardToZone("Runeclaw Bear", ai, ZoneType.Hand);
        second = addCardToZone("Typhoid Rats", ai, ZoneType.Library);
        ai.getZone(ZoneType.Library).remove(vine);
        addCardToZone("Vengevine", ai, ZoneType.Graveyard);
        int supported = GraveyardPlan.fuelValue(ai);
        ai.getZone(ZoneType.Library).remove(second);
        AssertJUnit.assertTrue(supported > GraveyardPlan.fuelValue(ai));
    }

    @Test
    public void deathCountSelfReturnNeedsOtherCreatures() {
        SpellAbility scour = setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        Card phoenix = addCardToZone("Darklight Phoenix", ai, ZoneType.Library);
        addCardToZone("Runeclaw Bear", ai, ZoneType.Hand);
        assertTarget(scour, opponent);
        Card second = addCard("Typhoid Rats", ai);
        assertTarget(scour, ai);
        ai.getZone(ZoneType.Library).remove(phoenix);
        addCardToZone("Darklight Phoenix", ai, ZoneType.Graveyard);
        int supported = GraveyardPlan.fuelValue(ai);
        ai.getZone(ZoneType.Battlefield).remove(second);
        AssertJUnit.assertTrue(supported > GraveyardPlan.fuelValue(ai));
        Card dead = addCard("Typhoid Rats", opponent);
        ai.getGame().getAction().moveToGraveyard(dead, null);
        AssertJUnit.assertEquals(supported, GraveyardPlan.fuelValue(ai));
        ai.getGame().getPhaseHandler().devModeSet(PhaseType.MAIN2, opponent);
        AssertJUnit.assertTrue(supported > GraveyardPlan.fuelValue(ai));
    }

    @Test
    public void numberedDrawSelfReturnNeedsAdditionalDraws() {
        SpellAbility scour = setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        Card snacker = addCardToZone("Sneaky Snacker", ai, ZoneType.Library);
        assertTarget(scour, opponent);
        Card draw = addCardToZone("Preordain", ai, ZoneType.Library);
        assertTarget(scour, ai);
        Card limit = addCard("Spirit of the Labyrinth", opponent);
        assertTarget(scour, opponent);
        opponent.getZone(ZoneType.Battlefield).remove(limit);
        ai.getZone(ZoneType.Library).remove(snacker);
        addCardToZone("Sneaky Snacker", ai, ZoneType.Graveyard);
        int supported = GraveyardPlan.fuelValue(ai);
        ai.getZone(ZoneType.Library).remove(draw);
        AssertJUnit.assertTrue(supported > GraveyardPlan.fuelValue(ai));
        ai.drawCards(2);
        AssertJUnit.assertEquals(supported, GraveyardPlan.fuelValue(ai));
        ai.drawCards(1);
        AssertJUnit.assertTrue(supported > GraveyardPlan.fuelValue(ai));
    }

    @Test
    public void conditionalDrawDoesNotJustifySelfMill() {
        SpellAbility scour = setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        addCardToZone("Sneaky Snacker", ai, ZoneType.Library);
        addCardToZone("Raze to the Ground", ai, ZoneType.Hand);
        addCard("Mind Stone", opponent);
        ai.drawCards(1);
        assertTarget(scour, opponent);
        addCardToZone("Preordain", ai, ZoneType.Hand);
        assertTarget(scour, ai);
    }

    @Test
    public void previouslyCastCreatureCanBeCastAgainAfterReturningToHand() {
        setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        Card bear = addCard("Runeclaw Bear", ai);
        SpellAbility cast = bear.getFirstSpellAbility();
        cast.setActivatingPlayer(ai);
        ai.getGame().getStack().getSpellsCastThisTurn().add(cast);
        ai.getGame().getAction().moveToHand(bear, null);
        addCardToZone("Vengevine", ai, ZoneType.Graveyard);
        int supported = GraveyardPlan.fuelValue(ai);
        ai.getGame().getStack().getSpellsCastThisTurn().clear();
        AssertJUnit.assertEquals(12, supported - GraveyardPlan.fuelValue(ai));
    }

    @Test
    public void passedExactCastGetsReducedValueOnlyWithFutureSupport() {
        setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        addCardToZone("Vengevine", ai, ZoneType.Graveyard);
        Card first = addCardToZone("Runeclaw Bear", ai, ZoneType.Hand);
        Card second = addCardToZone("Typhoid Rats", ai, ZoneType.Hand);
        int full = GraveyardPlan.fuelValue(ai);
        for (int i = 0; i < 2; i++) {
            Card previous = addCardToZone("Grizzly Bears", ai, ZoneType.Graveyard);
            SpellAbility cast = previous.getFirstSpellAbility();
            cast.setActivatingPlayer(ai);
            ai.getGame().getStack().getSpellsCastThisTurn().add(cast);
        }
        AssertJUnit.assertEquals(full - 6, GraveyardPlan.fuelValue(ai));
        ai.getGame().getPhaseHandler().devModeSet(PhaseType.MAIN2, opponent);
        AssertJUnit.assertEquals(full - 6, GraveyardPlan.fuelValue(ai));
        ai.getGame().getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
        ai.getZone(ZoneType.Hand).remove(second);
        AssertJUnit.assertEquals(full - 12, GraveyardPlan.fuelValue(ai));
        ai.getGame().getStack().getSpellsCastThisTurn().clear();
        ai.getZone(ZoneType.Hand).remove(first);
        addCardToZone("Runeclaw Bear", ai, ZoneType.Hand);
        addCardToZone("Typhoid Rats", ai, ZoneType.Hand);
        AssertJUnit.assertEquals(full, GraveyardPlan.fuelValue(ai));
    }

    @Test
    public void passedNumberedDrawGetsReducedValueOnlyWithFutureSupport() {
        setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        addCardToZone("Sneaky Snacker", ai, ZoneType.Graveyard);
        Card draw = addCardToZone("Preordain", ai, ZoneType.Hand);
        int full = GraveyardPlan.fuelValue(ai);
        ai.drawCards(3);
        AssertJUnit.assertEquals(full - 6, GraveyardPlan.fuelValue(ai));
        ai.getGame().getPhaseHandler().devModeSet(PhaseType.MAIN2, opponent);
        AssertJUnit.assertEquals(full - 6, GraveyardPlan.fuelValue(ai));
        ai.getGame().getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
        Card limit = addCard("Spirit of the Labyrinth", opponent);
        AssertJUnit.assertEquals(full - 6, GraveyardPlan.fuelValue(ai));
        ai.getZone(ZoneType.Hand).remove(draw);
        AssertJUnit.assertEquals(full - 12, GraveyardPlan.fuelValue(ai));
        addCardToZone("Preordain", ai, ZoneType.Hand);
        ai.resetNumDrawnThisTurn();
        AssertJUnit.assertEquals(full - 6, GraveyardPlan.fuelValue(ai));
        opponent.getZone(ZoneType.Battlefield).remove(limit);
        AssertJUnit.assertEquals(full, GraveyardPlan.fuelValue(ai));
    }

    @Test
    public void reducedReturnValuesShareTheExistingReusableCap() {
        setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        addCardToZone("Runeclaw Bear", ai, ZoneType.Hand);
        addCardToZone("Typhoid Rats", ai, ZoneType.Hand);
        for (int i = 0; i < 2; i++) {
            Card previous = addCardToZone("Grizzly Bears", ai, ZoneType.Graveyard);
            SpellAbility cast = previous.getFirstSpellAbility();
            cast.setActivatingPlayer(ai);
            ai.getGame().getStack().getSpellsCastThisTurn().add(cast);
        }
        int base = GraveyardPlan.fuelValue(ai);
        for (int i = 0; i < 3; i++) {
            addCardToZone("Vengevine", ai, ZoneType.Graveyard);
        }
        AssertJUnit.assertEquals(base + 18, GraveyardPlan.fuelValue(ai));
        for (int i = 1; i <= 3; i++) {
            addCardToZone("Squee, Goblin Nabob", ai, ZoneType.Graveyard);
            AssertJUnit.assertEquals(base + 18 + i * 6, GraveyardPlan.fuelValue(ai));
        }
        addCardToZone("Squee, Goblin Nabob", ai, ZoneType.Graveyard);
        AssertJUnit.assertEquals(base + 36, GraveyardPlan.fuelValue(ai));
    }

    @Test
    public void spellPayoffsNeedReachableSpells() {
        SpellAbility scour = setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        Card terror = addCardToZone("Tolarian Terror", ai, ZoneType.Hand);
        addCardToZone("Counterspell", ai, ZoneType.Library);
        Card militant = addCard("Dryad Militant", opponent);
        assertTarget(scour, opponent);
        ai.getZone(ZoneType.Hand).remove(terror);
        addCardToZone("Ghitu Lavarunner", ai, ZoneType.Hand);
        assertTarget(scour, opponent);
        opponent.getZone(ZoneType.Battlefield).remove(militant);
        assertTarget(scour, ai);
    }

    @Test
    public void reanimationNeedsReachableCreature() {
        SpellAbility scour = setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        addCardToZone("Animate Dead", ai, ZoneType.Hand);
        addCardToZone("Darksteel Colossus", ai, ZoneType.Library);
        assertTarget(scour, opponent);
        addCardToZone("Runeclaw Bear", ai, ZoneType.Library);
        assertTarget(scour, ai);
    }

    @Test
    public void reusableCardItselfMustReachGraveyard() {
        SpellAbility scour = setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        addCardToZone("Deep Analysis", ai, ZoneType.Library);
        Card militant = addCard("Dryad Militant", opponent);
        assertTarget(scour, opponent);
        opponent.getZone(ZoneType.Battlefield).remove(militant);
        assertTarget(scour, ai);
    }

    @Test
    public void deliriumNeedsReachableNewType() {
        SpellAbility scour = setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        addCardToZone("Unholy Heat", ai, ZoneType.Hand);
        addCardToZone("Island", ai, ZoneType.Graveyard);
        addCardToZone("Counterspell", ai, ZoneType.Library);
        Card militant = addCard("Dryad Militant", opponent);
        assertTarget(scour, opponent);
        opponent.getZone(ZoneType.Battlefield).remove(militant);
        assertTarget(scour, ai);
    }

    @Test
    public void undergrowthAndDescendNeedReachablePermanents() {
        SpellAbility scour = setupScour(40, 40);
        while (!ai.getCardsIn(ZoneType.Library).isEmpty()) {
            ai.getZone(ZoneType.Library).remove(ai.getCardsIn(ZoneType.Library).get(0));
        }
        for (int i = 0; i < 40; i++) {
            addCardToZone("Counterspell", ai, ZoneType.Library);
        }
        addCardToZone("Runeclaw Bear", ai, ZoneType.Library);
        Card anafenza = addCard("Anafenza, the Foremost", opponent);
        Card splinterfright = addCardToZone("Splinterfright", ai, ZoneType.Hand);
        assertTarget(scour, opponent);
        ai.getZone(ZoneType.Hand).remove(splinterfright);
        addCardToZone("Akawalli, the Seething Tower", ai, ZoneType.Hand);
        assertTarget(scour, opponent);
        opponent.getZone(ZoneType.Battlefield).remove(anafenza);
        assertTarget(scour, ai);
    }

    @Test
    public void targetsSelfWithTerrorInHandOrLibrary() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Counterspell", ai, ZoneType.Library);
        Card terror = addCardToZone("Tolarian Terror", ai, ZoneType.Hand);
        ai.getGame().getPhaseHandler().devModeSet(PhaseType.END_OF_TURN, opponent, 1);
        assertTarget(scour, ai);
        ai.getZone(ZoneType.Hand).remove(terror);
        ai.getZone(ZoneType.Library).add(terror);
        assertTarget(scour, ai);
    }

    @Test
    public void entryTriggerDeliriumDoesNotRemainAFuturePayoff() {
        SpellAbility scour = setupScour(40, 40);
        Card ishkanah = addCardToZone("Ishkanah, Grafwidow", ai, ZoneType.Hand);
        assertTarget(scour, ai);
        ai.getZone(ZoneType.Hand).remove(ishkanah);
        addCard("Ishkanah, Grafwidow", ai);
        assertTarget(scour, opponent);
    }

    @Test
    public void recognizesSpellMasteryAndUndergrowthPayoffs() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Ghitu Lavarunner", ai, ZoneType.Hand);
        assertTarget(scour, opponent);
        addCardToZone("Counterspell", ai, ZoneType.Graveyard);
        assertTarget(scour, opponent);
        addCardToZone("Counterspell", ai, ZoneType.Graveyard);
        assertTarget(scour, opponent);

        Card lavarunner = addCardToZone("Ghitu Lavarunner", ai, ZoneType.Hand);
        ai.getZone(ZoneType.Hand).remove(lavarunner);
        addCardToZone("Splinterfright", ai, ZoneType.Hand);
        assertTarget(scour, ai);
        addCardToZone("Runeclaw Bear", ai, ZoneType.Library);
        assertTarget(scour, ai);
    }

    @Test
    public void recognizesDescendEightAfterDescendFour() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Akawalli, the Seething Tower", ai, ZoneType.Hand);
        for (int i = 0; i < 4; i++) {
            addCardToZone("Runeclaw Bear", ai, ZoneType.Graveyard);
        }
        assertTarget(scour, ai);
        for (int i = 0; i < 4; i++) {
            addCardToZone("Runeclaw Bear", ai, ZoneType.Graveyard);
        }
        assertTarget(scour, ai);
        addCardToZone("Runeclaw Bear", ai, ZoneType.Graveyard);
        assertTarget(scour, opponent);
    }

    @Test
    public void descendFourHasOneReserveInsteadOfAnEightCardThreshold() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Echo of Dusk", ai, ZoneType.Hand);
        for (int i = 0; i < 4; i++) {
            addCardToZone("Runeclaw Bear", ai, ZoneType.Graveyard);
        }
        int atThreshold = GraveyardPlan.fuelValue(ai);
        assertTarget(scour, ai);
        addCardToZone("Runeclaw Bear", ai, ZoneType.Graveyard);
        int withReserve = GraveyardPlan.fuelValue(ai);
        AssertJUnit.assertTrue(withReserve > atThreshold);
        assertTarget(scour, opponent);
        addCardToZone("Runeclaw Bear", ai, ZoneType.Graveyard);
        AssertJUnit.assertEquals(withReserve, GraveyardPlan.fuelValue(ai));
    }

    @Test
    public void recognizesReusableGraveyardPayoffs() {
        SpellAbility scour = setupScour(40, 40);
        Card mutineer = addCardToZone("Amphin Mutineer", ai, ZoneType.Library);
        assertTarget(scour, ai);
        ai.getZone(ZoneType.Library).remove(mutineer);
        assertTarget(scour, opponent);
        Card farm = addCardToZone("Farm", ai, ZoneType.Library);
        assertTarget(scour, ai);
        ai.getZone(ZoneType.Library).remove(farm);
        assertTarget(scour, opponent);
    }

    @Test
    public void recognizesOptionalCollectEvidence() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Spotlight Falcon", ai, ZoneType.Hand);
        assertTarget(scour, ai);
    }

    @Test
    public void collectEvidenceNeedsReachableManaValueInLibrary() {
        SpellAbility scour = setupScour(40, 40);
        while (!ai.getCardsIn(ZoneType.Library).isEmpty()) {
            ai.getZone(ZoneType.Library).remove(ai.getCardsIn(ZoneType.Library).get(0));
        }
        for (int i = 0; i < 40; i++) {
            addCardToZone("Island", ai, ZoneType.Library);
        }
        addCardToZone("Spotlight Falcon", ai, ZoneType.Hand);
        addCardToZone("Island", ai, ZoneType.Graveyard);
        assertTarget(scour, opponent);
        addCardToZone("Counterspell", ai, ZoneType.Library);
        Card militant = addCard("Dryad Militant", opponent);
        assertTarget(scour, opponent);
        opponent.getZone(ZoneType.Battlefield).remove(militant);
        assertTarget(scour, opponent);
        addCardToZone("Counterspell", ai, ZoneType.Library);
        assertTarget(scour, ai);
        ai.getZone(ZoneType.Library).remove(ai.getCardsIn(ZoneType.Library).stream()
                .filter(card -> card.getName().equals("Counterspell")).findFirst().orElseThrow());
        addCardToZone("Divination", ai, ZoneType.Graveyard);
        assertTarget(scour, ai);
    }

    @Test
    public void variableCollectEvidenceCanUseReachableManaValue() {
        SpellAbility scour = setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        addCardToZone("Urgent Necropsy", ai, ZoneType.Hand);
        assertTarget(scour, opponent);
        addCardToZone("Counterspell", ai, ZoneType.Library);
        assertTarget(scour, ai);
        int empty = GraveyardPlan.fuelValue(ai);
        addCardToZone("Counterspell", ai, ZoneType.Graveyard);
        AssertJUnit.assertTrue(GraveyardPlan.fuelValue(ai) > empty);
    }

    @Test
    public void collectEvidenceCanProgressAcrossMultipleMills() {
        SpellAbility scour = setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        addCardToZone("Spotlight Falcon", ai, ZoneType.Hand);
        for (int i = 0; i < 3; i++) {
            addCardToZone("Lightning Bolt", ai, ZoneType.Library);
        }
        assertTarget(scour, opponent);
        addCardToZone("Lightning Bolt", ai, ZoneType.Library);
        assertTarget(scour, ai);
    }

    @Test
    public void visibleDescendStopsDiscouragingMillAfterReserve() {
        SpellAbility scour = setupScour(40, 40);
        addCard("Coati Scavenger", opponent);
        for (int i = 0; i < 4; i++) {
            addCardToZone("Island", opponent, ZoneType.Graveyard);
        }
        assertTarget(scour, ai);
        addCardToZone("Island", opponent, ZoneType.Graveyard);
        assertTarget(scour, opponent);
    }

    @Test
    public void escapeNeedsEligibleFuelAndStopsAfterReserve() {
        SpellAbility scour = setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        Card escape = addCardToZone("Runeclaw Bear", ai, ZoneType.Graveyard);
        escape.addIntrinsicKeyword("Escape:1 G ExileFromGrave<2/Instant.Other/other>");
        assertTarget(scour, opponent);
        addCardToZone("Counterspell", ai, ZoneType.Library);
        assertTarget(scour, ai);
        for (int i = 0; i < 3; i++) {
            addCardToZone("Counterspell", ai, ZoneType.Graveyard);
        }
        assertTarget(scour, opponent);
    }

    @Test
    public void visibleEscapeStopsDiscouragingMillAfterReserve() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Sleep of the Dead", opponent, ZoneType.Graveyard);
        for (int i = 0; i < 3; i++) {
            addCardToZone("Island", opponent, ZoneType.Graveyard);
        }
        assertTarget(scour, ai);
        addCardToZone("Island", opponent, ZoneType.Graveyard);
        assertTarget(scour, opponent);
    }

    @Test
    public void costReductionUsesEachCardsGenericManaRequirement() {
        SpellAbility scour = setupScour(40, 40);
        replaceOwnLibraryWithIslands();
        addCardToZone("Counterspell", ai, ZoneType.Library);
        Card serpent = addCardToZone("Cryptic Serpent", ai, ZoneType.Hand);
        for (int i = 0; i < 4; i++) {
            addCardToZone("Counterspell", ai, ZoneType.Graveyard);
        }
        int four = GraveyardPlan.fuelValue(ai);
        assertTarget(scour, ai);
        addCardToZone("Counterspell", ai, ZoneType.Graveyard);
        int five = GraveyardPlan.fuelValue(ai);
        AssertJUnit.assertTrue(five > four);
        assertTarget(scour, opponent);
        addCardToZone("Counterspell", ai, ZoneType.Graveyard);
        int six = GraveyardPlan.fuelValue(ai);
        AssertJUnit.assertTrue(six > five && six - five < five - four);
        addCardToZone("Counterspell", ai, ZoneType.Graveyard);
        AssertJUnit.assertEquals(six, GraveyardPlan.fuelValue(ai));

        ai.getZone(ZoneType.Hand).remove(serpent);
        addCardToZone("Shambling Attendants", ai, ZoneType.Hand);
        int seven = GraveyardPlan.fuelValue(ai);
        addCardToZone("Island", ai, ZoneType.Graveyard);
        int eight = GraveyardPlan.fuelValue(ai);
        AssertJUnit.assertTrue(eight > seven);
        addCardToZone("Island", ai, ZoneType.Graveyard);
        AssertJUnit.assertEquals(eight, GraveyardPlan.fuelValue(ai));
    }

    @Test
    public void recognizesLeavingGraveyardBatchTrigger() {
        SpellAbility scour = setupScour(40, 40);
        addCard("Tormod, the Desecrator", ai);
        assertTarget(scour, opponent);
        addCardToZone("Island", ai, ZoneType.Graveyard);
        assertTarget(scour, opponent);
        addCard("Scavenging Ooze", ai);
        assertTarget(scour, ai);
    }

    @Test
    public void opponentLeavingGraveyardPayoffUsesOnlyVisibleOutlets() {
        SpellAbility scour = setupScour(40, 40);
        addCard("Tormod, the Desecrator", opponent);
        addCardToZone("Island", opponent, ZoneType.Graveyard);
        addCardToZone("Scavenging Ooze", opponent, ZoneType.Hand);
        assertTarget(scour, opponent);
        addCard("Scavenging Ooze", opponent);
        assertTarget(scour, ai);
    }

    @Test
    public void recognizesCollectEvidenceInTriggeredAbility() {
        SpellAbility scour = setupScour(40, 40);
        addCard("Sample Collector", ai);
        assertTarget(scour, ai);
    }

    @Test
    public void doesNotTreatOtherZonesAsGraveyardCountPayoffs() {
        SpellAbility scour = setupScour(40, 40);
        Card bear = addCardToZone("Runeclaw Bear", ai, ZoneType.Hand);
        bear.addStaticAbility("Mode$ Continuous | AffectedDefined$ Self | AddPower$ 1"
                + " | IsPresent$ Creature.YouOwn | PresentZone$ Hand | PresentCompare$ GE2");
        assertTarget(scour, opponent);
        bear.addStaticAbility("Mode$ Continuous | AffectedDefined$ Self | AddPower$ 1"
                + " | IsPresent$ Creature.YouOwn | PresentZone$ Graveyard | PresentCompare$ GEX");
        assertTarget(scour, opponent);
    }

    @Test
    public void recognizesCanonicalConditionScriptWithoutDelimiterSpaces() {
        SpellAbility scour = setupScour(40, 40);
        Card bear = addCardToZone("Runeclaw Bear", ai, ZoneType.Hand);
        bear.setSVar("TestCondition", "DB$ Pump | Condition$Threshold | Defined$ Self | NumAtt$ 1");
        assertTarget(scour, ai);
        for (int i = 0; i < 7; i++) {
            addCardToZone("Island", ai, ZoneType.Graveyard);
        }
        assertTarget(scour, opponent);
    }

    @Test
    public void recognizesSpellMasteryWithSpellsToMill() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Ghitu Lavarunner", ai, ZoneType.Hand);
        assertTarget(scour, opponent);
        addCardToZone("Counterspell", ai, ZoneType.Library);
        assertTarget(scour, ai);
        addCardToZone("Counterspell", ai, ZoneType.Graveyard);
        addCardToZone("Counterspell", ai, ZoneType.Graveyard);
        assertTarget(scour, opponent);
    }

    @Test
    public void reanimationEntryTriggerIsOnlyAPayoffBeforeEntering() {
        SpellAbility scour = setupScour(40, 40);
        Card animateDead = addCardToZone("Animate Dead", ai, ZoneType.Hand);
        assertTarget(scour, ai);
        ai.getZone(ZoneType.Hand).remove(animateDead);
        addCard("Animate Dead", ai);
        assertTarget(scour, opponent);
    }

    @Test
    public void reanimationDoesNotHelpWithoutCreaturesInLibrary() {
        SpellAbility scour = setupScour(40, 40);
        while (!ai.getCardsIn(ZoneType.Library).isEmpty()) {
            ai.getZone(ZoneType.Library).remove(ai.getCardsIn(ZoneType.Library).get(0));
        }
        for (int i = 0; i < 40; i++) {
            addCardToZone("Island", ai, ZoneType.Library);
        }
        addCardToZone("Animate Dead", ai, ZoneType.Hand);
        assertTarget(scour, opponent);
    }

    @Test
    public void graveyardOnlySelfReturnInHandIsNotReanimation() {
        SpellAbility scour = setupScour(40, 40);
        Card skeleton = addCardToZone("Reassembling Skeleton", ai, ZoneType.Hand);
        assertTarget(scour, opponent);
        ai.getZone(ZoneType.Hand).remove(skeleton);
        Card ghoul = addCardToZone("Ashen Ghoul", ai, ZoneType.Hand);
        assertTarget(scour, opponent);
        ai.getZone(ZoneType.Hand).remove(ghoul);
        addCard("Phyrexian Reclamation", ai);
        assertTarget(scour, ai);
    }

    @Test
    public void recognizesDelveInHandAndFlashbackInLibrary() {
        SpellAbility scour = setupScour(40, 40);
        Card angler = addCardToZone("Gurmag Angler", ai, ZoneType.Hand);
        assertTarget(scour, ai);
        ai.getZone(ZoneType.Hand).remove(angler);
        assertTarget(scour, opponent);
        addCardToZone("Deep Analysis", ai, ZoneType.Library);
        assertTarget(scour, ai);
    }

    @Test
    public void recognizesJumpStartAndRetraceInLibrary() {
        SpellAbility scour = setupScour(40, 40);
        Card jumpStart = addCardToZone("Radical Idea", ai, ZoneType.Library);
        assertTarget(scour, ai);
        ai.getZone(ZoneType.Library).remove(jumpStart);
        addCardToZone("Raven's Crime", ai, ZoneType.Library);
        assertTarget(scour, ai);
    }

    @Test
    public void onlyAvoidsFeedingRelevantOpponentGraveyardPayoffs() {
        SpellAbility scour = setupScour(40, 40);
        Card flashback = addCardToZone("Deep Analysis", opponent, ZoneType.Graveyard);
        assertTarget(scour, opponent);
        Card angler = addCard("Gurmag Angler", opponent);
        opponent.getZone(ZoneType.Graveyard).remove(flashback);
        assertTarget(scour, opponent);
        opponent.getZone(ZoneType.Battlefield).remove(angler);
        addCardToZone("Sleep of the Dead", opponent, ZoneType.Graveyard);
        assertTarget(scour, ai);
    }

    @Test
    public void doesNotSelfMillIntoExileReplacement() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Tolarian Terror", ai, ZoneType.Hand);
        addCard("Rest in Peace", opponent);
        assertTarget(scour, opponent);
    }

    @Test
    public void leylineOnlyBlocksSelfMillWhenTheOpponentControlsIt() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Counterspell", ai, ZoneType.Library);
        addCardToZone("Tolarian Terror", ai, ZoneType.Hand);
        Card leyline = addCard("Leyline of the Void", opponent);
        assertTarget(scour, opponent);
        opponent.getZone(ZoneType.Battlefield).remove(leyline);
        addCard("Leyline of the Void", ai);
        assertTarget(scour, ai);
    }

    @Test
    public void selfMillsIntoExileToAvoidFuelingOpponentsEscape() {
        SpellAbility scour = setupScour(40, 40);
        addCard("Leyline of the Void", opponent);
        addCardToZone("Sleep of the Dead", opponent, ZoneType.Graveyard);
        assertTarget(scour, ai);
    }

    @Test
    public void doesNotAvoidMillingOpponentWhenTheirCardsAreExiled() {
        SpellAbility scour = setupScour(40, 40);
        addCard("Anurid Barkripper", opponent);
        assertTarget(scour, ai);
        Card leyline = addCard("Leyline of the Void", ai);
        assertTarget(scour, opponent);
        ai.getZone(ZoneType.Battlefield).remove(leyline);
        Card rest = addCard("Rest in Peace", opponent);
        assertTarget(scour, opponent);
        opponent.getZone(ZoneType.Battlefield).remove(rest);
        Card wheel = addCard("Wheel of Sun and Moon", opponent);
        wheel.attachToEntity(opponent, null);
        assertTarget(scour, opponent);
        opponent.getZone(ZoneType.Battlefield).remove(wheel);
        addCard("Anafenza, the Foremost", ai);
        assertTarget(scour, ai);
        while (!opponent.getCardsIn(ZoneType.Library).isEmpty()) {
            opponent.getZone(ZoneType.Library).remove(opponent.getCardsIn(ZoneType.Library).get(0));
        }
        for (int i = 0; i < 40; i++) {
            addCardToZone("Island", opponent, ZoneType.Library);
        }
        assertTarget(scour, ai);
    }

    @Test
    public void doesNotSelfMillIntoLethalLifeLossTriggers() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Gurmag Angler", ai, ZoneType.Hand);
        Card ascension = addCard("Bloodchief Ascension", opponent);
        ai.setLife(4, null);
        assertTarget(scour, ai);
        ascension.setCounters(CounterEnumType.QUEST, 3);
        assertTarget(scour, opponent);
        ai.setLife(5, null);
        assertTarget(scour, opponent);
        ai.setLife(6, null);
        assertTarget(scour, opponent);
        ai.setLife(7, null);
        assertTarget(scour, ai);
    }

    @Test
    public void doesNotSelfMillIntoLethalOpponentLifeLossTrigger() {
        SpellAbility scour = setupScour(40, 0);
        for (int i = 0; i < 40; i++) {
            addCardToZone("Island", opponent, ZoneType.Library);
        }
        addCardToZone("Gurmag Angler", ai, ZoneType.Hand);
        addCard("Dreadhound", opponent);
        ai.setLife(3, null);
        assertTarget(scour, ai);
        ai.setLife(2, null);
        assertTarget(scour, opponent);
    }

    @Test
    public void doesNotSelfMillIntoLethalDamageTriggers() {
        SpellAbility scour = setupScour(40, 40);
        while (!opponent.getCardsIn(ZoneType.Library).isEmpty()) {
            opponent.getZone(ZoneType.Library).remove(opponent.getCardsIn(ZoneType.Library).get(0));
        }
        for (int i = 0; i < 40; i++) {
            addCardToZone("Island", opponent, ZoneType.Library);
        }
        addCardToZone("Gurmag Angler", ai, ZoneType.Hand);
        addCard("Syr Konrad, the Grim", opponent);
        ai.setLife(3, null);
        assertTarget(scour, ai);
        ai.setLife(2, null);
        assertTarget(scour, opponent);
    }

    @Test
    public void lethalMillCheckRespectsPartialGraveyardRedirection() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Gurmag Angler", ai, ZoneType.Hand);
        Card ascension = addCard("Bloodchief Ascension", opponent);
        ascension.setCounters(CounterEnumType.QUEST, 3);
        addCard("Dryad Militant", opponent);
        while (!ai.getCardsIn(ZoneType.Library).isEmpty()) {
            ai.getZone(ZoneType.Library).remove(ai.getCardsIn(ZoneType.Library).get(0));
        }
        for (int i = 0; i < 39; i++) {
            addCardToZone("Counterspell", ai, ZoneType.Library);
        }
        addCardToZone("Island", ai, ZoneType.Library);
        ai.setLife(4, null);
        assertTarget(scour, ai);
    }

    @Test
    public void avoidsLethalMillFromCommandZoneTrigger() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Gurmag Angler", ai, ZoneType.Hand);
        Card guildmage = addCard("Duskmantle Guildmage", opponent);
        SpellAbility ability = guildmage.getSpellAbilities().stream()
                .filter(sa -> sa.getApi() == ApiType.Effect).findFirst().orElseThrow();
        ability.setActivatingPlayer(opponent);
        AbilityUtils.resolve(ability);
        AssertJUnit.assertEquals(1, opponent.getCardsIn(ZoneType.Command).size());
        ai.setLife(2, null);
        assertTarget(scour, opponent);
    }

    @Test
    public void targetsSelfForDeliriumUntilItIsAchieved() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Unholy Heat", ai, ZoneType.Hand);
        assertTarget(scour, ai);
        addCardToZone("Island", ai, ZoneType.Graveyard);
        addCardToZone("Counterspell", ai, ZoneType.Graveyard);
        addCardToZone("Divination", ai, ZoneType.Graveyard);
        addCardToZone("Runeclaw Bear", ai, ZoneType.Graveyard);
        assertTarget(scour, ai);
        addCardToZone("Runeclaw Bear", ai, ZoneType.Graveyard);
        assertTarget(scour, opponent);
    }

    @Test
    public void targetsSelfForThresholdUntilItIsAchieved() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Cabal Ritual", ai, ZoneType.Hand);
        assertTarget(scour, ai);
        for (int i = 0; i < 7; i++) {
            addCardToZone("Island", ai, ZoneType.Graveyard);
        }
        assertTarget(scour, opponent);
    }

    @Test
    public void recognizesBattlefieldDeliriumTriggers() {
        SpellAbility scour = setupScour(40, 40);
        addCard("Manic Scribe", ai);
        assertTarget(scour, ai);
    }

    @Test
    public void avoidsFuelingVisibleOpponentDeliriumWithoutInspectingTheirHand() {
        SpellAbility scour = setupScour(40, 40);
        Card hidden = addCardToZone("Unholy Heat", opponent, ZoneType.Hand);
        assertTarget(scour, opponent);
        opponent.getZone(ZoneType.Hand).remove(hidden);
        addCard("Manic Scribe", opponent);
        assertTarget(scour, ai);
        addCardToZone("Island", opponent, ZoneType.Graveyard);
        addCardToZone("Counterspell", opponent, ZoneType.Graveyard);
        addCardToZone("Divination", opponent, ZoneType.Graveyard);
        addCardToZone("Runeclaw Bear", opponent, ZoneType.Graveyard);
        assertTarget(scour, ai);
        addCardToZone("Island", opponent, ZoneType.Graveyard);
        assertTarget(scour, opponent);
    }

    @Test
    public void doesNotMillForDeliriumWhenTheLibraryHasNoNewTypes() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Unholy Heat", ai, ZoneType.Hand);
        addCardToZone("Runeclaw Bear", ai, ZoneType.Graveyard);
        assertTarget(scour, opponent);
    }

    @Test
    public void recognizesGraveyardThresholdTriggers() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Persistent Marshstalker", ai, ZoneType.Graveyard);
        assertTarget(scour, ai);
    }

    @Test
    public void recognizesGraveyardDeliriumActivations() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Resurrected Cultist", ai, ZoneType.Graveyard);
        addCardToZone("Island", ai, ZoneType.Library);
        assertTarget(scour, ai);
    }

    @Test
    public void recognizesThresholdGraveyardCountBranches() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Rancid Earth", ai, ZoneType.Hand);
        assertTarget(scour, ai);
        for (int i = 0; i < 7; i++) {
            addCardToZone("Island", ai, ZoneType.Graveyard);
        }
        assertTarget(scour, opponent);
    }

    @Test
    public void doesNotMistakeOtherGraveyardCountsForThreshold() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Syndicate Infiltrator", ai, ZoneType.Hand);
        assertTarget(scour, opponent);
    }

    @Test
    public void recognizesThresholdOnNestedSubabilities() {
        SpellAbility scour = setupScour(40, 40);
        Card spell = addCardToZone("Kamahl's Sledge", ai, ZoneType.Hand);
        assertTarget(scour, ai);
        ai.getZone(ZoneType.Hand).remove(spell);
        addCard("Shoreline Looter", ai);
        assertTarget(scour, ai);
    }

    @Test
    public void recognizesAlternativeDeliriumCounts() {
        SpellAbility scour = setupScour(40, 40);
        Card spell = addCardToZone("To the Slaughter", ai, ZoneType.Hand);
        assertTarget(scour, ai);
        ai.getZone(ZoneType.Hand).remove(spell);
        addCardToZone("A-Unholy Heat", ai, ZoneType.Hand);
        assertTarget(scour, ai);
    }

    @Test
    public void recognizesThresholdOnFlashbackSpells() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Grizzly Fate", ai, ZoneType.Graveyard);
        assertTarget(scour, ai);
    }

    @Test
    public void recognizesBattlefieldDeliriumReplacementEffects() {
        SpellAbility scour = setupScour(40, 40);
        addCard("The Rollercrusher Ride", ai);
        assertTarget(scour, ai);
    }

    @Test
    public void scoresOnlyUsefulThresholdAndDeliriumProgress() {
        setupScour(40, 40);
        addCardToZone("Island", ai, ZoneType.Graveyard);
        AssertJUnit.assertEquals(0, GraveyardPlan.fuelValue(ai));
        Card ritual = addCardToZone("Cabal Ritual", ai, ZoneType.Hand);
        int oneCard = GraveyardPlan.fuelValue(ai);
        for (int i = 0; i < 6; i++) {
            addCardToZone("Island", ai, ZoneType.Graveyard);
        }
        int threshold = GraveyardPlan.fuelValue(ai);
        AssertJUnit.assertTrue(threshold > oneCard);
        addCardToZone("Island", ai, ZoneType.Graveyard);
        AssertJUnit.assertEquals(threshold, GraveyardPlan.fuelValue(ai));
        ai.getZone(ZoneType.Hand).remove(ritual);
        addCardToZone("Unholy Heat", ai, ZoneType.Hand);
        int oneType = GraveyardPlan.fuelValue(ai);
        addCardToZone("Island", ai, ZoneType.Graveyard);
        AssertJUnit.assertEquals(oneType, GraveyardPlan.fuelValue(ai));
        addCardToZone("Counterspell", ai, ZoneType.Graveyard);
        AssertJUnit.assertTrue(GraveyardPlan.fuelValue(ai) > oneType);
    }

    @Test
    public void keepsLibrarySafeEvenWithPayoff() {
        SpellAbility scour = setupScour(13, 40);
        ai.getZone(ZoneType.Library).remove(ai.getCardsIn(ZoneType.Library).get(0));
        addCardToZone("Counterspell", ai, ZoneType.Library);
        addCardToZone("Tolarian Terror", ai, ZoneType.Hand);
        assertTarget(scour, ai);
        Card card = ai.getCardsIn(ZoneType.Library).get(0);
        ai.getZone(ZoneType.Library).remove(card);
        assertTarget(scour, opponent);
    }
}
