package forge.ai.ability;

import forge.ai.AITest;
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
    public void keepsLibrarySafeEvenWithPayoff() {
        SpellAbility scour = setupScour(13, 40);
        addCardToZone("Tolarian Terror", ai, ZoneType.Hand);
        assertTarget(scour, ai);
        Card card = ai.getCardsIn(ZoneType.Library).get(0);
        ai.getZone(ZoneType.Library).remove(card);
        assertTarget(scour, opponent);
    }
}
