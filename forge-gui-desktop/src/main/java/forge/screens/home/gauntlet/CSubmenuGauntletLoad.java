package forge.screens.home.gauntlet;

import java.awt.event.ActionListener;

import javax.swing.JButton;
import javax.swing.SwingUtilities;

import forge.deck.Deck;
import forge.deck.DeckType;
import forge.deckchooser.FDeckChooser;
import forge.gamemodes.gauntlet.Gauntlet;
import forge.gamemodes.gauntlet.GauntletIO;
import forge.gamemodes.gauntlet.GauntletRun;
import forge.gui.SOverlayUtils;
import forge.gui.UiCommand;
import forge.gui.framework.ICDoc;
import forge.player.GamePlayerUtil;

/**
 * Controls the "quick gauntlet" submenu in the home UI.
 *
 * <br><br><i>(C at beginning of class name denotes a control class.)</i>
 *
 */
public enum CSubmenuGauntletLoad implements ICDoc {
    SINGLETON_INSTANCE;

    private final ActionListener actStartGame = arg0 -> startGame();

    private final VSubmenuGauntletLoad view = VSubmenuGauntletLoad.SINGLETON_INSTANCE;

    /* (non-Javadoc)
     * @see forge.gui.home.ICSubmenu#initialize()
     */
    @Override
    public void update() {
        updateData();
        enableStartButton();

        view.getGauntletLister().setSelectedIndex(0);

        SwingUtilities.invokeLater(() -> {
            final JButton btnStart = view.getBtnStart();
            if (btnStart.isEnabled()) {
                view.getBtnStart().requestFocusInWindow();
            }
        });
    }

    @Override
    public void register() {
    }

    /* (non-Javadoc)
     * @see forge.gui.home.ICSubmenu#initialize()
     */
    @SuppressWarnings("serial")
    @Override
    public void initialize() {
        view.getBtnStart().addActionListener(actStartGame);

        view.getGauntletLister().setCmdDelete((UiCommand) this::enableStartButton);
        view.getGauntletLister().setCmdSelect((UiCommand) this::enableStartButton);
        view.getGauntletLister().setCmdActivate((UiCommand) this::startGame);
    }

    private void updateData() {
        view.getGauntletLister().setGauntlets(GauntletIO.list());
    }

    private void enableStartButton() {
        if (view.getGauntletLister().getSelectedGauntlet() == null) {
            view.getBtnStart().setEnabled(false);
        }
        else {
            view.getBtnStart().setEnabled(true);
        }
    }

    private void startGame() {
        final Gauntlet selected = view.getGauntletLister().getSelectedGauntlet();
        if (selected == null || !GauntletRun.canStart()) { return; }

        // Leaving the last match can have changed the run
        final Gauntlet gauntlet = GauntletIO.read(selected.getFolder());
        if (gauntlet == null) {
            updateData();
            enableStartButton();
            return;
        }
        if (gauntlet.getRun() == null) {
            //give user a chance to select a deck if none saved with gauntlet
            final Deck userDeck = FDeckChooser.promptForDeck(null, "Select a deck to play for this gauntlet", gauntlet.isCommander()
                    ? DeckType.COMMANDER_DECK : DeckType.CUSTOM_DECK, false);
            if (userDeck == null) { return; } //prevent crash if user doesn't select a deck
            gauntlet.newRun(userDeck, GamePlayerUtil.getGuiPlayer().getIdentity(), 0);
            updateData();
        }

        // Start game
        SwingUtilities.invokeLater(() -> {
            SOverlayUtils.startGameOverlay();
            SOverlayUtils.showOverlay();
        });

        GauntletRun.start(gauntlet);

        SwingUtilities.invokeLater(SOverlayUtils::hideOverlay);
    }

}
