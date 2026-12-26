package forge.gamemodes.tournament;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import org.testng.annotations.Test;

import forge.gamemodes.tournament.Tournament.AiMatches;
import forge.gamemodes.tournament.Tournament.BetweenRounds;
import forge.gamemodes.tournament.Tournament.Decided;
import forge.gamemodes.tournament.Tournament.MatchShape;
import forge.gamemodes.tournament.Tournament.Settings;
import forge.gamemodes.tournament.Tournament.Structure;
import forge.gamemodes.tournament.TournamentView.Match;
import forge.gamemodes.tournament.TournamentView.Standing;
import forge.gamemodes.tournament.system.TournamentPairing;
import forge.util.Localizer;
import forge.util.MyRandom;

public class TournamentTest {
    private static Tournament tournament(Structure structure, int entrants) {
        return tournament(structure, entrants, MatchShape.ONE_V_ONE, 1);
    }

    /** A tournament whose seed comes from a seeded random, so its pairings and weighted results are the same every run. */
    private static Tournament tournament(Structure structure, int seats, MatchShape shape, int humans) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < seats; i++) {
            names.add("P" + i);
        }
        Random before = MyRandom.getRandom();
        MyRandom.setRandom(new Random(1));
        try {
            return new Tournament("Test", new Settings(structure, 0, 3, AiMatches.WEIGHTED, BetweenRounds.SIDEBOARD, shape), names, humans);
        } finally {
            MyRandom.setRandom(before);
        }
    }

    /** Plays every match of the current round, the first-listed player winning 2–0, except the given entrant's match, won 2–1. */
    private static void playRound(Tournament t, int closeWinner) {
        for (TournamentPairing p : t.undecided()) {
            t.report(p, 0, Tournament.entrants(p).get(0) == closeWinner ? new int[] {2, 1} : new int[] {2, 0}, Decided.PLAYED);
        }
    }

    @Test
    public void standingsUsePointsThenGameWins() {
        // Both winners are tried, because the draw would put one of them first anyway
        for (int k = 0; k < 2; k++) {
            Tournament t = tournament(Structure.SWISS, 4);
            List<Integer> winners = t.view().schedule().get(0).stream().map(m -> m.players().get(0)).toList();
            playRound(t, winners.get(k));
            List<Standing> standings = t.view().standings();
            assertEquals(standings.get(1).points(), 3);
            assertEquals(standings.get(0).entrant(), (int) winners.get(1 - k), "the 2–0 winner leads on game wins");
            assertEquals(standings.get(0).gw(), 100);
            assertEquals(standings.get(1).gw(), 67);
        }
    }

    @Test
    public void savedTournamentRebuildsTheSamePairings() throws IOException, ClassNotFoundException {
        Tournament t = tournament(Structure.SWISS, 7);
        playRound(t, -1);
        playRound(t, -1);
        // Adventure keeps the saved form in its Java-serialized save
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(t.save());
        }
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            assertEquals(Tournament.fromSaved((Tournament.Saved) in.readObject()).view(), t.view());
        }
    }

    @Test
    public void seatedBracketPairsNeighboursAndKeepsItsSeatingWhenSaved() {
        Tournament.Saved drawn = tournament(Structure.SINGLE_ELIMINATION, 4).save();
        Tournament t = Tournament.fromSaved(new Tournament.Saved(drawn.name(), drawn.settings(), drawn.seed(), drawn.entrants(), 1,
                List.of(2, 0, 3, 1), List.of()));
        assertEquals(t.view().schedule().get(0).stream().map(Match::players).toList(), List.of(List.of(2, 0), List.of(3, 1)));
        playRound(t, -1);
        assertEquals(t.view().schedule().get(1).get(0).players(), List.of(2, 3));
        assertEquals(Tournament.fromSaved(t.save()).view(), t.view());
    }

    @Test
    public void bracketRoundKeepsItsOrderWhileMatchesFinish() {
        Tournament.Saved saved = tournament(Structure.SINGLE_ELIMINATION, 8).save();
        // Seeds give different places for the player's match, which is played last here
        for (long seed = 1; seed <= 8; seed++) {
            Tournament t = Tournament.fromSaved(new Tournament.Saved(saved.name(), saved.settings(), seed, saved.entrants(), 1, null, List.of()));
            List<List<Integer>> before = t.view().schedule().get(0).stream().map(Match::players).toList();
            TournamentPairing mine = t.pairingOf(0);
            t.undecided().stream().filter(p -> p != mine).forEach(p -> t.report(p, 0, new int[] {2, 0}, Decided.PLAYED));
            t.report(mine, 0, new int[] {2, 0}, Decided.PLAYED);
            List<List<Match>> schedule = t.view().schedule();
            assertEquals(schedule.get(0).stream().map(Match::players).toList(), before, "seed " + seed);
            for (int k = 0; k < 2; k++) {
                assertEquals(schedule.get(1).get(k).players(), List.of(before.get(2 * k).get(0), before.get(2 * k + 1).get(0)), "seed " + seed);
            }
        }
    }

    @Test
    public void entrantsLevelOnEveryTiebreakerAreDrawnFor() {
        Tournament.Saved saved = tournament(Structure.ROUND_ROBIN, 3).save();
        Set<Integer> champions = new HashSet<>();
        for (long seed = 1; seed <= 20; seed++) {
            Tournament t = Tournament.fromSaved(new Tournament.Saved(saved.name(), saved.settings(), seed, saved.entrants(), 1, null, List.of()));
            while (!t.isOver()) {
                TournamentPairing p = t.undecided().get(0);
                // 0 beats 1, 1 beats 2 and 2 beats 0, so all three finish level
                int winner = (Tournament.entrants(p).get(0) + 1) % 3 == Tournament.entrants(p).get(1) ? 0 : 1;
                t.report(p, winner, winner == 0 ? new int[] {2, 0} : new int[] {0, 2}, Decided.PLAYED);
            }
            champions.add(t.view().champion());
            assertEquals(Tournament.fromSaved(t.save()).view().champion(), t.view().champion(), "seed " + seed);
        }
        assertEquals(champions, Set.of(0, 1, 2));
    }

    @Test
    public void swissRoundsStopAtARoundRobinsLength() {
        Tournament t = new Tournament("Test", new Settings(Structure.SWISS, 10, 3, AiMatches.WEIGHTED, BetweenRounds.SIDEBOARD, MatchShape.ONE_V_ONE),
                List.of("P0", "P1", "P2"), 1);
        assertEquals(t.settings().rounds(), 3);
        assertEquals(Tournament.roundChoices(Structure.SWISS, 5), List.of(2, 3, 4, 5));
    }

    @Test
    public void fieldsThatCannotPlayAreBlocked() {
        Localizer.getInstance().initialize("en-US", "res/languages/");
        assertNull(Tournament.problem(Structure.SWISS, MatchShape.ONE_V_ONE, List.of(0, 1, 2)));
        assertNotNull(Tournament.problem(Structure.SWISS, MatchShape.ONE_V_ONE, List.of(0, 1)), "Swiss needs three entrants");
        assertNull(Tournament.problem(Structure.SINGLE_ELIMINATION, MatchShape.TWO_V_TWO, List.of(0, 0, 1, 1)));
        assertNotNull(Tournament.problem(Structure.SINGLE_ELIMINATION, MatchShape.TWO_V_TWO, List.of(0, 0, 0, 1)), "a team of three");
        assertNotNull(Tournament.problem(Structure.SINGLE_ELIMINATION, MatchShape.TWO_V_TWO, List.of(0, 0, 1, 1, 2)), "an odd seat");
    }
}
