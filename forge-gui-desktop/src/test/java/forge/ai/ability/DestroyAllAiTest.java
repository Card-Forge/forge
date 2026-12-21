package forge.ai.ability;

import forge.ai.AITest;
import forge.ai.AiPlayDecision;
import forge.ai.PlayerControllerAi;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

/** Destroy wipes with several opponents: the AI compares its losses with every opponent's, not just one. */
public class DestroyAllAiTest extends AITest {

    private Player setUp(Game game, String land, int lands) {
        Player ai = game.getPlayers().get(1);
        addCards(land, lands, ai);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
        return ai;
    }

    private AiPlayDecision decide(Player ai, String spell) {
        ai.getGame().getAction().checkStateEffects(true);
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
    public void testWrathCastToStopLethalAttack() {
        for (int seat : new int[] {0, 2}) {
            Game game = initAndCreateThreePlayerGame();
            Player ai = setUp(game, "Plains", 4);
            ai.setLife(5, null);
            addCard("Grizzly Bears", ai);
            // not worth a card by value, but one blocker can't stop three attackers
            addCards("Hill Giant", 3, game.getPlayers().get(seat));
            AssertJUnit.assertEquals("seat " + seat, AiPlayDecision.WillPlay, decide(ai, "Wrath of God"));
        }
    }

    @Test
    public void testWrathCastToStopLethalFlyersFromSmallerAttack() {
        for (int seat : new int[] {0, 2}) {
            Game game = initAndCreateThreePlayerGame();
            Player ai = setUp(game, "Plains", 4);
            ai.setLife(6, null);
            addCards("Grizzly Bears", 4, ai);
            // the bears block every giant, the biggest attack, but nothing blocks the drakes
            addCards("Hill Giant", 4, game.getPlayers().get(seat));
            addCards("Wind Drake", 3, game.getPlayers().get(2 - seat));
            AssertJUnit.assertEquals("seat " + seat, AiPlayDecision.WillPlay, decide(ai, "Wrath of God"));
        }
    }

    @Test
    public void testTargetedWipeNotCastOnHarmlessCreatures() {
        for (int seat : new int[] {0, 2}) {
            Game game = initAndCreateThreePlayerGame();
            Player ai = setUp(game, "Mountain", 5);
            addCards("Spellskite", 2, game.getPlayers().get(seat));
            AssertJUnit.assertNotSame("seat " + seat, AiPlayDecision.WillPlay, decide(ai, "Mogg Infestation"));
        }
    }

    @Test
    public void testTargetedWipeCastOnOpponentWithThreats() {
        for (int seat : new int[] {0, 2}) {
            Game game = initAndCreateThreePlayerGame();
            Player ai = setUp(game, "Mountain", 5);
            Player opp = game.getPlayers().get(seat);
            addCards("Serra Angel", 3, opp);
            addCards("Spellskite", 2, game.getPlayers().get(2 - seat));
            ai.getGame().getAction().checkStateEffects(true);
            Card c = addCardToZone("Mogg Infestation", ai, ZoneType.Hand);
            SpellAbility sa = c.getFirstSpellAbility();
            sa.setActivatingPlayer(ai);
            AssertJUnit.assertEquals("seat " + seat, AiPlayDecision.WillPlay,
                    ((PlayerControllerAi) ai.getController()).getAi().canPlaySa(sa));
            AssertJUnit.assertTrue("seat " + seat, sa.getTargets().contains(opp));
        }
    }
}
