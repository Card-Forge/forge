package forge.screens.home.gauntlet;

import java.awt.event.ActionListener;

import javax.swing.SwingUtilities;

import forge.game.player.RegisteredPlayer;
import forge.gamemodes.gauntlet.Gauntlet;
import forge.gamemodes.gauntlet.GauntletIO;
import forge.gamemodes.gauntlet.GauntletRun;
import forge.gui.SOverlayUtils;
import forge.gui.framework.ICDoc;

/**
 * Controls the "gauntlet contests" submenu in the home UI.
 *
 * <br><br><i>(C at beginning of class name denotes a control class.)</i>
 *
 */

public enum CSubmenuGauntletContests implements ICDoc {
    /** */
    SINGLETON_INSTANCE;

    private final VSubmenuGauntletContests view = VSubmenuGauntletContests.SINGLETON_INSTANCE;

    private final ActionListener actStartGame = arg0 -> startGame();

    /* (non-Javadoc)
     * @see forge.gui.home.ICSubmenu#initialize()
     */
    @Override
    public void update() {
        SwingUtilities.invokeLater(() -> view.getBtnStart().requestFocusInWindow());
    }

    @Override
    public void register() {
    }

    /* (non-Javadoc)
     * @see forge.gui.home.ICSubmenu#initialize()
     */
    @Override
    public void initialize() {
        view.getBtnStart().addActionListener(actStartGame);

        view.getLstDecks().initialize();
        updateData();

        view.getGauntletLister().setSelectedIndex(0);
    }

    private void updateData() {
        view.getGauntletLister().setGauntlets(GauntletIO.contests());
        view.getGauntletLister().setSelectedIndex(0);
    }

    /** */
    private void startGame() {
        final Gauntlet contest = view.getGauntletLister().getSelectedGauntlet();
        final RegisteredPlayer player = view.getLstDecks().getPlayer();
        if (contest == null || player == null || !GauntletRun.canStart()) {
            return;
        }

        SwingUtilities.invokeLater(() -> {
            SOverlayUtils.startGameOverlay();
            SOverlayUtils.showOverlay();
        });

        GauntletRun.start(GauntletIO.create(GauntletIO.freeName(contest.getName()), contest.getDecks(), contest.isCommander(), player.getDeck()));

        SwingUtilities.invokeLater(SOverlayUtils::hideOverlay);
    }

}
