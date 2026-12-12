package forge.gamemodes.tournament;

import forge.deck.Deck;
import org.testng.annotations.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.GZIPOutputStream;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertTrue;

public class TournamentIOTest {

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
}
