/** Forge: Play Magic: the Gathering.
 * Copyright (C) 2011  Forge Team
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package forge.screens.match.winlose;

import forge.game.GameView;
import forge.gamemodes.match.NextGameDecision;
import forge.screens.match.MatchController;
import forge.toolbox.FOptionPane;

/**
 * <p>
 * QuestDraftWinLose.
 * </p>
 * Processes win/lose presentation for Quest Draft events. This presentation is
 * displayed by WinLoseFrame. Components to be added to pnlCustom in
 * WinLoseFrame should use MigLayout.
 *
 */
public class QuestDraftWinLose extends ControlWinLose {
    private final transient ViewWinLose view;

    /**
     * Instantiates a new quest win lose handler.
     */
    public QuestDraftWinLose(final ViewWinLose view0, final GameView game0) {
        super(view0, game0);
        this.view = view0;
    }

    @Override
    public final void actionOnQuit() {
        MatchController.instance.getGameController().nextGameDecision(NextGameDecision.QUIT);
        super.actionOnQuit();
    }

    @Override
    public final void showRewards() {
        if (!MatchController.instance.hasLocalPlayers()) {
            return;
        }

        view.getBtnRestart().setEnabled(false);
        view.getBtnRestart().setVisible(false);

        final boolean isMatchOver = lastGame.isMatchOver();
        view.getBtnQuit().setEnabled(true);
        view.getBtnContinue().setEnabled(!isMatchOver);
        view.getBtnQuit().setText(isMatchOver ? "Continue Tournament" : "Forfeit Tournament");

        view.getBtnQuit().setCommand(e -> {
            if (isMatchOver) {
                actionOnQuit();
                return;
            }
            FOptionPane.showConfirmDialog("Quitting the match now will forfeit the tournament!\n\nReally quit?", "Really Quit Tournament?", false, quit -> {
                if (quit) {
                    actionOnQuit();
                }
            });
        });
    }
}
