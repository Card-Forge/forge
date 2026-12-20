package forge.web.deck;

import forge.deck.Deck;
import forge.game.GameFormat;
import forge.game.GameType;
import forge.model.FModel;
import forge.util.MyRandom;
import forge.web.WebTestSupport;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

public class DeckCatalogTest {
    @BeforeClass
    public void setUp() {
        WebTestSupport.initModel();
    }

    // Fails if a rebuilt list hands out the deck from before a save, so a reopened deck loses its edits
    @Test
    public void aRebuiltListHoldsTheLatestDeviceDeck() {
        final DeckCatalog catalog = new DeckCatalog();
        final Map<String, DeckCatalog.OnDevice> device = new HashMap<>();
        final Deck before = new Deck("Mine");
        device.put("id", new DeckCatalog.OnDevice(before, GameType.Constructed));
        catalog.refresh(GameType.Constructed, null, true, device, null);
        Assert.assertSame(catalog.deck(DeckCatalog.DEVICE + ":id"), before);

        final Deck saved = new Deck("Mine");
        device.put("id", new DeckCatalog.OnDevice(saved, GameType.Constructed));
        catalog.refresh(GameType.Constructed, null, true, device, null);
        Assert.assertSame(catalog.deck(DeckCatalog.DEVICE + ":id"), saved);
    }

    @Test
    public void aGeneratedDeckMeetsTheChosenFormatsDeckRules() {
        final Random previousRandom = MyRandom.getRandom();
        MyRandom.setRandom(new Random(0));
        try {
            // 100 cards, one copy of each, under a points cap
            final GameFormat format = FModel.getFormats().get("Canadian Highlander");
            final DeckCatalog catalog = new DeckCatalog();
            catalog.refresh(GameType.Constructed, format, true, Map.of(), null);
            Assert.assertNull(format.getDeckConformanceProblem(catalog.deck("gen:color:Blue")));
        } finally {
            MyRandom.setRandom(previousRandom);
        }
    }
}
