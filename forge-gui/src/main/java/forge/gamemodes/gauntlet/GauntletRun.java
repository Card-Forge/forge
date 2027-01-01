package forge.gamemodes.gauntlet;

import forge.gamemodes.match.HostedMatch;
import forge.gamemodes.tournament.TournamentRunner;
import forge.gamemodes.tournament.TournamentView;
import forge.gamemodes.tournament.system.TournamentPairing;
import forge.gui.FThreads;
import forge.gui.GuiBase;
import forge.gui.util.SOptionPane;
import forge.util.Localizer;

/** Plays a gauntlet's matches on screen, one gauntlet at a time. */
public final class GauntletRun implements TournamentRunner.Host {
    /** The gauntlet whose match is on screen, or null. */
    private static GauntletRun current;

    private final Gauntlet gauntlet;
    private final TournamentRunner runner;
    private HostedMatch match;

    private GauntletRun(final Gauntlet gauntlet) {
        this.gauntlet = gauntlet;
        runner = new TournamentRunner(gauntlet.getRun(), this);
    }

    public static GauntletRun current() {
        return current;
    }

    /** Whether no gauntlet match is being played. Tells the player if one is. */
    public static boolean canStart() {
        // Desktop can close the match's tab from the result screen without its Quit button
        if (current != null && current.match != null && (current.match.getGame() == null || current.match.getGame().isGameOver())) {
            current.leave();
        }
        if (current != null) {
            tellPlaying();
        }
        return current == null;
    }

    /** Whether the gauntlet with this name is being played, so it cannot be changed. Tells the player if it is. */
    public static boolean isPlaying(final String name) {
        if (current == null || !current.gauntlet.getName().equalsIgnoreCase(name)) {
            return false;
        }
        if (current.match != null && current.match.isMatchOver()) {
            current.leave();
            return false;
        }
        tellPlaying();
        return true;
    }

    private static void tellPlaying() {
        final Runnable tell = () -> SOptionPane.showErrorDialog(Localizer.getInstance().getMessage("lblAlreadyMatchPleaseWait"));
        // Mobile dialogs wait for an answer, which the GUI thread has to draw
        if (GuiBase.getInterface().isLibgdxPort()) {
            FThreads.invokeInBackgroundThread(tell);
        } else {
            tell.run();
        }
    }

    /** Opens the player's next match in a gauntlet they have started. */
    public static void start(final Gauntlet gauntlet) {
        if (canStart()) {
            current = new GauntletRun(gauntlet);
            current.runner.ready(0);
        }
    }

    public Gauntlet gauntlet() {
        return gauntlet;
    }

    public TournamentView view() {
        return runner.view();
    }

    /** The place of the opponent on screen in the gauntlet, from 0. */
    public int opponent() {
        return runner.onScreen().getRound() - 1;
    }

    /** Takes the result of the game just played, which the result screen can show before the match reports it. */
    public void recordGame() {
        final TournamentPairing pairing = runner.onScreen();
        if (pairing != null && match != null) {
            runner.gameEnded(pairing, match.getMatch());
        }
    }

    /** Closes a match the player won and opens the next one. */
    public void nextRound() {
        if (current == this) {
            match.endCurrentGame();
            runner.left(runner.onScreen(), 0);
            runner.ready(0);
        }
    }

    /** The player left the match on screen. An undecided match is lost. */
    public void leave() {
        if (current != this) {
            return;
        }
        recordGame();
        final TournamentPairing pairing = runner.onScreen();
        if (pairing != null) {
            runner.left(pairing, 0);
        }
        current = null;
        gauntlet.settle();
    }

    @Override
    public void open(final TournamentPairing pairing) {
        FThreads.invokeInEdtLater(() -> {
            match = runner.hostMatch(pairing);
            if (match == null && current == this) {
                current = null;
            }
        });
    }

    @Override
    public void save() {
        gauntlet.save();
    }

    @Override
    public void changed() {
    }
}
