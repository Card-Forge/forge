package forge.gamemodes.limited;

import forge.game.GameView;
import forge.gamemodes.gauntlet.GauntletRun;
import forge.gui.interfaces.IButton;
import forge.gui.interfaces.IWinLoseView;
import forge.player.GamePlayerUtil;
import forge.util.Localizer;

public abstract class LimitedWinLoseController {
    private final Localizer localizer = Localizer.getInstance();
    private final IWinLoseView<? extends IButton> view;
    private final GameView lastGame;
    private final boolean wonMatch;
    private final GauntletRun run = GauntletRun.current();
    private boolean nextRound = false;

    public LimitedWinLoseController(IWinLoseView<? extends IButton> view0, final GameView game0) {
        view = view0;
        lastGame = game0;
        wonMatch = lastGame.isMatchWonBy(GamePlayerUtil.getGuiPlayer());
    }

    public void showOutcome() {
        //TODO: do per-game actions like ante here...

        resetView();
        nextRound = false;

        run.recordGame();
        final int round = run.opponent() + 1;
        final int rounds = run.view().rounds();

        view.getBtnRestart().setText(localizer.getMessage("btnRestartRound"));

        showOutcome(() -> {
            if (!lastGame.isMatchOver()) {
                showTournamentInfo(localizer.getMessage("btnTournamentInfo"));
                return;
            }

            if (wonMatch) {
                // The win is already recorded
                view.getBtnRestart().setVisible(false);
                if (round < rounds) {
                    view.getBtnContinue().setText(localizer.getMessage("btnNextRound") + " (" + (round + 1) + "/" + rounds + ")");
                    nextRound = true;
                    view.getBtnContinue().setEnabled(true);
                    showTournamentInfo(localizer.getMessage("btnWonRound") + round + "/" + rounds);
                } else {
                    showTournamentInfo(localizer.getMessage("btnWonTournament"));
                }
            } else {
                view.getBtnContinue().setVisible(false);
                // A gauntlet started on web can end at a loss
                view.getBtnRestart().setVisible(!run.view().over());
                showTournamentInfo(localizer.getMessage("btnLoseRound") + round + "/" + rounds);
            }
        });
    }

    public final boolean actionOnContinue() {
        resetView();
        if (nextRound) {
            view.hide();
            saveOptions();
            run.nextRound();
            return true;
        }
        return false;
    }

    /** Returns false if the match is not over, so it only has to start again. */
    public final boolean actionOnRestart() {
        resetView();
        if (lastGame.isMatchOver()) {
            view.hide();
            saveOptions();
            run.nextRound();
            return true;
        }
        return false;
    }

    public final void actionOnQuit() {
        resetView();
        run.leave();
    }

    /**
     * <p>
     * Shows some tournament info in the custom panel.
     * </p>
     * @param String - the title to be displayed
     */
    private void showTournamentInfo(final String newTitle) {
        showMessage("Round: " + (run.opponent() + 1) + "/" + run.view().rounds(), newTitle);
    }

    /**
     * <p>
     * ResetView
     * </p>
     * Restore the default texts to the win/lose panel buttons.
     * 
     */
    private void resetView() {
        view.getBtnQuit().setText(localizer.getMessage("btnQuit"));
        view.getBtnContinue().setText(localizer.getMessage("btnContinue"));
        view.getBtnRestart().setText(localizer.getMessage("btnRestart"));
    }

    protected abstract void showOutcome(Runnable runnable);
    protected abstract void showMessage(String message, String title);
    protected abstract void saveOptions();
}
