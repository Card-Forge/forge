package forge.gamemodes.limited;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import forge.LobbyPlayer;
import forge.deck.Deck;
import forge.deck.DeckGroup;
import forge.game.Game;
import forge.game.GameEndReason;
import forge.game.GameRules;
import forge.game.GameType;
import forge.game.Match;
import forge.game.player.Player;
import forge.game.player.RegisteredPlayer;
import forge.gamemodes.match.HostedMatch;
import forge.localinstance.properties.ForgeConstants;
import forge.model.FModel;
import forge.player.GamePlayerUtil;
import forge.util.FileUtil;
import forge.util.Localizer;
import forge.util.storage.IStorage;

/**
 * A round robin event between a saved limited deck and every AI deck of its pod.
 * <p>
 * Every participant meets every other participant once. The human plays its own matches; the matches between two
 * AI decks are simulated without a GUI, the way the "sim" command line mode plays them. The event and its results
 * are saved after every match, so it can be resumed later and its standings checked at any time.
 * <p>
 * Participant 0 is the human; participant {@code i > 0} plays the AI deck at index {@code i - 1} of the deck group.
 */
public class LimitedRoundRobin {
    /** Match points for a won and a drawn match. */
    public static final int POINTS_WIN = 3, POINTS_DRAW = 1;
    private static final int BYE = -1;
    private static final String SAVE_DIR = ForgeConstants.USER_DIR + "roundrobin" + ForgeConstants.PATH_SEPARATOR;

    /** One match of the schedule. */
    public static final class Pairing {
        public final int round, a, b;
        int winsA, winsB, draws;
        boolean done;

        Pairing(final int round0, final int a0, final int b0) {
            round = round0;
            a = a0;
            b = b0;
        }

        public boolean isDone() { return done; }
        public boolean isBye() { return a == BYE || b == BYE; }
        public boolean hasHuman() { return a == 0 || b == 0; }
        public int getWinsA() { return winsA; }
        public int getWinsB() { return winsB; }

        /** @return the winning participant, BYE for a drawn match */
        public int getWinner() {
            return winsA > winsB ? a : winsB > winsA ? b : BYE;
        }

        public int opponentOf(final int p) {
            return a == p ? b : a;
        }
    }

    /** The results of one participant. */
    public static final class Standing {
        public final int participant;
        public final String name;
        public int matchWins, matchLosses, matchDraws, gameWins, gameLosses, rank;
        /** Points scored against the players with the same number of points: the first tiebreaker. */
        public int headToHead;

        Standing(final int participant0, final String name0) {
            participant = participant0;
            name = name0;
        }

        public int getPoints() {
            return matchWins * POINTS_WIN + matchDraws * POINTS_DRAW;
        }
    }

    private final GameType gameType;
    private final String deckName;
    private final List<String> names = new ArrayList<>();
    private final List<Pairing> pairings = new ArrayList<>();
    private int rounds;

    private LimitedRoundRobin(final GameType gameType0, final String deckName0) {
        gameType = gameType0;
        deckName = deckName0;
    }

    /**
     * Creates a new event with a full schedule (circle method). With an odd number of participants one of them sits
     * out each round; the round the human sits out is played first, so the event is over as soon as the human has
     * played its last match.
     */
    public static LimitedRoundRobin create(final GameType gameType, final String deckName, final String humanName, final int aiCount) {
        final LimitedRoundRobin rr = new LimitedRoundRobin(gameType, deckName);
        rr.names.add(humanName);
        for (int i = 1; i <= aiCount; i++) {
            rr.names.add(Localizer.getInstance().getMessage("lblRoundRobinOpponent", String.valueOf(i)));
        }

        final List<Integer> seats = new ArrayList<>();
        for (int i = 0; i <= aiCount; i++) {
            seats.add(i);
        }
        if (seats.size() % 2 == 1) {
            seats.add(BYE);
        }
        final int n = seats.size();
        rr.rounds = n - 1;

        final List<List<int[]>> schedule = new ArrayList<>();
        for (int r = 0; r < rr.rounds; r++) {
            final List<int[]> round = new ArrayList<>();
            for (int i = 0; i < n / 2; i++) {
                round.add(new int[] {seats.get(i), seats.get(n - 1 - i)});
            }
            schedule.add(round);
            // keep the first seat fixed and rotate the others
            seats.add(1, seats.remove(n - 1));
        }
        // play the round where the human has a bye first
        for (int r = 0; r < schedule.size(); r++) {
            boolean humanBye = false;
            for (final int[] m : schedule.get(r)) {
                humanBye |= (m[0] == 0 && m[1] == BYE) || (m[1] == 0 && m[0] == BYE);
            }
            if (humanBye) {
                schedule.add(0, schedule.remove(r));
                break;
            }
        }
        for (int r = 0; r < schedule.size(); r++) {
            for (final int[] m : schedule.get(r)) {
                final Pairing p = new Pairing(r + 1, m[0], m[1]);
                p.done = p.isBye();
                rr.pairings.add(p);
            }
        }
        rr.save();
        return rr;
    }

    public GameType getGameType() { return gameType; }
    public String getDeckName() { return deckName; }
    public int getRounds() { return rounds; }
    public String getName(final int participant) { return names.get(participant); }
    public int getAiCount() { return names.size() - 1; }

    /** @return the round of the first match not played yet, or the last round when the event is over */
    public int getCurrentRound() {
        for (final Pairing p : pairings) {
            if (!p.done) {
                return p.round;
            }
        }
        return rounds;
    }

    public boolean isOver() {
        for (final Pairing p : pairings) {
            if (!p.done) {
                return false;
            }
        }
        return true;
    }

    /** @return the next match of the human not played yet, or null if it has played them all */
    public Pairing getNextHumanPairing() {
        for (final Pairing p : pairings) {
            if (!p.done && p.hasHuman()) {
                return p;
            }
        }
        return null;
    }

    /** @return how many matches between two AI decks are left before the next match of the human */
    public int countAiMatchesBeforeHuman() {
        final Pairing next = getNextHumanPairing();
        final int lastRound = next == null ? rounds : next.round;
        int count = 0;
        for (final Pairing p : pairings) {
            if (!p.done && !p.hasHuman() && p.round <= lastRound) {
                count++;
            }
        }
        return count;
    }

    /**
     * Simulates every AI match up to and including the round of the human's next match (or every remaining one if the
     * human has played all its matches). Runs in the calling thread: never call it from the GUI thread.
     *
     * @param aiDecks the AI decks of the pod, in the order of the deck group
     * @param progress receives a message before every simulated match, may be null
     */
    public void simulateAiMatches(final List<Deck> aiDecks, final Consumer<String> progress) {
        final Pairing next = getNextHumanPairing();
        final int lastRound = next == null ? rounds : next.round;
        final int total = countAiMatchesBeforeHuman();
        int index = 0;
        for (final Pairing p : pairings) {
            if (p.done || p.hasHuman() || p.round > lastRound) {
                continue;
            }
            index++;
            if (progress != null) {
                progress.accept(Localizer.getInstance().getMessage("lblRoundRobinSimulating",
                        String.valueOf(index), String.valueOf(total), names.get(p.a), names.get(p.b)));
            }
            if (!simulate(p, aiDecks.get(p.a - 1), aiDecks.get(p.b - 1))) {
                return; // interrupted: the match stays unplayed and is simulated next time
            }
            save();
        }
    }

    /** @return false when the calling thread was interrupted before the match was over */
    private boolean simulate(final Pairing p, final Deck deckA, final Deck deckB) {
        final GameRules rules = HostedMatch.getDefaultRules(gameType);
        rules.setPlayForAnte(false);
        if (gameType == GameType.CommanderDraft) {
            rules.setAppliedVariants(java.util.EnumSet.of(GameType.Commander));
        }
        final LobbyPlayer playerA = GamePlayerUtil.createAiPlayer(names.get(p.a), p.a);
        final LobbyPlayer playerB = GamePlayerUtil.createAiPlayer(names.get(p.b), p.b);
        final List<RegisteredPlayer> players = new ArrayList<>();
        players.add(register(deckA).setPlayer(playerA));
        players.add(register(deckB).setPlayer(playerB));

        final Match match = new Match(rules, players, names.get(p.a) + " vs " + names.get(p.b));
        // drawn games do not count toward winning the match, so cap how many can be played
        final int maxGames = rules.getGamesPerMatch() * 2 + 1;
        int played = 0;
        final int timeout = rules.getSimTimeout();
        while (!match.isMatchOver() && played < maxGames) {
            if (!playHeadlessGame(match, timeout)) {
                return false;
            }
            played++;
        }
        p.winsA = match.getGamesWonBy(playerA);
        p.winsB = match.getGamesWonBy(playerB);
        p.draws = Math.max(0, played - p.winsA - p.winsB);
        p.done = true;
        return true;
    }

    /** How long a game told to stop has to actually end. */
    private static final long STOP_GRACE_MILLIS = 15000;
    /** Names the thread of each simulated game. */
    private static final String SIM_THREAD_NAME = "RoundRobinSimGame";

    /**
     * Plays one game between AI players without a GUI. A game that takes longer than the timeout is stopped as a
     * draw: the draw is recorded at once, then its thread is told to stop and waited for.
     *
     * @return false when the calling thread was interrupted (the game is stopped and recorded as a draw)
     */
    private static boolean playHeadlessGame(final Match match, final int timeoutSeconds) {
        final Game game = match.createGame();
        game.setNoGUIUser();
        // like the "sim" mode: no Monte Carlo rollouts, which keeps simulated games fast
        game.AI_FLAT_MONTE_CARLO = false;
        final Thread thread = new Thread(() -> {
            try {
                match.startGame(game);
            } catch (final Throwable e) {
                if (!game.isGameOver()) { // after a stop, errors from the game winding down are expected
                    e.printStackTrace();
                }
            }
        }, SIM_THREAD_NAME);
        thread.setDaemon(true); // never keeps Forge from exiting
        thread.start();
        try {
            thread.join(TimeUnit.SECONDS.toMillis(timeoutSeconds));
        } catch (final InterruptedException e) {
            stopGame(game, thread);
            Thread.currentThread().interrupt();
            return false;
        }
        if (thread.isAlive()) {
            System.out.println("Round robin: simulated game reached the " + timeoutSeconds + " s limit, stopping it as a draw");
            stopGame(game, thread);
        }
        endAsDraw(game); // does nothing if the game is over, ends a game that crashed
        return true;
    }

    /**
     * Ends {@code game} as a draw unless it is over already. Every player still in the game gets a draw: on its own,
     * {@link Game#setGameOver} counts any player who has not lost as a winner.
     */
    private static void endAsDraw(final Game game) {
        synchronized (game) { // setGameOver locks the game too: the game cannot pick a winner meanwhile
            if (game.isGameOver()) {
                return;
            }
            for (final Player p : game.getPlayers()) {
                p.intentionalDraw();
            }
            game.setGameOver(GameEndReason.Draw);
        }
    }

    /**
     * Ends a running game as a draw and waits for its thread to finish. The game loop checks for the end of the game
     * before each step and AI decisions are time limited, so the thread ends within moments.
     */
    private static void stopGame(final Game game, final Thread thread) {
        endAsDraw(game);
        thread.interrupt();
        try {
            thread.join(STOP_GRACE_MILLIS);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (thread.isAlive()) {
            // Java cannot force a thread to stop: keep it from slowing down the rest of the event
            thread.setPriority(Thread.MIN_PRIORITY);
            System.err.println("Round robin: a stopped simulated game did not end within " + STOP_GRACE_MILLIS / 1000 + " s");
        }
    }

    private RegisteredPlayer register(final Deck deck) {
        final RegisteredPlayer player = gameType == GameType.CommanderDraft
                ? RegisteredPlayer.forCommander(deck) : new RegisteredPlayer(deck);
        player.assignConspiracies();
        return player;
    }

    /** Records the result of the human's match against {@code pairing}'s other participant. */
    public void recordHumanResult(final Pairing pairing, final int humanWins, final int opponentWins, final int draws) {
        if (pairing.done) {
            return;
        }
        if (pairing.a == 0) {
            pairing.winsA = humanWins;
            pairing.winsB = opponentWins;
        } else {
            pairing.winsA = opponentWins;
            pairing.winsB = humanWins;
        }
        pairing.draws = draws;
        pairing.done = true;
        save();
    }

    /**
     * @return the standings, best first: by match points, then head to head (points scored in the matches between the
     *         players tied on points), then game difference, then games won. Players still tied share a rank.
     */
    public List<Standing> getStandings() {
        final List<Standing> list = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            list.add(new Standing(i, names.get(i)));
        }
        for (final Pairing p : pairings) {
            if (!p.done || p.isBye()) {
                continue;
            }
            final Standing sa = list.get(p.a), sb = list.get(p.b);
            sa.gameWins += p.winsA;
            sa.gameLosses += p.winsB;
            sb.gameWins += p.winsB;
            sb.gameLosses += p.winsA;
            final int winner = p.getWinner();
            if (winner == BYE) {
                sa.matchDraws++;
                sb.matchDraws++;
            } else if (winner == p.a) {
                sa.matchWins++;
                sb.matchLosses++;
            } else {
                sb.matchWins++;
                sa.matchLosses++;
            }
        }
        // head to head: among the players tied on points, the points each scored in the matches between them
        for (final Pairing p : pairings) {
            if (!p.done || p.isBye()) {
                continue;
            }
            final Standing sa = list.get(p.a), sb = list.get(p.b);
            if (sa.getPoints() != sb.getPoints()) {
                continue;
            }
            final int winner = p.getWinner();
            sa.headToHead += winner == p.a ? POINTS_WIN : winner == BYE ? POINTS_DRAW : 0;
            sb.headToHead += winner == p.b ? POINTS_WIN : winner == BYE ? POINTS_DRAW : 0;
        }
        final Comparator<Standing> order = Comparator.comparingInt(Standing::getPoints)
                .thenComparingInt(s -> s.headToHead)
                .thenComparingInt(s -> s.gameWins - s.gameLosses)
                .thenComparingInt(s -> s.gameWins)
                .reversed();
        final List<Standing> sorted = new ArrayList<>(list);
        sorted.sort(order.thenComparingInt(s -> s.participant));
        for (int i = 0; i < sorted.size(); i++) {
            final Standing s = sorted.get(i);
            s.rank = i > 0 && order.compare(sorted.get(i - 1), s) == 0 ? sorted.get(i - 1).rank : i + 1;
        }
        return sorted;
    }

    /** @return the rank of the human in the standings */
    public int getHumanRank() {
        for (final Standing s : getStandings()) {
            if (s.participant == 0) {
                return s.rank;
            }
        }
        return 0;
    }

    /** @return the standings as text, one line per participant */
    public String getStandingsText() {
        final Localizer localizer = Localizer.getInstance();
        final StringBuilder sb = new StringBuilder();
        for (final Standing s : getStandings()) {
            sb.append(localizer.getMessage("lblRoundRobinStandingLine", String.valueOf(s.rank), s.name,
                    String.valueOf(s.matchWins), String.valueOf(s.matchLosses), String.valueOf(s.matchDraws),
                    String.valueOf(s.getPoints()), String.valueOf(s.gameWins), String.valueOf(s.gameLosses)));
            sb.append('\n');
        }
        return sb.toString().trim();
    }

    /** @return the results of the human's matches played so far, one line per match */
    public String getHumanResultsText() {
        final Localizer localizer = Localizer.getInstance();
        final StringBuilder sb = new StringBuilder();
        for (final Pairing p : pairings) {
            if (!p.done || p.isBye() || !p.hasHuman()) {
                continue;
            }
            final boolean humanIsA = p.a == 0;
            final int mine = humanIsA ? p.winsA : p.winsB, theirs = humanIsA ? p.winsB : p.winsA;
            sb.append(localizer.getMessage("lblRoundRobinResultLine", String.valueOf(p.round),
                    names.get(p.opponentOf(0)), String.valueOf(mine), String.valueOf(theirs)));
            sb.append('\n');
        }
        return sb.toString().trim();
    }

    //========== saving

    /**
     * The file of a deck's event: a readable part of the deck name, then a hash of the whole name. The hash keeps
     * names apart that the readable part cannot (non-Latin letters, or a different case on Windows).
     */
    private static String fileName(final GameType gameType, final String deckName) {
        String readable = deckName.replaceAll("[^A-Za-z0-9._ -]", "_");
        if (readable.length() > 40) {
            readable = readable.substring(0, 40);
        }
        return SAVE_DIR + gameType.name() + "_" + readable + "_" + hash(deckName) + ".txt";
    }

    private static String hash(final String text) {
        try {
            final byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            final StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                sb.append(String.format("%02x", digest[i]));
            }
            return sb.toString();
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every Java runtime has SHA-256
        }
    }

    public static boolean exists(final GameType gameType, final String deckName) {
        return new File(fileName(gameType, deckName)).exists();
    }

    public static void delete(final GameType gameType, final String deckName) {
        FileUtil.deleteFile(fileName(gameType, deckName));
    }

    /**
     * Deletes the saved round robin of a deck that is being deleted.
     * @param storageType Draft or Sealed: the kind of deck (a commander draft deck is a Draft deck)
     */
    public static void deleteForDeck(final GameType storageType, final String deckName) {
        delete(storageType, deckName);
        if (storageType == GameType.Draft) {
            delete(GameType.CommanderDraft, deckName); // commander draft events are saved under their own type
        }
    }

    /**
     * Deletes the saves whose deck no longer exists (deleted, renamed or removed from its folder by hand), and any
     * temporary file left by an interrupted save.
     */
    public static void deleteOrphans() {
        final File[] files = new File(SAVE_DIR).listFiles();
        if (files == null) {
            return;
        }
        for (final File file : files) {
            final String name = file.getName();
            if (name.endsWith(".tmp")) {
                FileUtil.deleteFile(file.getPath());
                continue;
            }
            if (!name.endsWith(".txt")) {
                continue;
            }
            String type = null, deck = null;
            try {
                for (final String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
                    if (line.startsWith("type=")) {
                        type = line.substring(5);
                    } else if (line.startsWith("deck=")) {
                        deck = line.substring(5);
                    }
                    if (type != null && deck != null) {
                        break;
                    }
                }
            } catch (final IOException e) {
                continue; // cannot tell what it belongs to: leave it alone
            }
            final IStorage<DeckGroup> decks = "Sealed".equals(type) ? FModel.getDecks().getSealed()
                    : "Draft".equals(type) || "CommanderDraft".equals(type) ? FModel.getDecks().getDraft() : null;
            if (decks != null && deck != null && !decks.contains(deck)) {
                FileUtil.deleteFile(file.getPath());
            }
        }
    }

    public synchronized void save() {
        FileUtil.ensureDirectoryExists(SAVE_DIR);
        final List<String> lines = new ArrayList<>();
        lines.add("type=" + gameType.name());
        lines.add("deck=" + deckName);
        lines.add("rounds=" + rounds);
        for (final String name : names) {
            lines.add("player=" + name);
        }
        for (final Pairing p : pairings) {
            lines.add("match=" + p.round + "," + p.a + "," + p.b + "," + p.winsA + "," + p.winsB + "," + p.draws + "," + (p.done ? 1 : 0));
        }
        // write a temporary file then move it over the old one, so a crash never leaves a half written save
        final Path target = Paths.get(fileName(gameType, deckName));
        final Path temp = Paths.get(target + ".tmp");
        try {
            Files.write(temp, lines, StandardCharsets.UTF_8);
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (final AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (final IOException e) {
            System.err.println("Could not save the round robin of " + deckName + ": " + e);
        }
    }

    /** @return the saved event of {@code deckName}, or null if there is none or it cannot be read */
    public static LimitedRoundRobin load(final GameType gameType, final String deckName) {
        final Path file = Paths.get(fileName(gameType, deckName));
        if (!Files.exists(file)) {
            return null;
        }
        try {
            final LimitedRoundRobin rr = new LimitedRoundRobin(gameType, deckName);
            String savedType = null, savedDeck = null;
            for (final String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                final int eq = line.indexOf('=');
                if (eq < 0) {
                    continue;
                }
                final String key = line.substring(0, eq), value = line.substring(eq + 1);
                switch (key) {
                    case "type" -> savedType = value;
                    case "deck" -> savedDeck = value;
                    case "rounds" -> rr.rounds = Integer.parseInt(value.trim());
                    case "player" -> rr.names.add(value);
                    case "match" -> {
                        final String[] f = value.split(",");
                        final Pairing p = new Pairing(Integer.parseInt(f[0]), Integer.parseInt(f[1]), Integer.parseInt(f[2]));
                        p.winsA = Integer.parseInt(f[3]);
                        p.winsB = Integer.parseInt(f[4]);
                        p.draws = Integer.parseInt(f[5]);
                        p.done = "1".equals(f[6]);
                        rr.pairings.add(p);
                    }
                    default -> { }
                }
            }
            if (!gameType.name().equals(savedType) || !deckName.equals(savedDeck) || !rr.isValid()) {
                System.err.println("Ignoring a round robin save that does not belong to " + deckName + " or is damaged: " + file);
                return null;
            }
            return rr;
        } catch (final IOException | RuntimeException e) {
            e.printStackTrace();
            return null;
        }
    }

    /** @return true when the schedule is a complete round robin of the saved participants */
    private boolean isValid() {
        final int n = names.size();
        if (n < 2) {
            return false;
        }
        final int seats = n % 2 == 0 ? n : n + 1;
        if (rounds != seats - 1 || pairings.size() != rounds * seats / 2) {
            return false;
        }
        final java.util.Set<String> met = new java.util.HashSet<>();
        for (final Pairing p : pairings) {
            if (p.round < 1 || p.round > rounds || p.a < BYE || p.a >= n || p.b < BYE || p.b >= n || p.a == p.b
                    || p.winsA < 0 || p.winsB < 0 || p.draws < 0 || (p.isBye() && !p.done)) {
                return false;
            }
            if (!p.isBye() && !met.add(Math.min(p.a, p.b) + "-" + Math.max(p.a, p.b))) {
                return false;
            }
        }
        return met.size() == n * (n - 1) / 2;
    }

    /** @return the pairings in schedule order (read only) */
    public List<Pairing> getPairings() {
        return Collections.unmodifiableList(pairings);
    }
}
