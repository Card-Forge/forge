package forge.gamemodes.tournament;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.IntConsumer;

import forge.game.Game;
import forge.game.GameEndReason;
import forge.game.Match;

/** Plays a match between AI players with no one watching, as the command-line simulation does. */
final class TournamentSimulation {
    private static final int STOP_WAIT_SECONDS = 10;
    private static final int PROGRESS_MILLIS = 500;

    private TournamentSimulation() {
    }

    /**
     * Plays games until the match is over. gameEnded runs after each. turn is told the turn the game being played has reached, every
     * half second. A game that runs past the rules' time limit is a draw, and a match that keeps drawing stops after twice its
     * length, so it can end undecided. Interrupting the calling thread ends the game being played and throws.
     */
    static void play(final Match match, final Runnable gameEnded, final IntConsumer turn) throws InterruptedException {
        for (int i = 0; !match.isMatchOver() && i < 2 * match.getRules().getGamesPerMatch(); i++) {
            // Flat Monte Carlo is left off, as in the command-line simulation, so a round of matches does not take too long
            final Game game = match.createGame();
            game.setNoGUIUser();
            play(match, game, turn);
            gameEnded.run();
        }
    }

    private static void play(final Match match, final Game game, final IntConsumer turn) throws InterruptedException {
        final FutureTask<Void> playing = new FutureTask<>(() -> match.startGame(game), null);
        final Thread thread = new Thread(playing, "Tournament simulation");
        thread.setDaemon(true);
        thread.start();
        final long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(match.getRules().getSimTimeout());
        try {
            while (System.nanoTime() - until < 0) {
                try {
                    playing.get(PROGRESS_MILLIS, TimeUnit.MILLISECONDS);
                    return;
                } catch (final TimeoutException ex) {
                    turn.accept(game.getPhaseHandler().getTurn());
                }
            }
        } catch (final ExecutionException ex) {
            throw new IllegalStateException(ex.getCause());
        } catch (final InterruptedException ex) {
            end(game, thread);
            throw ex;
        }
        end(game, thread);
    }

    /** Ends a game as a draw. A game stuck where it never looks at that is left to its daemon thread, so the match is not held up. */
    private static void end(final Game game, final Thread thread) throws InterruptedException {
        game.setGameOver(GameEndReason.Draw);
        thread.interrupt();
        thread.join(TimeUnit.SECONDS.toMillis(STOP_WAIT_SECONDS));
    }
}
