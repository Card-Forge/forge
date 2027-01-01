package forge.gamemodes.gauntlet;

import java.util.ArrayList;
import java.util.List;

import forge.game.GameView;
import forge.gamemodes.tournament.TournamentView;
import forge.gui.interfaces.IButton;
import forge.gui.interfaces.IWinLoseView;
import forge.localinstance.skin.FSkinProp;
import forge.player.GamePlayerUtil;
import forge.util.Localizer;

public abstract class GauntletWinLoseController {
    private final Localizer localizer = Localizer.getInstance();

    private final IWinLoseView<? extends IButton> view;
    private final GameView lastGame;
    private final GauntletRun run = GauntletRun.current();

    public GauntletWinLoseController(IWinLoseView<? extends IButton> view0, final GameView game0) {
        view = view0;
        lastGame = game0;
    }

    public void showOutcome() {
        run.recordGame();
        final TournamentView gauntlet = run.view();
        final int len = gauntlet.schedule().size();
        final int num = run.opponent();
        final List<String> lstEventNames = new ArrayList<>();
        final List<String> lstEventRecords = new ArrayList<>();
        for (int i = 0; i < len; i++) {
            lstEventNames.add(run.gauntlet().getRun().deck(i + 1).getName());
            lstEventRecords.add(gauntlet.schedule().get(i).stream().filter(m -> m.players().size() == 2 && m.players().contains(0)).findFirst()
                    .map(m -> m.games().get(m.players().indexOf(0)) + " - " + m.games().get(1 - m.players().indexOf(0))).orElse(""));
        }
        FSkinProp icon = null;
        String message1 = null;
        String message2 = null;

        // No restarts.
        view.getBtnRestart().setVisible(false);

        // Match won't be saved until it is over. This opens up a cheat
        // or failsafe mechanism (depending on your perspective) in which
        // the player can restart Forge to replay a match.
        // Pretty sure this can't be fixed until in-game states can be
        // saved. Doublestrike 07-10-12
        final boolean isMatchOver = lastGame.isMatchOver();
        if (isMatchOver) {
            // Win match case
            if (lastGame.isMatchWonBy(GamePlayerUtil.getGuiPlayer())) {
                if (num + 1 == len) {
                    icon = FSkinProp.ICO_QUEST_COIN;
                    message1 = localizer.getMessage("lblCongratulations");
                    message2 = localizer.getMessage("lblGauntletTournament");

                    view.getBtnContinue().setVisible(false);
                    view.getBtnQuit().setText(localizer.getMessage("lblOK"));
                }
                else {
                    view.getBtnContinue().setText(localizer.getMessage("btnNextRound") + " (" + (num + 2)
                            + "/" + len + ")");
                    view.getBtnContinue().setVisible(true);
                    view.getBtnContinue().setEnabled(true);
                    view.getBtnQuit().setText(localizer.getMessage("btnSaveQuit"));
                }
            }
            // Lose match case; stop gauntlet.
            else {
                icon = FSkinProp.ICO_QUEST_HEART;
                message1 = localizer.getMessage("lblDefeated");
                message2 = localizer.getMessage("lblFailedGauntlet");

                view.getBtnContinue().setVisible(false);
            }
        }

        showOutcome(isMatchOver, message1, message2, icon, lstEventNames, lstEventRecords, len, num);
    }

    public final boolean actionOnContinue() {
        if (lastGame.isMatchOver()) {
            view.hide();
            saveOptions();
            run.nextRound();
            return true;
        }
        return false;
    }

    public final void actionOnQuit() {
        run.leave();
    }

    protected abstract void showOutcome(boolean isMatchOver, String message1, String message2, FSkinProp icon, List<String> lstEventNames, List<String> lstEventRecords, int len, int num);
    protected abstract void saveOptions();
}
