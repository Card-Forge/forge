package forge.gamemodes.tournament;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadFactory;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import forge.game.Match;
import forge.game.player.RegisteredPlayer;
import forge.gamemodes.match.HostedMatch;
import forge.gamemodes.tournament.Tournament.Decided;
import forge.gamemodes.tournament.TournamentView.MatchState;
import forge.gamemodes.tournament.system.TournamentPairing;
import forge.gui.GuiBase;
import forge.player.GamePlayerUtil;
import forge.util.IHasForgeLog;

/**
 * Runs a tournament's matches one at a time and records their results. A human's match runs once every human in it is ready, and
 * an AI match once it is asked for. It simulates AI matches itself, and has its host open any other match on screen.
 * Only the tournament's results are saved, so a match that was running or in line waits again after a reload.
 */
public final class TournamentRunner implements IHasForgeLog {
    /** What a GUI does for the runner. Any thread may call it, never while holding the runner's lock. */
    public interface Host {
        /** Opens a match on screen: a human's, or an AI match to watch. The runner starts no other until told the player left it or it failed. */
        void open(TournamentPairing pairing);
        /** Saves the tournament, which has a new result. */
        void save();
        /** Shows the tournament's new view. */
        void changed();
    }

    /** The match running. One on screen stays until the player leaves it, even once it is decided. */
    private final class Running {
        private final TournamentPairing pairing;
        /** The thread simulating the match, or null if it is on screen. */
        private final Thread simulation;
        /** Whether the simulation is being stopped for a human's match. */
        private boolean yielding;
        private int game = 1;
        private int turn;
        private List<Integer> score = Arrays.asList(0, 0);

        private Running(final TournamentPairing pairing, final boolean onScreen) {
            this.pairing = pairing;
            simulation = onScreen ? null : threads.newThread(() -> simulate(pairing));
        }
    }

    private final Tournament tournament;
    private final TournamentField field;
    private final Host host;
    private final ThreadFactory threads;
    /** The match each ready human is ready for. */
    private final Map<Integer, TournamentPairing> ready = new HashMap<>();
    /** The AI matches asked for, in the order asked. The value is true for one to be watched. */
    private final Map<TournamentPairing, Boolean> queued = new LinkedHashMap<>();
    /** AI matches whose simulation was stopped so a human's match could start. */
    private final Set<TournamentPairing> stopped = new HashSet<>();
    private Running current;
    private boolean closed;

    public TournamentRunner(final TournamentField field, final Host host) {
        this(field, host, task -> {
            final Thread thread = new Thread(task, "Tournament runner");
            thread.setDaemon(true);
            return thread;
        });
    }

    /** threads gives each simulation its thread, so a test can leave one unplayed. */
    TournamentRunner(final TournamentField field, final Host host, final ThreadFactory threads) {
        tournament = field.tournament();
        this.field = field;
        this.host = host;
        this.threads = threads;
    }

    /**
     * Starts no more matches, and waits until a game being simulated has ended and its result is saved. A Host method must not call
     * it, nor a caller holding a lock that the Host methods need.
     */
    public void close() throws InterruptedException {
        final Thread simulation;
        synchronized (this) {
            closed = true;
            simulation = current == null ? null : current.simulation;
            if (simulation != null) {
                simulation.interrupt();
            }
        }
        if (simulation != null) {
            simulation.join();
        }
    }

    public synchronized boolean isClosed() {
        return closed;
    }

    public Tournament tournament() {
        return tournament;
    }

    public TournamentField field() {
        return field;
    }

    /** Readies a human entrant for the match they have still to play this round, if any. It does not wait for a simulation. */
    public void ready(final int entrant) {
        synchronized (this) {
            final TournamentPairing pairing = tournament.pairingOf(entrant);
            if (pairing == null) {
                return;
            }
            ready.put(entrant, pairing);
            if (simulating() && humansReady(pairing)) {
                current.yielding = true;
                current.simulation.interrupt();
            }
        }
        advance();
    }

    /** Puts a waiting AI match in line, to be watched on screen or simulated. */
    public void queue(final TournamentPairing pairing, final boolean watch) {
        synchronized (this) {
            if (tournament.hasHuman(pairing) || !waiting().contains(pairing)) {
                return;
            }
            queued.put(pairing, watch);
            stopped.remove(pairing);
        }
        advance();
    }

    /** Puts every waiting AI match of the round in line. One already asked for keeps its place. */
    public void queueRound(final boolean watch) {
        synchronized (this) {
            waitingAi().forEach(p -> {
                queued.putIfAbsent(p, watch);
                stopped.remove(p);
            });
        }
        advance();
    }

    /** Takes an AI match out of the line, or stops its simulation. Its games are forgotten. */
    public void stop(final TournamentPairing pairing) {
        synchronized (this) {
            queued.remove(pairing);
            if (simulating() && current.pairing == pairing) {
                current.yielding = false;
                current.simulation.interrupt();
            }
        }
        tellHost(host::changed);
    }

    /** Gives each waiting AI match of the round a weighted result. One being played is left to finish. */
    public void finishWeighted() {
        synchronized (this) {
            queued.clear();
            waitingAi().forEach(p -> tournament.reportWeighted(p, field::strength));
        }
        tellHost(host::save);
        tellHost(host::changed);
    }

    /** Takes the score of a match after each of its games, and the result once it is over. Calling it again for the same game changes nothing. */
    public void gameEnded(final TournamentPairing pairing, final Match match) {
        final boolean over = match.isMatchOver();
        synchronized (this) {
            if (!live(pairing)) {
                return;
            }
            current.game = match.getOutcomes().size() + 1;
            current.turn = 0;
            // TournamentField.players numbers the teams in the pairing's order
            current.score = Arrays.asList(match.getGamesWonByTeam(0), match.getGamesWonByTeam(1));
            if (over) {
                reportLeader(tournament.hasHuman(pairing) ? Decided.PLAYED : Decided.SIMULATED);
            }
        }
        if (over) {
            tellHost(host::save);
        }
        tellHost(host::changed);
    }

    /**
     * The entrant's player left the match on screen. If it is not decided they lose it, or an AI match they watched waits again.
     * A player can leave before the host hears that the last game ended, so the host calls gameEnded first.
     */
    public void left(final TournamentPairing pairing, final int entrant) {
        final boolean forfeited;
        synchronized (this) {
            if (onScreen() != pairing) {
                return;
            }
            final int place = Tournament.entrants(pairing).indexOf(entrant);
            forfeited = live(pairing) && place >= 0;
            if (forfeited) {
                tournament.forfeit(pairing, place, current.score);
            }
            release();
        }
        if (forfeited) {
            tellHost(host::save);
        }
        advance();
    }

    /** A match could not be opened. It waits again, and its humans are no longer ready. */
    public void failedToOpen(final TournamentPairing pairing) {
        synchronized (this) {
            if (onScreen() != pairing) {
                return;
            }
            ready.keySet().removeAll(Tournament.entrants(pairing));
            release();
        }
        advance();
    }

    /**
     * Opens a match on this computer's own GUI, with the local player as entrant 0. Call it on the GUI thread. Returns null if the match
     * could not be opened.
     */
    public HostedMatch hostMatch(final TournamentPairing pairing) {
        try {
            final List<RegisteredPlayer> players = field.players(pairing, entrant -> entrant == 0 ? GamePlayerUtil.getGuiPlayer()
                    : GamePlayerUtil.createAiPlayer(field.player(entrant), null));
            final RegisteredPlayer human = tournament.hasHuman(pairing) ? players.get(Tournament.entrants(pairing).indexOf(0)) : null;

            final HostedMatch match = GuiBase.getInterface().hostMatch();
            match.setEndGameHook(() -> gameEnded(pairing, match.getMatch()));
            match.setOnMatchOver(() -> {
                // The player can leave the result screen before the end-game hook runs
                gameEnded(pairing, match.getMatch());
                if (tournament.undecided().contains(pairing)) {
                    // A player who leaves a match early is probably not interested in watching more
                    tournament.undecided().stream().filter(p -> p != pairing).forEach(this::stop);
                }
                left(pairing, 0);
            });
            match.startMatch(field.rules(), null, players, human, GuiBase.getInterface().getNewGuiGame());
            return match;
        } catch (final RuntimeException ex) {
            guiLog.error(ex, "A tournament match could not be opened");
            failedToOpen(pairing);
            return null;
        }
    }

    /** The match on screen, or null. */
    public synchronized TournamentPairing onScreen() {
        return current == null || simulating() ? null : current.pairing;
    }

    public synchronized TournamentView view() {
        final List<TournamentPairing> line = line();
        return tournament.view(p -> row(p, line));
    }

    private TournamentView.Match row(final TournamentPairing p, final List<TournamentPairing> line) {
        if (running(p)) {
            return new TournamentView.Match(p.getRound(), Tournament.entrants(p), current.score, -1,
                    simulating() ? MatchState.SIMULATING : MatchState.PLAYING, null, current.game, current.turn, 0);
        }
        final int place = line.indexOf(p) + 1;
        final MatchState state = humansReady(p) ? MatchState.NEXT : place > 0 ? MatchState.QUEUED
                : stopped.contains(p) ? MatchState.STOPPED : MatchState.WAITING;
        return Tournament.undecidedMatch(p, state, place);
    }

    private boolean humansReady(final TournamentPairing pairing) {
        return tournament.hasHuman(pairing)
                && Tournament.entrants(pairing).stream().filter(tournament::isHuman).allMatch(e -> ready.get(e) == pairing);
    }

    private List<TournamentPairing> waiting() {
        return tournament.undecided().stream().filter(p -> !running(p)).collect(Collectors.toList());
    }

    private List<TournamentPairing> waitingAi() {
        return waiting().stream().filter(p -> !tournament.hasHuman(p)).collect(Collectors.toList());
    }

    /** The AI matches asked for that have still to be played, in order. */
    private List<TournamentPairing> line() {
        final List<TournamentPairing> line = new ArrayList<>(queued.keySet());
        line.retainAll(waiting());
        return line;
    }

    private boolean running(final TournamentPairing pairing) {
        return current != null && current.pairing == pairing;
    }

    private boolean simulating() {
        return current != null && current.simulation != null;
    }

    /** Whether the match is running and has no result yet. */
    private boolean live(final TournamentPairing pairing) {
        return running(pairing) && tournament.undecided().contains(pairing);
    }

    /** Gives the running match to the side with more wins. */
    private void reportLeader(final Decided how) {
        tournament.report(current.pairing, current.score.get(0) > current.score.get(1) ? 0 : 1, current.score, how);
    }

    /** The next match to run: a human's once they are ready, otherwise the first in line. */
    private TournamentPairing next() {
        return Stream.concat(waiting().stream().filter(this::humansReady), line().stream()).findFirst().orElse(null);
    }

    /** Starts the next match if none is running and one can run, and has the host show the tournament. */
    void advance() {
        TournamentPairing toOpen = null;
        synchronized (this) {
            final TournamentPairing next = closed || current != null ? null : next();
            if (next != null) {
                current = new Running(next, tournament.hasHuman(next) || queued.get(next));
                if (simulating()) {
                    current.simulation.start();
                } else {
                    toOpen = next;
                }
            }
        }
        tellHost(host::changed);
        if (toOpen != null) {
            try {
                host.open(toOpen);
            } catch (final RuntimeException ex) {
                guiLog.error(ex, "A tournament match could not be opened");
                failedToOpen(toOpen);
            }
        }
    }

    /** Ends the running match's turn. If it has no result it waits again, out of the line. */
    synchronized void release() {
        if (current.yielding) {
            stopped.add(current.pairing);
        }
        queued.remove(current.pairing);
        current = null;
    }

    /** A host that fails to save or draw must not stop the matches. */
    private void tellHost(final Runnable notice) {
        try {
            notice.run();
        } catch (final RuntimeException ex) {
            guiLog.error(ex, "A tournament could not be saved or shown");
        }
    }

    /** Simulates a match. One that fails or runs out of games goes to the side ahead, or gets a weighted result if they are level. */
    private void simulate(final TournamentPairing pairing) {
        try {
            final Match match = new Match(field.rules(), field.players(pairing,
                    seat -> GamePlayerUtil.createAiPlayer(field.player(seat), null)), "Tournament simulation");
            TournamentSimulation.play(match, () -> gameEnded(pairing, match), turn -> {
                synchronized (this) {
                    current.turn = turn;
                }
                tellHost(host::changed);
            });
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (final RuntimeException ex) {
            guiLog.error(ex, "A simulated tournament match failed");
        }
        final boolean undecided;
        synchronized (this) {
            undecided = !Thread.currentThread().isInterrupted() && live(pairing);
            if (undecided && !current.score.get(0).equals(current.score.get(1))) {
                reportLeader(Decided.SIMULATED);
            } else if (undecided) {
                tournament.reportWeighted(pairing, field::strength);
            }
        }
        if (undecided) {
            tellHost(host::save);
        }
        synchronized (this) {
            // A stop that came as the match ended must not reach the next one's opening
            Thread.interrupted();
            release();
        }
        advance();
    }
}
