package forge.ai;

import forge.ai.ability.DamageDealAi;
import forge.game.Game;
import forge.game.player.Player;
import forge.game.player.PlayerCollection;
import forge.game.player.PlayerPredicates;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

public class DamageFaceTargetTest extends AITest {

    @Test
    public void testFaceBurnGoesToBiggestThreatNotLowestLife() {
        Game game = initAndCreateThreePlayerGame();
        Player threat = game.getPlayers().get(0);
        Player ai = game.getPlayers().get(1);
        Player behind = game.getPlayers().get(2);
        threat.setLife(20, null);
        addCards("Serra Angel", 3, threat);
        behind.setLife(17, null);

        PlayerCollection opps = ai.getOpponents();
        Player weakest = opps.min(PlayerPredicates.compareByLife());
        AssertJUnit.assertEquals(behind, weakest);
        AssertJUnit.assertEquals("3 damage should go to the opponent with the big board, not just the lowest life total",
                threat, DamageDealAi.chooseFaceTarget(ai, opps, weakest, 3));
    }

    @Test
    public void testFaceBurnStillFinishesLowOpponent() {
        Game game = initAndCreateThreePlayerGame();
        Player threat = game.getPlayers().get(0);
        Player ai = game.getPlayers().get(1);
        Player behind = game.getPlayers().get(2);
        threat.setLife(20, null);
        addCards("Serra Angel", 3, threat);
        behind.setLife(7, null);

        PlayerCollection opps = ai.getOpponents();
        Player weakest = opps.min(PlayerPredicates.compareByLife());
        AssertJUnit.assertEquals("damage that brings an opponent below 5 life still goes to that opponent",
                behind, DamageDealAi.chooseFaceTarget(ai, opps, weakest, 3));
    }

    @Test
    public void testFaceBurnWithOneOpponentUnchanged() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Player opponent = game.getPlayers().get(0);
        addCards("Serra Angel", 2, opponent);

        PlayerCollection opps = ai.getOpponents();
        AssertJUnit.assertEquals(opponent, DamageDealAi.chooseFaceTarget(ai, opps, opponent, 3));
    }
}
