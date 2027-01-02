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
package forge.screens.match;

import java.awt.event.ActionListener;

import com.google.common.collect.ImmutableList;

import forge.game.GameView;
import forge.localinstance.skin.FSkinProp;
import forge.toolbox.FOptionPane;
import forge.toolbox.FSkin;

/**
 * <p>
 * QuestWinLose.
 * </p>
 * Processes win/lose presentation for Quest events. This presentation is
 * displayed by WinLoseFrame. Components to be added to pnlCustom in
 * WinLoseFrame should use MigLayout.
 *
 */
public class QuestDraftWinLose extends ControlWinLose {
    private final transient ViewWinLose view;

    /**
     * Instantiates a new quest win lose handler.
     */
    public QuestDraftWinLose(final ViewWinLose view0, final GameView game0, final CMatchUI matchUI) {
        super(view0, game0, matchUI);
        this.view = view0;
    }

    /**
     * <p>
     * populateCustomPanel.
     * </p>
     * Checks conditions of win and fires various reward display methods
     * accordingly.
     *
     * @return true, if successful
     */
    @Override
    public final boolean populateCustomPanel() {
        if (!matchUI.hasLocalPlayers()) {
            // A watched match closes by itself, and the bracket shows its result
            matchUI.disableOverlay();
            return false;
        }

        view.getBtnRestart().setEnabled(false);
        view.getBtnRestart().setVisible(false);

        final boolean isMatchOver = lastGame.isMatchOver();
        view.getBtnQuit().setEnabled(true);
        view.getBtnContinue().setEnabled(!isMatchOver);
        view.getBtnQuit().setText(isMatchOver ? "Continue Tournament" : "Forfeit Tournament");
        for (final ActionListener listener : view.getBtnQuit().getActionListeners()) {
            view.getBtnQuit().removeActionListener(listener);
        }
        view.getBtnQuit().addActionListener(e -> {
            if (isMatchOver || FOptionPane.showOptionDialog("Quitting the match now will forfeit the tournament!\n\nReally quit?", "Really Quit Tournament?",
                    FSkin.getImage(FSkinProp.ICO_WARNING).scale(2), ImmutableList.of("Yes", "No"), 1) == 0) {
                actionOnQuit();
            }
        });

        return false; //We're not awarding anything, so never display the custom panel.
    }

}
