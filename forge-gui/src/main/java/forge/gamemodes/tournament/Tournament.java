package forge.gamemodes.tournament;

import java.io.Serial;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Function;
import java.util.function.IntToDoubleFunction;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import forge.ai.LobbyPlayerAi;
import forge.gamemodes.tournament.TournamentView.Entrant;
import forge.gamemodes.tournament.TournamentView.LogKind;
import forge.gamemodes.tournament.TournamentView.LogLine;
import forge.gamemodes.tournament.TournamentView.Mark;
import forge.gamemodes.tournament.TournamentView.Match;
import forge.gamemodes.tournament.TournamentView.MatchState;
import forge.gamemodes.tournament.TournamentView.Standing;
import forge.gamemodes.tournament.system.AbstractTournament;
import forge.gamemodes.tournament.system.TournamentBracket;
import forge.gamemodes.tournament.system.TournamentGauntlet;
import forge.gamemodes.tournament.system.TournamentPairing;
import forge.gamemodes.tournament.system.TournamentPlayer;
import forge.gamemodes.tournament.system.TournamentRoundRobin;
import forge.gamemodes.tournament.system.TournamentSwiss;
import forge.util.Localizer;
import forge.util.MyRandom;

/**
 * A tournament over a field of entrants: its settings, its pairing engine, and how each result was decided. It holds no decks,
 * so each GUI keeps them in its own way, such as in {@link TournamentField}.
 * The human entrants come first, and the rest are played by the AI.
 * Methods that use its results are synchronized, because the host's threads share it.
 */
public final class Tournament {
    public enum Structure {
        SWISS, SINGLE_ELIMINATION, ROUND_ROBIN, GAUNTLET;

        /** The fewest entrants the structure can pair. Swiss with two would play the same match every round. */
        private int minEntrants() {
            return this == SWISS ? 3 : 2;
        }

        /** Why a field of this many entrants cannot play the structure, or null. teams says whether each entrant is a team. */
        public String problem(final int entrants, final boolean teams) {
            return entrants >= minEntrants() ? null
                    : Localizer.getInstance().getMessage(teams ? "lblTourneyNeedsTeams" : "lblTourneyNeedsPlayers", minEntrants());
        }
    }
    /** Who plays each match: one player against another, or one team of two against another, under Two-Headed Giant's rules or not. */
    public enum MatchShape {
        ONE_V_ONE, TWO_V_TWO, TWO_HEADED_GIANT;

        public int teamSize() {
            return this == ONE_V_ONE ? 1 : 2;
        }

        /** Why this many seats cannot be split into two or more whole teams of the shape, or null. */
        public String problem(final int seats) {
            final int size = teamSize();
            return size == 1 || seats % size == 0 && seats >= 2 * size ? null : Localizer.getInstance().getMessage("lblTourneyEvenSeats");
        }
    }
    public enum AiMatches { WEIGHTED, SIMULATED }
    public enum BetweenRounds { SIDEBOARD, FREE, LOCKED }
    /** What a loss does to a gauntlet's run: ends it, or has the match played again. The other structures always count a loss. */
    public enum GauntletLoss { ENDS, REPLAYS }
    public enum Decided { PLAYED, SIMULATED, WEIGHTED, BYE, FORFEIT }

    /** games is the most games in a match: 1, 3 or 5. loss is null in an older save, which then counts as ENDS. */
    public record Settings(Structure structure, int rounds, int games, AiMatches ai, BetweenRounds between, MatchShape shape,
            GauntletLoss loss) implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;
        /** What a new tournament starts with. */
        public static final Settings DEFAULT = new Settings(Structure.GAUNTLET, 0, 3, AiMatches.SIMULATED, BetweenRounds.SIDEBOARD,
                MatchShape.ONE_V_ONE, GauntletLoss.ENDS);

        /** Whether every choice is made. Gson leaves out what its text lacks instead of refusing it. */
        public boolean isComplete() {
            return structure != null && ai != null && between != null && shape != null && loss != null;
        }
    }

    /**
     * A tournament as it is kept between sessions: what it started from, and each result in the order it was reported.
     * entrants are each seat's name, a team's seats in turn. The first humans entrants are human. A match that was being played when
     * it was saved is played again. seating is the entrants in the order the first round pairs them, or null to draw it from the seed.
     */
    public record Saved(String name, Settings settings, long seed, List<String> entrants, int humans, List<Integer> seating,
            List<LogLine> results) implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;

        public Saved named(final String newName) {
            return new Saved(newName, settings, seed, entrants, humans, seating, results);
        }
    }

    /** The share of weighted results the stronger side wins, as in Quest's draft tournaments. */
    private static final int STRONGER_WINS_PERCENT = 75;
    /** A game-win or match-win share below a third counts as a third, as Magic's tiebreakers do. */
    private static final double FLOOR = 1.0 / 3;

    private String name;
    private final Settings settings;
    private final long seed;
    /** Each seat's name, a team's seats in turn. */
    private final List<String> seatNames;
    private final int humans;
    private final List<Integer> seating;
    private final List<TournamentPlayer> players = new ArrayList<>();
    private final AbstractTournament engine;
    private final Map<TournamentPairing, Decided> decided = new IdentityHashMap<>();
    /** The order each pairing was made in. A round lists its matches in this order, so a bracket's boxes stay where they began. */
    private final Map<TournamentPairing, Integer> made = new IdentityHashMap<>();
    private final List<LogLine> log = new ArrayList<>();
    /** Each entrant's place in a draw made at the start, which orders entrants level on every tiebreaker. */
    private final List<Integer> lots;

    /** seatNames are each seat's, a team's seats in turn. The first humans entrants are human. */
    public Tournament(final String name, final Settings settings, final List<String> seatNames, final int humans) {
        this(name, settings, seatNames, humans, MyRandom.getRandom().nextLong(), null);
    }

    /** seed decides the pairings, so the same seed and the same results pair the same matches. */
    private Tournament(final String name, final Settings settings, final List<String> seatNames, final int humans, final long seed,
            final List<Integer> seating) {
        final int size = settings.shape().teamSize();
        final List<Integer> teamOf = IntStream.range(0, seatNames.size()).mapToObj(i -> i / size).collect(Collectors.toList());
        final String problem = problem(settings.structure(), settings.shape(), teamOf);
        if (problem != null) {
            throw new IllegalArgumentException(problem);
        }
        // Only the first entrant plays a gauntlet's run
        if (humans < 1 || humans > (settings.structure() == Structure.GAUNTLET ? 1 : seatNames.size() / size)) {
            throw new IllegalArgumentException(humans + " human entrants in a " + settings.structure() + " of " + seatNames.size() / size);
        }
        this.name = name;
        this.seed = seed;
        this.seatNames = distinct(seatNames);
        this.humans = humans;
        this.seating = seating;
        for (int i = 0; i < seatNames.size() / size; i++) {
            final String team = String.join(" & ", this.seatNames.subList(i * size, (i + 1) * size));
            players.add(new TournamentPlayer(new LobbyPlayerAi(team, null), i));
        }
        lots = IntStream.range(0, players.size()).boxed().collect(Collectors.toList());
        Collections.shuffle(lots, new Random(seed));
        final List<TournamentPlayer> field = seating == null ? players : seating.stream().map(players::get).collect(Collectors.toList());
        engine = switch (settings.structure()) {
            case SWISS -> new TournamentSwiss(field, 2);
            case SINGLE_ELIMINATION -> new TournamentBracket(field, 2);
            case ROUND_ROBIN -> new TournamentRoundRobin(field, 2);
            case GAUNTLET -> new TournamentGauntlet(field, settings.loss() == GauntletLoss.REPLAYS);
        };
        engine.setRandom(new Random(seed));
        final int rounds = rounds(settings.structure(), players.size(), settings.rounds());
        engine.setTotalRounds(rounds);
        this.settings = new Settings(settings.structure(), rounds, settings.games(), settings.ai(), settings.between(), settings.shape(),
                settings.loss());
        if (seating == null) {
            engine.initializeTournament();
        } else {
            engine.start();
        }
        afterPairing();
    }

    /**
     * The names with a number added to each repeat, because a game tells its players apart by name. The list is a plain ArrayList,
     * because Saved serializes it and an older Android runtime may lack the class behind List.copyOf.
     */
    private static List<String> distinct(final List<String> names) {
        final List<String> out = new ArrayList<>();
        for (final String n : names) {
            String name = n;
            for (int k = 2; out.contains(name); k++) {
                name = n + " " + k;
            }
            out.add(name);
        }
        return out;
    }

    /** The rounds a structure plays for a field of the given size. Swiss plays as many as a bracket of that size would. */
    public static int defaultRounds(final Structure structure, final int entrants) {
        return switch (structure) {
            case SWISS -> Math.max(1, TournamentSwiss.roundsFor(entrants));
            case SINGLE_ELIMINATION -> Math.max(1, TournamentBracket.roundsFor(entrants));
            case ROUND_ROBIN -> TournamentRoundRobin.roundsFor(entrants);
            case GAUNTLET -> TournamentGauntlet.roundsFor(entrants);
        };
    }

    /** The round counts a player may choose for a field. Only Swiss offers a choice, and past a round robin's length it could only pair rematches. */
    public static List<Integer> roundChoices(final Structure structure, final int entrants) {
        return structure == Structure.SWISS ? IntStream.rangeClosed(2, defaultRounds(Structure.ROUND_ROBIN, entrants)).boxed().collect(Collectors.toList())
                : List.of(defaultRounds(structure, entrants));
    }

    /**
     * The rounds a field plays: wanted if it is one of the choices, the most there are if it is more, such as after seats were
     * removed, and otherwise the structure's own.
     */
    public static int rounds(final Structure structure, final int entrants, final int wanted) {
        final List<Integer> choices = roundChoices(structure, entrants);
        if (choices.contains(wanted)) {
            return wanted;
        }
        final int most = choices.isEmpty() ? 0 : choices.get(choices.size() - 1);
        return wanted > most && most > 0 ? most : defaultRounds(structure, entrants);
    }

    /**
     * Why seats on these teams cannot play a tournament of this structure and shape, or null. teamOf holds each seat's team. In a
     * shape with teams, each team must hold a team's seats. Otherwise the teams are not used.
     */
    public static String problem(final Structure structure, final MatchShape shape, final List<Integer> teamOf) {
        final int size = shape.teamSize();
        final String seats = shape.problem(teamOf.size());
        if (seats != null) {
            return seats;
        }
        if (size > 1 && teamOf.stream().collect(Collectors.groupingBy(t -> t, Collectors.counting())).values().stream().anyMatch(n -> n != size)) {
            return Localizer.getInstance().getMessage("lblTourneyTeamsOfTwo");
        }
        return structure.problem(teamOf.size() / size, size > 1);
    }

    /** Rebuilds a saved tournament by reporting its results again, from the same seed. */
    public static Tournament fromSaved(final Saved saved) {
        final Tournament t = new Tournament(saved.name(), saved.settings(), saved.entrants(), saved.humans(), saved.seed(), saved.seating());
        for (final LogLine result : saved.results()) {
            final TournamentPairing pairing = t.engine.getActivePairings().stream()
                    .filter(p -> p.getRound() == result.round() && entrants(p).equals(result.players())).findFirst()
                    .orElseThrow(() -> new IllegalStateException("No match in round " + result.round() + " between " + result.players()));
            t.report(pairing, result.winner(), result.games(), result.decided());
        }
        return t;
    }

    /** The tournament for saving. Byes are left out of the results, because pairing brings them back. */
    public synchronized Saved save() {
        final List<LogLine> results = log.stream().filter(l -> l.kind() == LogKind.RESULT && l.decided() != Decided.BYE).collect(Collectors.toList());
        return new Saved(name, settings, seed, seatNames, humans, seating, results);
    }

    public synchronized void rename(final String newName) {
        name = newName;
    }

    public Settings settings() {
        return settings;
    }

    public synchronized boolean isOver() {
        return engine.isTournamentOver();
    }

    int seatCount() {
        return seatNames.size();
    }

    public String seatName(final int seat) {
        return seatNames.get(seat);
    }

    /** An entrant's seats, a team's in turn. */
    public List<Integer> seats(final int entrant) {
        final int size = settings.shape().teamSize();
        return IntStream.range(entrant * size, (entrant + 1) * size).boxed().collect(Collectors.toList());
    }

    public boolean isHuman(final int entrant) {
        return entrant < humans;
    }

    public boolean hasHuman(final TournamentPairing pairing) {
        return entrants(pairing).stream().anyMatch(this::isHuman);
    }

    /** The entrant numbers of a pairing's players, in the pairing's order. */
    public static List<Integer> entrants(final TournamentPairing pairing) {
        return pairing.getPairedPlayers().stream().map(TournamentPlayer::getIndex).collect(Collectors.toList());
    }

    /** Whether the entrant can play no more matches: knocked out of a bracket, or a gauntlet run that ended. */
    public synchronized boolean isOut(final int entrant) {
        return switch (settings.structure()) {
            case SINGLE_ELIMINATION -> !players.get(entrant).isActive();
            case GAUNTLET -> entrant == 0 && !players.get(entrant).isActive();
            default -> false;
        };
    }

    /** The matches the entrant has won, without byes. */
    public synchronized int wins(final int entrant) {
        return players.get(entrant).getWins();
    }

    /** The match the entrant has still to play this round, or null. */
    public synchronized TournamentPairing pairingOf(final int entrant) {
        return undecided().stream().filter(p -> entrants(p).contains(entrant)).findFirst().orElse(null);
    }

    /** The round's match at the given place in its list, or null. */
    public synchronized TournamentPairing pairing(final int round, final int index) {
        final List<TournamentPairing> pairings = pairingsOf(round);
        return index < 0 || index >= pairings.size() ? null : pairings.get(index);
    }

    private int gamesToWin() {
        return settings.games() / 2 + 1;
    }

    /** The random for the next weighted result. It depends only on the seed and the log, so a reloaded tournament carries on as it would have. */
    private Random nextRandom() {
        final Random seeds = new Random(seed);
        for (int i = 0; i < log.size(); i++) {
            seeds.nextLong();
        }
        return new Random(seeds.nextLong());
    }

    /** A result for a weighted match: the side with the higher strength wins most of the time, by a match-shaped score. strength is each entrant's. */
    private List<Integer> weighted(final TournamentPairing pairing, final IntToDoubleFunction strength) {
        final List<Integer> who = entrants(pairing);
        final double first = strength.applyAsDouble(who.get(0));
        final double second = strength.applyAsDouble(who.get(1));
        final Random random = nextRandom();
        final boolean firstWins = first == second ? random.nextBoolean()
                : (first > second) == (random.nextInt(100) < STRONGER_WINS_PERCENT);
        final int needed = gamesToWin();
        final int loser = random.nextInt(needed);
        return firstWins ? Arrays.asList(needed, loser) : Arrays.asList(loser, needed);
    }

    /** Records a match. winner is a position in the pairing. Byes that the next round brings are resolved at once. */
    public synchronized void report(final TournamentPairing pairing, final int winner, final List<Integer> games, final Decided how) {
        pairing.setResult(pairing.getPairedPlayers().get(winner), games);
        decided.put(pairing, how);
        log.add(new LogLine(LogKind.RESULT, pairing.getRound(), entrants(pairing), games, winner, how));
        engine.reportMatchCompletion(pairing);
        afterPairing();
    }

    public synchronized void reportWeighted(final TournamentPairing pairing, final IntToDoubleFunction strength) {
        final List<Integer> games = weighted(pairing, strength);
        report(pairing, games.get(0) > games.get(1) ? 0 : 1, games, Decided.WEIGHTED);
    }

    /** Records a match that one side left. loser is that side's position in the pairing. The other side is given the games it still needed. */
    public synchronized void forfeit(final TournamentPairing pairing, final int loser, final List<Integer> games) {
        final List<Integer> result = new ArrayList<>(games);
        result.set(1 - loser, gamesToWin());
        report(pairing, 1 - loser, result, Decided.FORFEIT);
    }

    private void afterPairing() {
        engine.getActivePairings().forEach(p -> made.putIfAbsent(p, made.size()));
        TournamentPairing bye;
        while ((bye = engine.getActivePairings().stream().filter(TournamentPairing::isBye).findFirst().orElse(null)) != null) {
            bye.setResult(bye.getPairedPlayers().get(0), Arrays.asList(0));
            decided.put(bye, Decided.BYE);
            log.add(new LogLine(LogKind.RESULT, bye.getRound(), entrants(bye), bye.getGamesWon(), 0, Decided.BYE));
            engine.reportMatchCompletion(bye);
            engine.getActivePairings().forEach(p -> made.putIfAbsent(p, made.size()));
        }
        final int round = engine.getActiveRound();
        if (!engine.isTournamentOver() && log.stream().noneMatch(l -> l.kind() == LogKind.PAIRED && l.round() == round)) {
            log.add(new LogLine(LogKind.PAIRED, round, Collections.emptyList(), Collections.emptyList(), -1, null));
        }
    }

    /** The current round's matches with no result yet. */
    public synchronized List<TournamentPairing> undecided() {
        return engine.getActivePairings().stream().filter(p -> !p.isBye()).collect(Collectors.toList());
    }

    /** The tournament with every undecided match waiting. */
    public TournamentView view() {
        return view(p -> undecidedMatch(p, MatchState.WAITING, 0));
    }

    static Match undecidedMatch(final TournamentPairing p, final MatchState state, final int place) {
        return new Match(p.getRound(), entrants(p), p.getGamesWon(), -1, state, null, 0, 0, place);
    }

    /** undecided gives the row of a match with no result. */
    synchronized TournamentView view(final Function<TournamentPairing, Match> undecided) {
        final List<Entrant> entrants = new ArrayList<>();
        for (final TournamentPlayer p : players) {
            entrants.add(new Entrant(p.getPlayer().getName(), isHuman(p.getIndex()), isOut(p.getIndex())));
        }
        final List<List<Match>> schedule = new ArrayList<>();
        for (int round = 1; round <= settings.rounds(); round++) {
            schedule.add(pairingsOf(round).stream().map(p -> decided.containsKey(p) ? decidedMatch(p) : undecided.apply(p))
                    .collect(Collectors.toList()));
        }
        final List<Standing> standings = standings(schedule);
        final boolean over = engine.isTournamentOver();
        return new TournamentView(name, settings, entrants, engine.getActiveRound(), settings.rounds(), schedule, standings,
                List.copyOf(log), over, over ? champion(standings) : -1);
    }

    private List<TournamentPairing> pairingsOf(final int round) {
        final List<TournamentPairing> pairings = new ArrayList<>();
        if (round > engine.getActiveRound() || engine.getActiveRound() == 0) {
            if (engine instanceof TournamentRoundRobin rr && !engine.isTournamentOver()) {
                pairings.addAll(rr.pairingsForRound(round));
            }
            return pairings;
        }
        engine.getCompletedPairings().stream().filter(p -> p.getRound() == round).forEach(pairings::add);
        engine.getActivePairings().stream().filter(p -> p.getRound() == round).forEach(pairings::add);
        pairings.sort(Comparator.comparingInt(p -> made.getOrDefault(p, Integer.MAX_VALUE)));
        return pairings;
    }

    private Match decidedMatch(final TournamentPairing p) {
        return new Match(p.getRound(), entrants(p), p.getGamesWon(), p.getPairedPlayers().indexOf(p.getWinner()), MatchState.DONE,
                decided.get(p), 0, 0, 0);
    }

    /** Ordered by points, then opponents' match-win share, then game-win share, then the draw. */
    private List<Standing> standings(final List<List<Match>> schedule) {
        final int n = players.size();
        final int[] gamesWon = new int[n];
        final int[] gamesPlayed = new int[n];
        final List<List<TournamentPlayer>> opponents = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            opponents.add(new ArrayList<>());
        }
        for (final TournamentPairing p : engine.getCompletedPairings()) {
            if (p.isBye()) {
                continue;
            }
            final List<Integer> games = p.getGamesWon();
            for (int k = 0; k < 2; k++) {
                final int i = p.getPairedPlayers().get(k).getIndex();
                opponents.get(i).add(p.getPairedPlayers().get(1 - k));
                gamesWon[i] += games.get(k);
                gamesPlayed[i] += games.get(0) + games.get(1);
            }
        }
        final List<Standing> standings = new ArrayList<>();
        for (final TournamentPlayer p : players) {
            final int i = p.getIndex();
            final double omw = opponents.get(i).stream().mapToDouble(Tournament::matchShare).average().orElse(0);
            final double gw = gamesPlayed[i] == 0 ? 0 : Math.max(FLOOR, (double) gamesWon[i] / gamesPlayed[i]);
            standings.add(new Standing(i, p.getWins() + p.getByes(), p.getLosses(), p.getByes(), p.getScore(), (int) Math.round(omw * 100),
                    (int) Math.round(gw * 100), schedule.stream().map(round -> mark(round, i)).collect(Collectors.toList())));
        }
        standings.sort(Comparator.comparingInt(Standing::points).thenComparingInt(Standing::omw).thenComparingInt(Standing::gw)
                .thenComparingInt(s -> lots.get(s.entrant())).reversed());
        return standings;
    }

    private static double matchShare(final TournamentPlayer p) {
        final int won = p.getWins() + p.getByes();
        return Math.max(FLOOR, (double) won / (won + p.getLosses()));
    }

    private static Mark mark(final List<Match> round, final int entrant) {
        final Match match = round.stream().filter(m -> m.players().contains(entrant)).findFirst().orElse(null);
        if (match == null) {
            return Mark.NONE;
        }
        return switch (match.state()) {
            case DONE -> match.decided() == Decided.BYE ? Mark.BYE : match.players().get(match.winner()) == entrant ? Mark.WON : Mark.LOST;
            case PLAYING, SIMULATING -> Mark.PLAYING;
            default -> Mark.NONE;
        };
    }

    private int champion(final List<Standing> standings) {
        return switch (settings.structure()) {
            case SINGLE_ELIMINATION -> engine.getCompletedPairings().stream().filter(p -> !p.isBye())
                    .reduce((a, b) -> b).map(p -> p.getWinner().getIndex()).orElse(-1);
            case GAUNTLET -> players.get(0).isActive() ? 0 : -1;
            default -> standings.isEmpty() ? -1 : standings.get(0).entrant();
        };
    }
}
