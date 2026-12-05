package forge.ai.ability;

import org.testng.AssertJUnit;
import org.testng.SkipException;
import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.ai.LobbyPlayerAi;
import forge.game.Game;
import forge.game.ability.AbilityFactory;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * The StrictMaxRolls$ hint of {@link RollPlanarDiceAi}: a plane that sets it gets no extra Main 2 rolls beyond
 * MaxRollsPerTurn. Llanowar sets it, because there every creature taps for mana and chaos untaps them all, so the
 * "spend the surplus mana on another roll" window never closes and the AI re-used its tap abilities again and again.
 *
 * Kept apart from RollPlanarDiceAiTest. Runs under the Reckless profile (roll chance 100, hesitation 0, minimum turn 1,
 * one roll per turn), so no chance is involved.
 *
 * mvn -pl forge-gui-desktop test -Dtest=RollPlanarDiceAiStrictMaxRollsTest -DfailIfNoTests=false
 */
public class RollPlanarDiceAiStrictMaxRollsTest extends AITest {
    private static final String LOOSE = "Mode$ Always | MinTurn$ 0";
    private static final String STRICT = "Mode$ Always | MinTurn$ 0 | StrictMaxRolls$ True";

    private final RollPlanarDiceAi planarAi = new RollPlanarDiceAi();
    private Game game;
    private Player ai;

    private void startInMain2() {
        game = initAndCreateGame();
        ai = game.getPlayers().get(1);
        ((LobbyPlayerAi) ai.getLobbyPlayer()).setAiProfile("Reckless");
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
    }

    private Card plane(final String hint) {
        final Card plane = addCardToZone("Grizzly Bears", ai, ZoneType.Exile);
        plane.setSVar("AIRollPlanarDieParams", hint);
        return plane;
    }

    private SpellAbility roll(final int cost) {
        final Card host = addCardToZone("Fractured Powerstone", ai, ZoneType.Command);
        final SpellAbility roll = AbilityFactory.getAbility(
                "ST$ RollPlanarDice | Cost$ " + cost + " | SpecialAction$ True", host);
        roll.setActivatingPlayer(ai);
        return roll;
    }

    private void giveMana(final int lands) {
        for (int i = 0; i < lands; i++) {
            addCardToZone("Forest", ai, ZoneType.Battlefield);
        }
    }

    @Test
    public void withoutTheHintMain2KeepsRollingWhileTheManaLasts() {
        startInMain2();
        giveMana(6);
        final Card plane = plane(LOOSE);
        AssertJUnit.assertTrue(planarAi.willRollOnPlane(ai, roll(0), plane));
        game.getPhaseHandler().incPlanarDiceSpecialActionThisTurn();
        AssertJUnit.assertTrue(planarAi.willRollOnPlane(ai, roll(1), plane));
        game.getPhaseHandler().incPlanarDiceSpecialActionThisTurn();
        AssertJUnit.assertTrue(planarAi.willRollOnPlane(ai, roll(2), plane));
    }

    @Test
    public void strictHintRollsOnceThenStopsDespiteTheMana() {
        startInMain2();
        giveMana(6);
        final Card plane = plane(STRICT);
        AssertJUnit.assertTrue(planarAi.willRollOnPlane(ai, roll(0), plane));
        game.getPhaseHandler().incPlanarDiceSpecialActionThisTurn();
        AssertJUnit.assertFalse(planarAi.willRollOnPlane(ai, roll(1), plane));
    }

    @Test
    public void strictHintStillHonoursAHigherMaxRollsPerTurn() {
        startInMain2();
        giveMana(6);
        final Card plane = plane(STRICT + " | MaxRollsPerTurn$ 2");
        game.getPhaseHandler().incPlanarDiceSpecialActionThisTurn();
        AssertJUnit.assertTrue(planarAi.willRollOnPlane(ai, roll(1), plane));
        game.getPhaseHandler().incPlanarDiceSpecialActionThisTurn();
        AssertJUnit.assertFalse(planarAi.willRollOnPlane(ai, roll(2), plane));
    }

    @Test
    public void llanowarIsStrict() throws java.io.IOException {
        // plane cards are not in the paper card database AITest builds cards from, so read the script itself
        java.nio.file.Path script = java.nio.file.Paths.get("..", "forge-gui", "res", "cardsfolder", "l", "llanowar.txt");
        if (!java.nio.file.Files.exists(script)) {
            script = java.nio.file.Paths.get("forge-gui", "res", "cardsfolder", "l", "llanowar.txt");
        }
        if (!java.nio.file.Files.exists(script)) {
            throw new SkipException("llanowar.txt not found from the test working directory");
        }
        String hint = null;
        for (final String line : java.nio.file.Files.readAllLines(script)) {
            if (line.startsWith("SVar:AIRollPlanarDieParams:")) {
                hint = line;
            }
        }
        AssertJUnit.assertNotNull("Llanowar has no AIRollPlanarDieParams hint", hint);
        AssertJUnit.assertTrue("Llanowar hint: " + hint, hint.contains("StrictMaxRolls$ True"));
    }
}
