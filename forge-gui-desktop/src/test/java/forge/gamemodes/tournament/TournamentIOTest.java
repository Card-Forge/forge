package forge.gamemodes.tournament;

import forge.card.CardMockTestCase;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.item.PaperCard;
import forge.model.FModel;
import org.testng.annotations.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.GZIPOutputStream;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertTrue;

public class TournamentIOTest extends CardMockTestCase {

    @Test
    public void tournamentWithUserAndOpponentDecksRoundTrips() throws IOException {
        final TournamentData original = new TournamentData();
        original.setUserDeck(new Deck("Human deck"));
        original.setDecks(Arrays.asList(new Deck("Opponent one"), new Deck("Opponent two")));

        final Path save = Files.createTempFile("tournament-roundtrip-", TournamentIO.SUFFIX_DATA);
        try {
            try (GZIPOutputStream output = new GZIPOutputStream(Files.newOutputStream(save))) {
                TournamentIO.getSerializer().toXml(original, output);
            }

            final TournamentData loaded = TournamentIO.loadTournament(save.toFile());
            assertNotNull(loaded);
            assertTrue(Files.exists(save), "A successfully loaded tournament save must be preserved");
            assertNotNull(loaded.getUserDeck());
            assertEquals(loaded.getUserDeck().getName(), "Human deck");
            assertNotNull(loaded.getDecks());
            assertEquals(loaded.getDecks().size(), 2);
            assertEquals(loaded.getDecks().get(0).getName(), "Opponent one");
            assertEquals(loaded.getDecks().get(1).getName(), "Opponent two");
        } finally {
            Files.deleteIfExists(save);
        }
    }

    /**
     * A fixture using the class names, aliases, EnumMap and CardPool converter layout
     * emitted by the previous XStream-based TournamentIO.
     */
    @Test
    public void readsLegacyXStreamTournamentWithPopulatedDecks() throws IOException {
        final PaperCard solRing = FModel.getMagicDb().getCommonCards().getCard("Sol Ring", "CMM");
        assertNotNull(solRing);

        final String card = "<card c=\"" + solRing.getName() + "\" s=\"" + solRing.getEdition()
                + "\" i=\"" + solRing.getArtIndex() + "\" n=\"1\"/>";
        final String userDeck = "<userDeck>" + legacyDeckFields("Human deck", card) + "</userDeck>";
        final String opponents = "<decks>"
                + "<forge.deck.Deck>" + legacyDeckFields("Opponent one", card) + "</forge.deck.Deck>"
                + "<forge.deck.Deck>" + legacyDeckFields("Opponent two", card) + "</forge.deck.Deck>"
                + "</decks>";
        final String xml = "<forge.tournament.TournamentData>" + userDeck + opponents
                + "</forge.tournament.TournamentData>";

        final Path save = Files.createTempFile("tournament-legacy-", TournamentIO.SUFFIX_DATA);
        try {
            try (GZIPOutputStream output = new GZIPOutputStream(Files.newOutputStream(save))) {
                output.write(xml.getBytes(StandardCharsets.UTF_8));
            }

            final TournamentData loaded = TournamentIO.loadTournament(save.toFile());
            assertNotNull(loaded);
            assertTrue(Files.exists(save), "A successfully loaded legacy tournament must be preserved");
            assertEquals(loaded.getUserDeck().getName(), "Human deck");
            assertEquals(loaded.getUserDeck().get(DeckSection.Main).count(solRing), 1);
            assertEquals(loaded.getDecks().size(), 2);
            assertEquals(loaded.getDecks().get(0).getName(), "Opponent one");
            assertEquals(loaded.getDecks().get(0).get(DeckSection.Main).count(solRing), 1);
            assertEquals(loaded.getDecks().get(1).getName(), "Opponent two");
            assertEquals(loaded.getDecks().get(1).get(DeckSection.Main).count(solRing), 1);
        } finally {
            Files.deleteIfExists(save);
        }
    }

    private static String legacyDeckFields(final String name, final String card) {
        return "<name>" + name + "</name>"
                + "<parts class=\"enum-map\" enum-type=\"forge.deck.DeckSection\">"
                + "<entry><forge.deck.DeckSection>Main</forge.deck.DeckSection>"
                + "<forge.deck.CardPool>" + card + "</forge.deck.CardPool></entry>"
                + "</parts>";
    }
}
