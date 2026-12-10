package forge.ai.ability;

import forge.ai.AITest;
import forge.ai.GraveyardPlan;
import forge.ai.SpellApiToAi;
import forge.game.Game;
import forge.game.card.Card;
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

    @Test
    public void targetsSelfWithTerrorInHandOrLibrary() {
        SpellAbility scour = setupScour(40, 40);
        Card terror = addCardToZone("Tolarian Terror", ai, ZoneType.Hand);
        ai.getGame().getPhaseHandler().devModeSet(PhaseType.END_OF_TURN, opponent, 1);
        assertTarget(scour, ai);
        ai.getZone(ZoneType.Hand).remove(terror);
        ai.getZone(ZoneType.Library).add(terror);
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
    public void targetsSelfForDeliriumUntilItIsAchieved() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Unholy Heat", ai, ZoneType.Hand);
        assertTarget(scour, ai);
        addCardToZone("Island", ai, ZoneType.Graveyard);
        addCardToZone("Counterspell", ai, ZoneType.Graveyard);
        addCardToZone("Divination", ai, ZoneType.Graveyard);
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
        addCardToZone("Tolarian Terror", ai, ZoneType.Hand);
        assertTarget(scour, ai);
        Card card = ai.getCardsIn(ZoneType.Library).get(0);
        ai.getZone(ZoneType.Library).remove(card);
        assertTarget(scour, opponent);
    }
}
