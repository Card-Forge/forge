package forge.gamemodes.quest;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNull;

import java.util.HashMap;

import forge.card.CardMockTestCase;
import forge.gamemodes.quest.data.QuestAssets;
import forge.item.PreconDeck;
import forge.model.CardCollections;
import org.mockito.Mockito;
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

    @Test
    public void editingABoughtPreconLeavesTheShopDeckAlone() {
        final QuestController quest = Mockito.mock(QuestController.class);
        Mockito.when(quest.getAssets()).thenReturn(new QuestAssets());
        Mockito.when(quest.getMyDecks()).thenReturn(new QuestDeckMap(new HashMap<>()));
        final PreconDeck precon = QuestController.getShopPrecon("Arcane Wizardry [C17] [2017]");
        final int shopCards = precon.getDeck().getMain().countAll();

        new QuestUtilCards(quest).buyPreconDeck(precon, 0).getMain().clear();

        assertEquals(precon.getDeck().getMain().countAll(), shopCards);
    }

    @Test
    public void deckSelectorsKeepThePreconRelease() {
        // the date column and Adventure's edition groups read it
        assertEquals(new CardCollections().getCommanderPrecons().get("Arcane Wizardry [C17] [2017]").getReleaseSet(), "C17");
    }
}
