package forge.ai;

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
    public void targetsSelfWithTerrorInHand() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Tolarian Terror", ai, ZoneType.Hand);
        assertTarget(scour, ai);
    }

    @Test
    public void recognizesPayoffsInOwnLibrary() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Cryptic Serpent", ai, ZoneType.Library);
        assertTarget(scour, ai);
    }

    @Test
    public void recognizesDelve() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Gurmag Angler", ai, ZoneType.Hand);
        assertTarget(scour, ai);
    }

    @Test
    public void targetsSelfAtOpponentEndStep() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Tolarian Terror", ai, ZoneType.Hand);
        ai.getGame().getPhaseHandler().devModeSet(PhaseType.END_OF_TURN, opponent, 1);
        assertTarget(scour, ai);
    }

    @Test
    public void avoidsFuelingVisibleOpponentPayoff() {
        SpellAbility scour = setupScour(40, 40);
        addCard("Tolarian Terror", opponent);
        assertTarget(scour, ai);
    }

    @Test
    public void retainsOpponentTargetWithoutPayoff() {
        SpellAbility scour = setupScour(40, 40);
        assertTarget(scour, opponent);
    }

    @Test
    public void prefersEmptyingOpponentLibrary() {
        SpellAbility scour = setupScour(40, 2);
        addCardToZone("Tolarian Terror", ai, ZoneType.Hand);
        assertTarget(scour, opponent);
    }

    @Test
    public void avoidsUnsafeSelfMill() {
        SpellAbility scour = setupScour(11, 40);
        addCardToZone("Tolarian Terror", ai, ZoneType.Hand);
        assertTarget(scour, opponent);
    }

    @Test
    public void accountsForCantripDrawInLibrarySafety() {
        SpellAbility scour = setupScour(12, 40);
        addCardToZone("Tolarian Terror", ai, ZoneType.Hand);
        assertTarget(scour, opponent);
    }

    @Test
    public void doesNotInspectOpponentHiddenCards() {
        SpellAbility scour = setupScour(40, 40);
        addCardToZone("Tolarian Terror", opponent, ZoneType.Hand);
        assertTarget(scour, opponent);
    }

    @Test
    public void doesNotRedirectHostileFollowUp() {
        setupScour(40, 40);
        addCardToZone("Tolarian Terror", ai, ZoneType.Hand);
        SpellAbility ability = addCardToZone("Atrocious Experiment", ai, ZoneType.Hand).getSpellAbilities().get(0);
        ability.setActivatingPlayer(ai);
        AssertJUnit.assertTrue(SpellApiToAi.Converter.get(ability).chkDrawback(ai, ability).willingToPlay());
        AssertJUnit.assertEquals(opponent, ability.getTargets().getFirstTargetedPlayer());
    }

    @Test
    public void leavesDefinedSelfMillUntargeted() {
        setupScour(40, 40);
        SpellAbility ability = addCardToZone("Mental Note", ai, ZoneType.Hand).getSpellAbilities().get(0);
        ability.setActivatingPlayer(ai);
        AssertJUnit.assertTrue(SpellApiToAi.Converter.get(ability).chkDrawback(ai, ability).willingToPlay());
        AssertJUnit.assertFalse(ability.usesTargeting());
    }
}
