package forge.ai;

import forge.game.Game;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.zone.ZoneType;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import java.util.List;

public class TapAllAiTest extends AITest {

    @Test
    public void castsCreatureThatTapsOpposingBlockers() {
        Game game = initAndCreateGame();
        Player opponent = game.getPlayers().get(0);
        Player ai = game.getPlayers().get(1);
        addCards("Plains", 6, ai);
        addCard("Hill Giant", ai).setSickness(false);
        addCardToZone("Subjugator Angel", ai, ZoneType.Hand);
        List<Card> blockers = addCards("Hill Giant", 2, opponent);

        playUntilPhase(game, PhaseType.COMBAT_BEGIN);

        AssertJUnit.assertEquals(1, countCardsWithName(game, "Subjugator Angel"));
        AssertJUnit.assertTrue(blockers.stream().allMatch(Card::isTapped));
    }
}
