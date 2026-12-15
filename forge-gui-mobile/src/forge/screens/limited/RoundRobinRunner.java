package forge.screens.limited;

import forge.Forge;
import forge.deck.Deck;
import forge.game.GameType;
import forge.gamemodes.limited.LimitedMatch;
import forge.gui.FThreads;
import forge.model.FModel;
import forge.screens.LoadingOverlay;
import forge.toolbox.FOptionPane;

/**
 * Runs the rounds of a draft or sealed round robin on mobile: simulates the AI matches in a background thread behind
 * a loading overlay that shows their progress, then starts the human's next match.
 */
public final class RoundRobinRunner {
    private RoundRobinRunner() { }

    /**
     * Asks how to start the round robin of {@code humanDeck} if it has a saved one, then begins it and claims it for a
     * run, which {@link #runPrepared(LimitedMatch)} must then carry out. Call it from a background thread, as it waits
     * for the answers to dialogs.
     *
     * @return the event's {@link LimitedMatch}, or null when cancelled, already running or the deck has no opponents
     */
    public static LimitedMatch prepare(final GameType gameType, final Deck humanDeck) {
        final LimitedMatch limitedMatch = FModel.getLimitedMatch();
        if (!limitedMatch.tryBeginRoundRobinRun()) {
            return null; // a round is being simulated already
        }
        boolean prepared = false;
        try {
            final Boolean resume = limitedMatch.askRoundRobinStart(gameType, humanDeck);
            if (resume == null) {
                return null;
            }
            if (limitedMatch.beginRoundRobin(gameType, humanDeck, resume) == null) {
                FThreads.invokeInEdtLater(() -> FOptionPane.showErrorDialog(
                        Forge.getLocalizer().getMessage("lblRoundRobinNoOpponents"), Forge.getLocalizer().getMessage("lblRoundRobin")));
                return null;
            }
            prepared = true;
            return limitedMatch;
        } finally {
            if (!prepared) {
                limitedMatch.endRoundRobinRun();
            }
        }
    }

    /** Carries out the run claimed by {@link #prepare(GameType, Deck)}. Call it from the GUI thread. */
    public static void runPrepared(final LimitedMatch limitedMatch) {
        runClaimed(limitedMatch);
    }

    /** Simulates the AI matches before the human's next match, then starts that match. Call it from the GUI thread. */
    public static void runRound(final LimitedMatch limitedMatch) {
        if (limitedMatch.tryBeginRoundRobinRun()) {
            runClaimed(limitedMatch);
        }
    }

    private static void runClaimed(final LimitedMatch limitedMatch) {
        LoadingOverlay.runBackgroundTask(Forge.getLocalizer().getMessage("lblRoundRobinStarting"), true, loader -> {
            try {
                limitedMatch.simulateRoundRobinAiMatches(loader::setCaption);
            } catch (final Throwable e) { // whatever happens, the overlay must go and the round go on
                e.printStackTrace();
            } finally {
                FThreads.invokeInEdtLater(() -> LoadingOverlay.show(Forge.getLocalizer().getMessage("lblLoadingNewGame"), true,
                        () -> finishRound(limitedMatch)));
            }
        });
    }

    private static void finishRound(final LimitedMatch limitedMatch) {
        boolean hosted = false;
        try {
            hosted = limitedMatch.hostRoundRobinMatch();
        } catch (final Throwable e) {
            e.printStackTrace();
        } finally {
            limitedMatch.endRoundRobinRun();
        }
        if (!hosted && limitedMatch.getRoundRobin() != null) {
            FThreads.invokeInBackgroundThread(() -> LimitedMatch.showRoundRobinStandings(limitedMatch.getRoundRobin()));
        }
    }
}
