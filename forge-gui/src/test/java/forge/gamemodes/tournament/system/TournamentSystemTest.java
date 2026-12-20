package forge.gamemodes.tournament.system;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import org.testng.annotations.Test;

import forge.ai.LobbyPlayerAi;

public class TournamentSystemTest {
    private static List<TournamentPlayer> players(int count) {
        List<TournamentPlayer> players = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            players.add(new TournamentPlayer(new LobbyPlayerAi("P" + i, null), i));
        }
        return players;
    }

    /** The engine with a fixed seed, so its pairings are the same every run. */
    private static <T extends AbstractTournament> T seeded(T t, long seed) {
        t.setRandom(new Random(seed));
        return t;
    }

    /** Reports every active pairing, the player listed first winning 2–1. A bye is reported as won by its player. */
    private static void playRound(AbstractTournament t) {
        for (TournamentPairing p : new ArrayList<>(t.getActivePairings())) {
            TournamentPlayer first = p.getPairedPlayers().get(0);
            p.setResult(first, p.isBye() ? new int[] {0} : new int[] {2, 1});
            t.reportMatchCompletion(p);
        }
    }

    @Test
    public void swissPairsWithinScoreGroups() {
        TournamentSwiss swiss = seeded(new TournamentSwiss(players(8), 2), 1);
        swiss.initializeTournament();
        playRound(swiss);
        assertEquals(swiss.getActiveRound(), 2);
        for (TournamentPairing p : swiss.getActivePairings()) {
            assertEquals(p.getPairedPlayers().get(0).getWins(), p.getPairedPlayers().get(1).getWins());
        }
    }

    @Test
    public void swissAvoidsRematchesWhenItCan() {
        // Six players can always be paired afresh for three rounds, but sometimes only by undoing a pair of higher scores
        for (long seed = 1; seed <= 50; seed++) {
            TournamentSwiss swiss = seeded(new TournamentSwiss(players(6), 2), seed);
            swiss.initializeTournament();
            for (int round = 1; round <= 3; round++) {
                for (TournamentPairing p : swiss.getActivePairings()) {
                    TournamentPlayer a = p.getPairedPlayers().get(0);
                    TournamentPlayer b = p.getPairedPlayers().get(1);
                    assertFalse(a.getPreviousOpponents().contains(b.getIndex()), "seed " + seed + ", round " + round);
                }
                playRound(swiss);
            }
        }
    }

    @Test
    public void swissOddFieldGivesOneByePerRound() {
        TournamentSwiss swiss = seeded(new TournamentSwiss(players(5), 2), 1);
        swiss.setTotalRounds(3);
        swiss.initializeTournament();
        Set<TournamentPlayer> byes = new HashSet<>();
        for (int round = 1; round <= 3; round++) {
            List<TournamentPairing> bye = swiss.getActivePairings().stream().filter(TournamentPairing::isBye).toList();
            assertEquals(bye.size(), 1);
            assertTrue(byes.add(bye.get(0).getPairedPlayers().get(0)), "a player had a second bye");
            playRound(swiss);
        }
        assertTrue(swiss.isTournamentOver());
    }

    @Test
    public void roundRobinScheduleCoversEveryPairOnce() {
        TournamentRoundRobin rr = seeded(new TournamentRoundRobin(players(6), 2), 1);
        rr.initializeTournament();
        assertEquals(rr.getTotalRounds(), 5);
        Set<String> pairs = new HashSet<>();
        for (int round = 1; round <= 5; round++) {
            Set<TournamentPlayer> seen = new HashSet<>();
            for (TournamentPairing p : rr.pairingsForRound(round)) {
                assertFalse(p.isBye());
                for (TournamentPlayer tp : p.getPairedPlayers()) {
                    assertTrue(seen.add(tp), "a player twice in round " + round);
                }
                int a = p.getPairedPlayers().get(0).getIndex();
                int b = p.getPairedPlayers().get(1).getIndex();
                assertTrue(pairs.add(Math.min(a, b) + "-" + Math.max(a, b)), "a pair met twice");
            }
        }
        assertEquals(pairs.size(), 15);
    }

    @Test
    public void roundRobinOddFieldByeCountsAsBye() {
        TournamentRoundRobin rr = seeded(new TournamentRoundRobin(players(5), 2), 1);
        rr.initializeTournament();
        for (int round = 1; round <= rr.getTotalRounds(); round++) {
            playRound(rr);
        }
        assertTrue(rr.isTournamentOver());
        for (TournamentPlayer tp : rr.getAllPlayers()) {
            assertEquals(tp.getByes(), 1);
            assertEquals(tp.getWins() + tp.getLosses(), 4);
        }
    }

    @Test
    public void bracketByesAdvance() {
        TournamentBracket bracket = seeded(new TournamentBracket(players(6), 2), 1);
        bracket.initializeTournament();
        List<TournamentPlayer> byePlayers = bracket.getActivePairings().stream().filter(TournamentPairing::isBye)
                .map(p -> p.getPairedPlayers().get(0)).toList();
        assertEquals(byePlayers.size(), 2);
        playRound(bracket);
        assertEquals(bracket.getActiveRound(), 2);
        List<TournamentPlayer> round2 = bracket.getActivePairings().stream().flatMap(p -> p.getPairedPlayers().stream()).toList();
        assertEquals(round2.size(), 4);
        assertTrue(round2.containsAll(byePlayers));
    }

    @Test
    public void gauntletEndsOnFirstLoss() {
        List<TournamentPlayer> field = players(4);
        TournamentGauntlet gauntlet = new TournamentGauntlet(field);
        gauntlet.initializeTournament();
        TournamentPairing first = gauntlet.getActivePairings().get(0);
        assertEquals(first.getPairedPlayers(), List.of(field.get(0), field.get(1)));
        first.setResult(field.get(0), new int[] {2, 0});
        gauntlet.reportMatchCompletion(first);
        TournamentPairing second = gauntlet.getActivePairings().get(0);
        assertEquals(second.getPairedPlayers().get(1), field.get(2));
        second.setResult(field.get(2), new int[] {1, 2});
        gauntlet.reportMatchCompletion(second);
        assertTrue(gauntlet.isTournamentOver());
        assertEquals(gauntlet.getActiveRound(), 2);
    }
}
