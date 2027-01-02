package forge.screens.home.gauntlet;

import java.awt.event.ActionListener;
import java.util.ArrayList;
import java.util.List;

import javax.swing.SwingUtilities;

import forge.deck.Deck;
import forge.deck.DeckType;
import forge.game.player.RegisteredPlayer;
import forge.gamemodes.gauntlet.GauntletIO;
import forge.gamemodes.gauntlet.GauntletRun;
import forge.gamemodes.gauntlet.GauntletUtil;
import forge.gui.SOverlayUtils;
import forge.gui.framework.ICDoc;

/**
 * Controls the "commander gauntlet" submenu in the home UI.
 *
 * <br><br><i>(C at beginning of class name denotes a control class.)</i>
 *
 */

public enum CSubmenuGauntletCommanderQuick implements ICDoc {
    /** */
    SINGLETON_INSTANCE;

    private final ActionListener actStartGame = arg0 -> startGame();

    private final VSubmenuGauntletCommanderQuick view = VSubmenuGauntletCommanderQuick.SINGLETON_INSTANCE;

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
        view.getLstDecks().initialize(DeckType.COMMANDER_DECK);
    }

    private void startGame() {
        final RegisteredPlayer player = view.getLstDecks().getPlayer();
        if (player == null) { // no deck selected
            return;
        }
        if (!GauntletRun.canStart()) {
            return;
        }

        // Start game overlay
        SwingUtilities.invokeLater(() -> {
            SOverlayUtils.startGameOverlay();
            SOverlayUtils.showOverlay();
        });

        final List<DeckType> allowedDeckTypes = new ArrayList<>();
        if (view.getBoxRandomCommanderDecks().isSelected()) { allowedDeckTypes.add(DeckType.RANDOM_COMMANDER_DECK); }
        if (view.getBoxPreconCommanderDecks().isSelected()) { allowedDeckTypes.add(DeckType.PRECON_COMMANDER_DECK); }
        if (view.getBoxCommanderDecks().isSelected()) { allowedDeckTypes.add(DeckType.COMMANDER_DECK); }

        final List<Deck> decks = GauntletUtil.commanderDecks(view.getSliOpponents().getValue(), allowedDeckTypes);
        GauntletRun.start(GauntletIO.create(GauntletIO.nextName(GauntletIO.PREFIX_COMMANDER), decks, true, player.getDeck()));

        SwingUtilities.invokeLater(SOverlayUtils::hideOverlay);
    }

}
