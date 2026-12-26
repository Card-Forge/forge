package forge.itemmanager;

import forge.ai.AITest;
import forge.deck.Deck;
import forge.deck.DeckProxy;
import org.testng.annotations.Test;

import java.util.Map;

import static org.testng.Assert.assertEquals;

public class ColumnDefTest extends AITest {

    /** Reading a generated deck builds it, which takes seconds on a phone when a sort does it per comparison. */
    @Test
    public void eventColumnsDoNotBuildGeneratedDecks() {
        final DeckProxy generated = new DeckProxy() {
            @Override
            public Deck getDeck() {
                throw new AssertionError("built a generated deck");
            }

            @Override
            public boolean isGeneratedDeck() {
                return true;
            }
        };

        for (final ColumnDef column : new ColumnDef[] {
                ColumnDef.DECK_EVENT_TYPE, ColumnDef.DECK_EVENT_PRODUCT, ColumnDef.DECK_EVENT_DATE }) {
            assertEquals(column.fnSort.apply(Map.entry(generated, 1)), "", column.name());
        }
    }
}
