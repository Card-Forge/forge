package forge.gamemodes.gauntlet;

import forge.game.GameView;
import forge.gamemodes.match.HostedMatch;
import forge.gamemodes.tournament.TournamentField;
import forge.gamemodes.tournament.TournamentRunner;
import forge.gamemodes.tournament.TournamentView;
import forge.gamemodes.tournament.system.TournamentPairing;
import forge.gui.FThreads;
import forge.gui.GuiBase;
import forge.gui.util.SOptionPane;
import forge.player.GamePlayerUtil;
import forge.util.IHasForgeLog;
import forge.util.Localizer;

/** Plays a gauntlet's matches on screen, one gauntlet at a time. */
public final class GauntletRun implements TournamentRunner.Host, IHasForgeLog {
    /** What holds a run and its save. */
    public interface Kept {
        TournamentField getRun();
        /** Puts any deck the player changed since the last match into the run. */
        default void updateDeck() { }
        void save();
        /** Does what follows the end of a run, if it is over. Returns true if that deleted it. */
        boolean settle();
    }

    /** The gauntlet whose match is on screen, or null. */
    private static GauntletRun current;

    private final Kept gauntlet;
    private final TournamentRunner runner;
    private HostedMatch match;

    private GauntletRun(final Kept gauntlet) {
        this.gauntlet = gauntlet;
        runner = new TournamentRunner(gauntlet.getRun(), this);
    }

    public static GauntletRun current() {
        return current;
    }

    /** Whether the game is a round of the gauntlet on screen. */
    public static boolean isRound(final GameView game) {
        return current != null && current.match != null && current.match.getGameView() == game;
    }

    /** Whether no gauntlet match is being played. Tells the player if one is. */
    public static boolean canStart() {
        // Desktop can close the match's tab from the result screen without its Quit button
        if (current != null && current.match != null && (current.match.getGame() == null || current.match.getGame().isGameOver())) {
            current.leave();
        }
        if (current != null) {
            tell("lblAlreadyMatchPleaseWait");
        }
        return current == null;
    }

    /** Whether the gauntlet with this name is being played, so it cannot be changed. Tells the player if it is. */
    public static boolean isPlaying(final String name) {
        if (current == null || !(current.gauntlet instanceof Gauntlet g) || !g.getName().equalsIgnoreCase(name)) {
            return false;
        }
        // Unlike a start, a rename or delete must not forfeit a match that is between games
        if (current.match != null && current.match.isMatchOver()) {
            current.leave();
            return false;
        }
        tell("lblAlreadyMatchPleaseWait");
        return true;
    }

    public static void tell(final String messageKey) {
        final Runnable tell = () -> SOptionPane.showErrorDialog(Localizer.getInstance().getMessage(messageKey));
        // Mobile dialogs wait for an answer, which the GUI thread has to draw
        if (GuiBase.getInterface().isLibgdxPort()) {
            FThreads.invokeInBackgroundThread(tell);
        } else {
            tell.run();
        }
    }

    /** Opens the player's next match in a gauntlet they have started. */
    public static void start(final Kept gauntlet) {
        if (canStart()) {
            current = new GauntletRun(gauntlet);
            current.runner.ready(0);
        }
    }

    public TournamentField field() {
        return runner.field();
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

    /** Closes a match that is over and opens the next one, which is the same again after a loss that is replayed. */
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
        // The match gave the player the deck's sleeve, and other modes do not reset it
        GamePlayerUtil.getGuiPlayer().setSleeveArtKey("");
        gauntlet.settle();
    }

    @Override
    public void open(final TournamentPairing pairing) {
        FThreads.invokeInEdtLater(() -> {
            try {
                gauntlet.updateDeck();
                match = runner.hostMatch(pairing);
            } catch (final RuntimeException ex) {
                guiLog.error(ex, "A gauntlet match could not be opened");
                runner.failedToOpen(pairing);
                match = null;
            }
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
