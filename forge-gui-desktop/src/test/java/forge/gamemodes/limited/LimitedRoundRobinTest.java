package forge.gamemodes.limited;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import forge.deck.Deck;
import forge.deck.DeckGroup;
import forge.game.GameType;
import forge.localinstance.properties.ForgeConstants;
import forge.model.FModel;
import forge.net.TestUtils;
import forge.util.storage.IStorage;

public class LimitedRoundRobinTest {
    private static final String DECK = "RoundRobinTestDeck";

    @BeforeClass
    public void init() {
        TestUtils.ensureFModelInitialized();
    }

    @AfterMethod(alwaysRun = true)
    public void cleanup() {
        for (final String name : new String[] {DECK, "Пул", "Deck"}) {
            LimitedRoundRobin.delete(GameType.Sealed, name);
        }
    }

    private static File saveOf(final String deckName) {
        final File[] files = new File(ForgeConstants.USER_DIR, "roundrobin").listFiles();
        for (final File f : files == null ? new File[0] : files) {
            if (f.getName().startsWith("Sealed_" + deckName + "_")) {
                return f;
            }
        }
        return null;
    }

    /** Sets the result of the match between {@code a} and {@code b}: 1 when {@code a} won it, 0 when {@code b} did. */
    private static void result(final LimitedRoundRobin rr, final int a, final int b, final int aWon) {
        for (final LimitedRoundRobin.Pairing p : rr.getPairings()) {
            if (!p.isBye() && ((p.a == a && p.b == b) || (p.a == b && p.b == a))) {
                p.winsA = p.a == a ? aWon : 1 - aWon;
                p.winsB = p.a == a ? 1 - aWon : aWon;
                p.done = true;
                return;
            }
        }
        throw new AssertionError("no match between " + a + " and " + b);
    }

    private static int rankOf(final LimitedRoundRobin rr, final int participant) {
        for (final LimitedRoundRobin.Standing s : rr.getStandings()) {
            if (s.participant == participant) {
                return s.rank;
            }
        }
        throw new AssertionError("no participant " + participant);
    }

    @Test
    public void scheduleMeetsEveryoneOnce() {
        for (int ai = 1; ai <= 7; ai++) {
            final LimitedRoundRobin rr = LimitedRoundRobin.create(GameType.Sealed, DECK, "Human", ai);
            final int n = ai + 1;
            assertEquals(rr.getRounds(), n % 2 == 0 ? n - 1 : n);
            final Set<String> met = new HashSet<>();
            for (final LimitedRoundRobin.Pairing p : rr.getPairings()) {
                if (!p.isBye()) {
                    assertTrue(met.add(Math.min(p.a, p.b) + "-" + Math.max(p.a, p.b)), "pairing played twice");
                }
            }
            assertEquals(met.size(), n * (n - 1) / 2);
            // the round the human sits out (odd pods) comes first, so its last round has a match for it
            final int lastRound = rr.getRounds();
            boolean humanInLastRound = false;
            for (final LimitedRoundRobin.Pairing p : rr.getPairings()) {
                humanInLastRound |= p.round == lastRound && p.hasHuman() && !p.isBye();
            }
            assertTrue(humanInLastRound);
        }
    }

    @Test
    public void standingsBreakTiesByHeadToHead() {
        // 8 players, best of 1: {a, b, 1} when a beat b
        final int[][] results = {
            {0, 7, 1}, {1, 6, 0}, {2, 5, 1}, {3, 4, 0},
            {0, 6, 1}, {7, 5, 1}, {1, 4, 1}, {2, 3, 0},
            {0, 5, 0}, {6, 4, 1}, {7, 3, 1}, {1, 2, 0},
            {0, 4, 1}, {5, 3, 1}, {6, 2, 1}, {7, 1, 0},
            {0, 3, 1}, {4, 2, 0}, {5, 1, 1}, {6, 7, 0},
            {0, 2, 0}, {3, 1, 0}, {4, 7, 1}, {5, 6, 1},
            {0, 1, 1}, {2, 7, 1}, {3, 6, 1}, {4, 5, 1},
        };
        final LimitedRoundRobin rr = LimitedRoundRobin.create(GameType.Sealed, DECK, "Human", 7);
        for (final int[] r : results) {
            result(rr, r[0], r[1], r[2]);
        }
        assertTrue(rr.isOver());
        // 0 and 2 both went 5-2 with the same games, and 2 beat 0
        assertEquals(rankOf(rr, 2), 1);
        assertEquals(rr.getHumanRank(), 2);
        assertEquals(rankOf(rr, 5), 3);
        // 1, 4, 6 and 7 went 3-4: in the matches between them 1 and 6 scored 6 points, 4 and 7 scored 3
        assertEquals(rankOf(rr, 1), 4);
        assertEquals(rankOf(rr, 6), 4);
        assertEquals(rankOf(rr, 4), 6);
        assertEquals(rankOf(rr, 7), 6);
        assertEquals(rankOf(rr, 3), 8);
    }

    @Test
    public void saveIsKeptPerDeckAndReplacedByANewEvent() {
        final LimitedRoundRobin first = LimitedRoundRobin.create(GameType.Sealed, DECK, "Human", 3);
        result(first, 0, 1, 1);
        first.save();
        final LimitedRoundRobin loaded = LimitedRoundRobin.load(GameType.Sealed, DECK);
        assertNotNull(loaded);
        assertEquals(loaded.getStandingsText(), first.getStandingsText());

        LimitedRoundRobin.create(GameType.Sealed, DECK, "Human", 3);
        for (final LimitedRoundRobin.Pairing p : LimitedRoundRobin.load(GameType.Sealed, DECK).getPairings()) {
            assertFalse(p.isDone() && !p.isBye(), "a new event starts over");
        }

        // names that give the same file name characters still get their own save
        LimitedRoundRobin.create(GameType.Sealed, "Пул", "Human", 3);
        assertNull(LimitedRoundRobin.load(GameType.Sealed, "Дек"));
        LimitedRoundRobin.create(GameType.Sealed, "Deck", "Human", 3);
        assertNull(LimitedRoundRobin.load(GameType.Sealed, "deck"));
    }

    @Test
    public void damagedSaveIsIgnored() throws Exception {
        LimitedRoundRobin.create(GameType.Sealed, DECK, "Human", 3);
        final File save = saveOf(DECK);
        assertNotNull(save);
        final List<String> lines = Files.readAllLines(save.toPath());
        Files.write(save.toPath(), lines.subList(0, lines.size() - 1));
        assertNull(LimitedRoundRobin.load(GameType.Sealed, DECK), "a match is missing");
        final List<String> bad = new ArrayList<>(lines);
        bad.set(bad.size() - 1, "match=3,0,9,0,0,0,0");
        Files.write(save.toPath(), bad);
        assertNull(LimitedRoundRobin.load(GameType.Sealed, DECK), "a player that does not exist");
    }

    @Test
    public void savesOfDeletedDecksAreDeleted() {
        final IStorage<DeckGroup> drafts = FModel.getDecks().getDraft();
        final DeckGroup kept = new DeckGroup("RoundRobinKeptDeck");
        final Deck human = new Deck("RoundRobinKeptDeck");
        human.getMain().add("Forest", 40);
        kept.setHumanDeck(human);
        drafts.add(kept);
        try {
            LimitedRoundRobin.create(GameType.Draft, "RoundRobinKeptDeck", "Human", 3);
            LimitedRoundRobin.create(GameType.CommanderDraft, "RoundRobinGoneDeck", "Human", 3);
            LimitedRoundRobin.deleteOrphans();
            assertTrue(LimitedRoundRobin.exists(GameType.Draft, "RoundRobinKeptDeck"));
            assertFalse(LimitedRoundRobin.exists(GameType.CommanderDraft, "RoundRobinGoneDeck"));

            LimitedRoundRobin.create(GameType.CommanderDraft, "RoundRobinKeptDeck", "Human", 3);
            LimitedRoundRobin.deleteForDeck(GameType.Draft, "RoundRobinKeptDeck");
            assertFalse(LimitedRoundRobin.exists(GameType.Draft, "RoundRobinKeptDeck"));
            assertFalse(LimitedRoundRobin.exists(GameType.CommanderDraft, "RoundRobinKeptDeck"));
        } finally {
            drafts.delete("RoundRobinKeptDeck");
            LimitedRoundRobin.deleteForDeck(GameType.Draft, "RoundRobinKeptDeck");
        }
    }
}
