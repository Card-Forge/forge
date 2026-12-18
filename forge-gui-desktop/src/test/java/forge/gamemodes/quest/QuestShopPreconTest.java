package forge.gamemodes.quest;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNull;

import forge.card.CardMockTestCase;
import org.testng.annotations.Test;

public class QuestShopPreconTest extends CardMockTestCase {

    @Test
    public void oldSaveNameFindsCommanderPrecon() {
        // older saves store the name without the " [SET] [YEAR]" suffix
        assertEquals(QuestController.getShopPrecon("Arcane Wizardry").getName(), "Arcane Wizardry [C17] [2017]");
        assertEquals(QuestController.getShopPrecon("Arcane Wizardry [C17] [2017]").getName(),
                "Arcane Wizardry [C17] [2017]");
    }

    @Test
    public void commanderPreconWithoutShopSectionIsNotSold() {
        assertNull(QuestController.getShopPrecon("Abzan Armor [TDC] [2025]"));
        assertNull(QuestController.getShopPrecon("Abzan Armor"));
    }
}
