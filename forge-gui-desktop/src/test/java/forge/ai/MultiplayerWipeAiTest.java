package forge.ai;

import forge.game.Game;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

/** Board wipes with several opponents: the AI compares its losses with every opponent's, not just one. */
public class MultiplayerWipeAiTest extends AITest {

    private Player setUp(Game game, String land, int lands) {
        Player ai = game.getPlayers().get(1);
        for (int i = 0; i < lands; i++) {
            addCard(land, ai);
        }
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
        game.getAction().checkStateEffects(true);
        return ai;
    }

    private AiPlayDecision decide(Player ai, String spell) {
        Card c = addCardToZone(spell, ai, ZoneType.Hand);
        SpellAbility sa = c.getFirstSpellAbility();
        sa.setActivatingPlayer(ai);
        return ((PlayerControllerAi) ai.getController()).getAi().canPlaySa(sa);
    }

    // Each case is run with the creatures on either opponent, so it does not depend on which one comes first.

    @Test
    public void testWrathNotCastToTradeWithOneOfSeveralOpponents() {
        for (int seat : new int[] {0, 2}) {
            Game game = initAndCreateThreePlayerGame();
            Player ai = setUp(game, "Plains", 4);
            addCards("Serra Angel", 2, ai);
            addCards("Serra Angel", 3, game.getPlayers().get(seat));
            // the other opponent has no creatures: wiping only trades the AI's board for one opponent's
            AssertJUnit.assertNotSame("seat " + seat, AiPlayDecision.WillPlay, decide(ai, "Wrath of God"));
        }
    }

    @Test
    public void testWrathCastAgainstOneOpponentsBigBoard() {
        for (int seat : new int[] {0, 2}) {
            Game game = initAndCreateThreePlayerGame();
            Player ai = setUp(game, "Plains", 4);
            addCards("Serra Angel", 4, game.getPlayers().get(seat));
            AssertJUnit.assertEquals("seat " + seat, AiPlayDecision.WillPlay, decide(ai, "Wrath of God"));
        }
    }

    @Test
    public void testDamageWipeNotCastToTradeWithOneOfSeveralOpponents() {
        for (int seat : new int[] {0, 2}) {
            Game game = initAndCreateThreePlayerGame();
            Player ai = setUp(game, "Mountain", 3);
            addCards("Hill Giant", 2, ai);
            addCards("Hill Giant", 3, game.getPlayers().get(seat));
            AssertJUnit.assertNotSame("seat " + seat, AiPlayDecision.WillPlay, decide(ai, "Anger of the Gods"));
        }
    }

    @Test
    public void testDamageWipeCastAgainstOneOpponentsBigBoard() {
        for (int seat : new int[] {0, 2}) {
            Game game = initAndCreateThreePlayerGame();
            Player ai = setUp(game, "Mountain", 3);
            addCards("Hill Giant", 4, game.getPlayers().get(seat));
            AssertJUnit.assertEquals("seat " + seat, AiPlayDecision.WillPlay, decide(ai, "Anger of the Gods"));
        }
    }
}
