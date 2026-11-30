package forge.ai;

import forge.game.Game;
import forge.game.card.Card;
import forge.game.cost.Cost;
import forge.game.keyword.Keyword;
import forge.game.keyword.KeywordInterface;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

public class AiKeywordCostCountTest extends AITest {

    @Test(timeOut = 60000)
    public void squadCountStaysBoundedWithManaMultipliers() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        addCards("Island", 7, ai);
        addCards("Nyxbloom Ancient", 10, ai);
        Card infiltrator = addCardToZone("Sicarian Infiltrator", ai, ZoneType.Hand);
        SpellAbility sa = infiltrator.getFirstSpellAbility();
        sa.setActivatingPlayer(ai);
        KeywordInterface squad = infiltrator.getKeywords().stream()
                .filter(k -> k.getKeyword() == Keyword.SQUAD).findFirst().orElseThrow();

        int n = ((PlayerControllerAi) ai.getController()).chooseNumberForKeywordCost(
                sa, new Cost("2", false), squad, "", Integer.MAX_VALUE);

        AssertJUnit.assertTrue(n > 0);
        AssertJUnit.assertTrue(n < 100);
    }
}
