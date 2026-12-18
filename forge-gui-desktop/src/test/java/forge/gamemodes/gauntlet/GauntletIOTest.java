package forge.gamemodes.gauntlet;

import forge.card.CardMockTestCase;
import forge.deck.DeckSection;
import forge.item.PaperCard;
import forge.model.FModel;
import org.testng.annotations.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPOutputStream;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertTrue;

public class GauntletIOTest extends CardMockTestCase {

    /**
     * Reads a compressed pre-migration XStream Gauntlet save through loadGauntlet().
     * This covers the old forge.gauntlet package alias, legacy Deck/EnumMap and sorted-set
     * structure, and the CardPool converter against populated main and sideboard sections.
     */
    @Test
    public void readsLegacyXStreamGauntletWithPlayerAndOpponentDecks() throws IOException {
        final PaperCard solRing = FModel.getMagicDb().getCommonCards().getCard("Sol Ring", "CMM");
        assertNotNull(solRing);

        final Path save = gzipFixture("legacy-gauntlet.xml", solRing);
        try {
            final GauntletData loaded = GauntletIO.loadGauntlet(save.toFile());

            assertNotNull(loaded);
            assertEquals(loaded.getName(), save.getFileName().toString().replace(GauntletIO.SUFFIX_DATA, ""));
            assertEquals(loaded.getCompleted(), 1);
            assertEquals(loaded.getEventRecords().size(), 2);
            assertEquals(loaded.getEventRecords().get(0), "Won round one");

            assertNotNull(loaded.getUserDeck());
            assertEquals(loaded.getUserDeck().getName(), "Legacy player deck");
            assertEquals(loaded.getUserDeck().get(DeckSection.Main).count(solRing), 2);
            assertEquals(loaded.getUserDeck().get(DeckSection.Sideboard).count(solRing), 1);

            assertEquals(loaded.getDecks().size(), 2);
            assertEquals(loaded.getDecks().get(0).getName(), "Legacy opponent one");
            assertEquals(loaded.getDecks().get(0).getComment(), "Legacy deck comment");
            assertEquals(loaded.getDecks().get(0).get(DeckSection.Main).count(solRing), 1);
            assertEquals(loaded.getDecks().get(0).get(DeckSection.Sideboard).count(solRing), 2);
            assertEquals(loaded.getDecks().get(1).getName(), "Legacy opponent two");
            assertEquals(loaded.getDecks().get(1).get(DeckSection.Main).count(solRing), 3);
            assertTrue(Files.exists(save), "Loading a valid legacy gauntlet save must preserve the file");
        } finally {
            Files.deleteIfExists(save);
        }
    }

    private Path gzipFixture(final String resourceName, final PaperCard solRing) throws IOException {
        final Path save = Files.createTempFile("gauntlet-legacy-", GauntletIO.SUFFIX_DATA);
        try (InputStream fixture = getClass().getResourceAsStream(resourceName)) {
            assertNotNull(fixture, "Missing test fixture: " + resourceName);
            String xml = new String(fixture.readAllBytes(), StandardCharsets.UTF_8);
            xml = xml.replace("${SOL_RING_EDITION}", solRing.getEdition())
                    .replace("${SOL_RING_ART_INDEX}", Integer.toString(solRing.getArtIndex()));
            try (GZIPOutputStream output = new GZIPOutputStream(Files.newOutputStream(save))) {
                output.write(xml.getBytes(StandardCharsets.UTF_8));
            }
        } catch (final IOException | RuntimeException e) {
            Files.deleteIfExists(save);
            throw e;
        }
        return save;
    }
}
