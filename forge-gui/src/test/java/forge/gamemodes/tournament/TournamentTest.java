package forge.gamemodes.tournament;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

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
import java.util.concurrent.ThreadFactory;

import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import forge.card.CardRarity;
import forge.card.CardRules;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.GameType;
import forge.gamemodes.tournament.Tournament.AiMatches;
import forge.gamemodes.tournament.Tournament.BetweenRounds;
import forge.gamemodes.tournament.Tournament.GauntletLoss;
import forge.gamemodes.tournament.Tournament.Decided;
import forge.gamemodes.tournament.Tournament.MatchShape;
import forge.gamemodes.tournament.Tournament.Settings;
import forge.gamemodes.tournament.Tournament.Structure;
import forge.gamemodes.tournament.TournamentView.Match;
import forge.gamemodes.tournament.TournamentView.MatchState;
import forge.gamemodes.tournament.TournamentView.Standing;
import forge.gamemodes.tournament.system.TournamentPairing;
import forge.item.PaperCard;
import forge.player.PlayerIdentity;
import forge.util.Localizer;
import forge.util.MyRandom;

public class TournamentTest {
    @BeforeClass
    public void loadLanguage() {
        Localizer.getInstance().initialize("en-US", "res/languages/");
    }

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
            return new Tournament("Test", new Settings(structure, 0, 3, AiMatches.WEIGHTED, BetweenRounds.SIDEBOARD, shape, GauntletLoss.REPLAYS), names, humans);
        } finally {
            MyRandom.setRandom(before);
        }
    }

    private static PaperCard card(String name, String types) {
        return new PaperCard(CardRules.fromScript(List.of("Name:" + name, "ManaCost:1", "Types:" + types)), "TST", CardRarity.Common);
    }

    /** Plays every match of the current round, the first-listed player winning 2–0, except the given entrant's match, won 2–1. */
    private static void playRound(Tournament t, int closeWinner) {
        for (TournamentPairing p : t.undecided()) {
            t.report(p, 0, Tournament.entrants(p).get(0) == closeWinner ? List.of(2, 1) : List.of(2, 0), Decided.PLAYED);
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
            t.undecided().stream().filter(p -> p != mine).forEach(p -> t.report(p, 0, List.of(2, 0), Decided.PLAYED));
            t.report(mine, 0, List.of(2, 0), Decided.PLAYED);
            List<List<Match>> schedule = t.view().schedule();
            assertEquals(schedule.get(0).stream().map(Match::players).toList(), before, "seed " + seed);
            for (int k = 0; k < 2; k++) {
                assertEquals(schedule.get(1).get(k).players(), List.of(before.get(2 * k).get(0), before.get(2 * k + 1).get(0)), "seed " + seed);
            }
        }
    }

    @Test
    public void sideboardOnlyMovesCardsAndIgnoresBasics() {
        PaperCard bear = card("Bear", "Creature Bear");
        PaperCard elf = card("Elf", "Creature Elf");
        Deck entered = new Deck("Mine");
        entered.getMain().add(bear);
        entered.getOrCreate(DeckSection.Sideboard).add(elf);
        // The test tournament's setting between rounds is Sideboard only
        Tournament t = tournament(Structure.SINGLE_ELIMINATION, 2);
        TournamentField field = new TournamentField(t, players(t), GameType.Draft, Set.of(), List.of(entered, new Deck()));

        Deck swapped = new Deck("Mine");
        swapped.getMain().add(elf);
        swapped.getMain().add(card("Forest", "Basic Land Forest"), 3);
        swapped.getOrCreate(DeckSection.Sideboard).add(bear);
        assertTrue(field.change(0, swapped));

        Deck added = new Deck("Mine");
        added.getMain().add(bear);
        added.getMain().add(card("Giant", "Creature Giant"));
        added.getOrCreate(DeckSection.Sideboard).add(elf);
        assertFalse(field.change(0, added), "a card from outside the pool is refused");
        added.getMain().remove(card("Giant", "Creature Giant"));
        added.getOrCreate(DeckSection.Conspiracy).add(card("Plot", "Conspiracy"));
        assertFalse(field.change(0, added), "so is a conspiracy");
    }

    private static List<PlayerIdentity> players(Tournament t) {
        return t.save().entrants().stream().map(name -> new PlayerIdentity(name, 0, 0, "")).toList();
    }

    /** A runner whose simulations never play, so a test ends each with endMatch. */
    private static TournamentRunner runner(Tournament t) {
        return runner(t, task -> new Thread());
    }

    private static TournamentRunner runner(Tournament t, ThreadFactory simulations) {
        List<Deck> decks = t.save().entrants().stream().map(Deck::new).toList();
        return new TournamentRunner(new TournamentField(t, players(t), GameType.Draft, Set.of(), decks), new TournamentRunner.Host() {
            @Override
            public void open(TournamentPairing pairing) { }
            @Override
            public void save() { }
            @Override
            public void changed() { }
        }, simulations);
    }

    /** Ends the running match without a result, as a stopped simulation does. */
    private static void endMatch(TournamentRunner r) {
        r.release();
        r.advance();
    }

    private static List<Match> inState(TournamentRunner r, MatchState state) {
        return r.view().schedule().stream().flatMap(List::stream).filter(m -> m.state() == state).toList();
    }

    @Test
    public void aiMatchesRunOnlyOnceAskedForAndOneAtATime() {
        TournamentRunner r = runner(tournament(Structure.SWISS, 6));
        r.advance();
        assertEquals(inState(r, MatchState.SIMULATING).size(), 0, "nothing runs until the player asks");
        r.queueRound(false);
        assertEquals(inState(r, MatchState.SIMULATING).size(), 1);
        assertEquals(inState(r, MatchState.QUEUED).size(), 1);
    }

    @Test
    public void matchBetweenHumansWaitsForBoth() {
        TournamentRunner r = runner(tournament(Structure.SINGLE_ELIMINATION, 2, MatchShape.ONE_V_ONE, 2));
        r.ready(0);
        assertNull(r.onScreen());
        r.ready(1);
        assertNotNull(r.onScreen());
    }

    @Test
    public void readyingStopsASimulationWhichGoesBackToWaiting() {
        Tournament t = tournament(Structure.SWISS, 6);
        boolean[] interrupted = {false};
        TournamentRunner r = runner(t, task -> new Thread() {
            @Override
            public void interrupt() {
                interrupted[0] = true;
            }
        });
        r.queueRound(false);
        r.ready(0);
        assertTrue(interrupted[0]);
        endMatch(r);
        assertEquals(r.onScreen(), t.pairingOf(0), "the player goes before the match in line");
        assertEquals(inState(r, MatchState.STOPPED).size(), 1);
        r.left(r.onScreen(), 0);
        endMatch(r);
        assertEquals(inState(r, MatchState.STOPPED).size(), 1, "a stopped match leaves the line");
        assertEquals(inState(r, MatchState.SIMULATING).size(), 0);
    }

    @Test
    public void leavingAMatchForfeitsItAndEndsReadiness() {
        Tournament t = tournament(Structure.SWISS, 4);
        TournamentRunner r = runner(t);
        r.ready(0);
        r.left(r.onScreen(), 0);
        Standing human = t.view().standings().stream().filter(s -> s.entrant() == 0).findFirst().orElseThrow();
        assertEquals(human.losses(), 1);
        r.finishWeighted();
        r.advance();
        assertEquals(t.view().round(), 2);
        assertNull(r.onScreen(), "the player has not readied for round 2");
    }

    @Test
    public void lostGauntletMatchIsPlayedAgainAndStaysInTheSave() {
        Tournament t = tournament(Structure.GAUNTLET, 3);
        TournamentRunner r = runner(t);
        r.ready(0);
        r.left(r.onScreen(), 0);
        assertNull(r.onScreen(), "the player readies again to replay it");
        assertEquals(Tournament.entrants(t.pairingOf(0)), List.of(0, 1));
        assertFalse(t.isOut(0));
        assertEquals(t.wins(1), 1);
        Tournament read = Tournament.fromSaved(t.save());
        assertEquals(read.view(), t.view());
        read.report(read.pairingOf(0), 0, List.of(2, 0), Decided.PLAYED);
        read.report(read.pairingOf(0), 0, List.of(2, 0), Decided.PLAYED);
        assertEquals(read.view().champion(), 0);
    }

    @Test
    public void skippingSimulationsDecidesOnlyTheCurrentRound() {
        Tournament t = tournament(Structure.SWISS, 4);
        t.report(t.pairingOf(0), 0, List.of(2, 0), Decided.PLAYED);
        TournamentRunner r = runner(t);
        r.queueRound(false);
        r.finishWeighted();
        assertEquals(inState(r, MatchState.SIMULATING).size(), 1, "the match being played is left to finish");
        endMatch(r);
        r.finishWeighted();
        assertEquals(t.view().round(), 2);
        assertTrue(t.view().schedule().get(1).stream().noneMatch(m -> m.state() == MatchState.DONE), "round 2 is paired but not decided");
    }

    @Test
    public void reloadedTournamentDrawsTheSameWeightedResults() {
        Tournament t = tournament(Structure.ROUND_ROBIN, 8);
        t.undecided().forEach(p -> t.reportWeighted(p, entrant -> 0));
        Tournament loaded = Tournament.fromSaved(t.save());
        for (Tournament each : List.of(t, loaded)) {
            each.undecided().forEach(p -> each.reportWeighted(p, entrant -> 0));
        }
        assertEquals(loaded.view(), t.view());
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
                t.report(p, winner, winner == 0 ? List.of(2, 0) : List.of(0, 2), Decided.PLAYED);
            }
            champions.add(t.view().champion());
            assertEquals(Tournament.fromSaved(t.save()).view().champion(), t.view().champion(), "seed " + seed);
        }
        assertEquals(champions, Set.of(0, 1, 2));
    }

    @Test
    public void swissRoundsStopAtARoundRobinsLength() {
        Tournament t = new Tournament("Test", new Settings(Structure.SWISS, 10, 3, AiMatches.WEIGHTED, BetweenRounds.SIDEBOARD, MatchShape.ONE_V_ONE, GauntletLoss.ENDS),
                List.of("P0", "P1", "P2"), 1);
        assertEquals(t.settings().rounds(), 3);
        assertEquals(Tournament.roundChoices(Structure.SWISS, 5), List.of(2, 3, 4, 5));
    }

    @Test
    public void fieldsThatCannotPlayAreBlocked() {
        assertNull(Tournament.problem(Structure.SWISS, MatchShape.ONE_V_ONE, List.of(0, 1, 2)));
        assertNotNull(Tournament.problem(Structure.SWISS, MatchShape.ONE_V_ONE, List.of(0, 1)), "Swiss needs three entrants");
        assertNull(Tournament.problem(Structure.SINGLE_ELIMINATION, MatchShape.TWO_V_TWO, List.of(0, 0, 1, 1)));
        assertNotNull(Tournament.problem(Structure.SINGLE_ELIMINATION, MatchShape.TWO_V_TWO, List.of(0, 0, 0, 1)), "a team of three");
        assertNotNull(Tournament.problem(Structure.SINGLE_ELIMINATION, MatchShape.TWO_V_TWO, List.of(0, 0, 1, 1, 2)), "an odd seat");
    }

    @Test
    public void forfeitGivesTheWinnerTheGamesTheyNeeded() {
        Tournament t = tournament(Structure.SWISS, 4);
        TournamentPairing mine = t.pairingOf(0);
        // The player won the first game and left the match in the second
        int place = Tournament.entrants(mine).indexOf(0);
        t.forfeit(mine, place, place == 0 ? List.of(1, 0) : List.of(0, 1));
        Standing human = t.view().standings().stream().filter(s -> s.entrant() == 0).findFirst().orElseThrow();
        assertEquals(human.losses(), 1);
        assertEquals(human.gw(), 33);
        Match done = t.view().schedule().get(0).stream().filter(m -> m.players().contains(0)).findFirst().orElseThrow();
        assertEquals(done.decided(), Decided.FORFEIT);
    }
}
