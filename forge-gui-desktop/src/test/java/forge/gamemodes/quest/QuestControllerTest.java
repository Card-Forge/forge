package forge.gamemodes.quest;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import forge.StaticData;
import forge.ai.AITest;
import forge.deck.Deck;
import forge.gamemodes.quest.data.DeckConstructionRules;
import forge.gamemodes.quest.data.QuestPreferences.QPref;
import forge.gamemodes.quest.io.QuestDataIO;
import forge.item.InventoryItem;
import forge.item.PaperCard;
import forge.localinstance.properties.ForgeConstants;
import forge.model.FModel;
import forge.util.ItemPool;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

public class QuestControllerTest extends AITest {
    private static final List<String> NAMES = List.of("Test quest", "Test quest renamed");

    @BeforeMethod
    @AfterMethod(alwaysRun = true)
    public void deleteQuests() {
        initializeModel();
        assertTrue(ForgeConstants.QUEST_SAVE_DIR.replace(File.separatorChar, '/').contains("/target/test-home/"), ForgeConstants.QUEST_SAVE_DIR);
        for (final String name : NAMES) {
            new File(ForgeConstants.QUEST_SAVE_DIR, name + ".dat").delete();
        }
    }

    private static QuestController start(final Deck deck, final String world) {
        final QuestController quest = FModel.getQuest();
        quest.newGame(NAMES.get(0), 0, QuestMode.Fantasy, true, null, true, deck, null, world,
                new StartingPoolPreferences(StartingPoolPreferences.PoolType.BALANCED, new ArrayList<>(), true, false, false, 0), DeckConstructionRules.Default);
        return quest;
    }

    private static Deck startingDeck() {
        final Deck deck = new Deck("Start");
        deck.getMain().add("Shock", "M19", 4);
        deck.getMain().add("Forest", "M10", 20);
        return deck;
    }

    @Test
    public void newQuestIsSavedWithPrizesFromItsStartingDeck() throws IOException {
        final QuestController quest = start(startingDeck(), "Main world");
        assertEquals(new HashSet<>(quest.getFormat().getAllowedSetCodes()), Set.of("M19", "M10"));
        assertNotNull(QuestUtil.getNameProblem(NAMES.get(0)));
        assertNull(QuestUtil.getNameProblem(NAMES.get(1)));

        QuestDataIO.loadData(new File(ForgeConstants.QUEST_SAVE_DIR, NAMES.get(0) + ".dat")).rename(NAMES.get(1));
        assertEquals(FModel.getQuestPreferences().getPref(QPref.CURRENT_QUEST), NAMES.get(1) + ".dat");
    }

    @Test
    public void unreadableSaveDoesNotHideTheOthers() throws IOException {
        final QuestController quest = start(startingDeck(), "Main world");
        Files.writeString(Path.of(ForgeConstants.QUEST_SAVE_DIR, NAMES.get(1) + ".dat"), "not a save");
        final Set<String> saves = quest.readSaves().keySet();
        assertTrue(saves.contains(NAMES.get(0) + ".dat"));
        assertFalse(saves.contains(NAMES.get(1) + ".dat"));
    }

    @Test
    public void worldWithAFormatReplacesTheStartingDeck() {
        QuestWorld world = null;
        for (final QuestWorld w : FModel.getWorlds()) {
            if (w.getFormat() != null) {
                world = w;
                break;
            }
        }
        final QuestController quest = start(startingDeck(), world.getName());
        assertEquals(quest.getMyDecks().size(), 0);
        assertEquals(new HashSet<>(quest.getFormat().getAllowedSetCodes()), new HashSet<>(world.getFormat().getAllowedSetCodes()));
    }

    @Test
    public void shopMovesCardsAndCreditsOnce() {
        final QuestController quest = start(startingDeck(), "Main world");
        final PaperCard shock = StaticData.instance().getCommonCards().getCard("Shock", "M19");
        final ItemPool<InventoryItem> bought = new ItemPool<>(InventoryItem.class);
        bought.add(shock, 3);
        final ItemPool<InventoryItem> delivery = new ItemPool<>(InventoryItem.class);
        delivery.addAll(bought);
        // An empty shop would restock itself at random
        delivery.add(StaticData.instance().getCommonCards().getCard("Forest", "M10"), 1);
        quest.getCards().addToShop(delivery);
        final int stock = quest.getCards().getShopList().count(shock);
        QuestSpellShop.updateMultiplier();
        final long credits = quest.getAssets().getCredits();

        QuestSpellShop.buyItems(bought);
        assertEquals(quest.getCards().getCardpool().count(shock), 7);
        assertEquals(quest.getCards().getShopList().count(shock), stock - 3);
        final long afterBuying = credits - 3L * QuestSpellShop.getCardValue(shock);
        assertEquals(quest.getAssets().getCredits(), afterBuying);

        final ItemPool<InventoryItem> extras = QuestSpellShop.getExtras(quest.getCards().getCardpool());
        assertEquals(extras.count(shock), 3);
        final long worth = QuestSpellShop.getTotalSellValue(extras);
        QuestSpellShop.sellItems(extras);
        assertEquals(quest.getCards().getCardpool().count(shock), 4);
        assertEquals(quest.getCards().getShopList().count(shock), stock);
        assertEquals(quest.getAssets().getCredits(), afterBuying + worth);
    }
}
