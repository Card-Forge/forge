package forge.screens.home.gauntlet;

import java.util.ArrayList;
import java.util.List;

import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;

import org.apache.commons.lang3.ArrayUtils;

import forge.deck.Deck;
import forge.gamemodes.gauntlet.Gauntlet;
import forge.gui.UiCommand;
import forge.gui.framework.ICDoc;

/**
 * Controls the "build gauntlet" submenu in the home UI.
 *
 * <br><br><i>(C at beginning of class name denotes a control class.)</i>
 *
 */

@SuppressWarnings("serial")
public enum CSubmenuGauntletBuild implements ICDoc {
    SINGLETON_INSTANCE;

    private final VSubmenuGauntletBuild view = VSubmenuGauntletBuild.SINGLETON_INSTANCE;
    private final List<Deck> workingDecks = new ArrayList<>();

    private final UiCommand cmdAddDeck = this::addDeck;
    private final UiCommand cmdRemoveDeck = this::removeDeck;
    private final UiCommand cmdDeckUp = this::deckUp;
    private final UiCommand cmdDeckDown = this::deckDown;
    private final UiCommand cmdSave = this::saveGauntlet;
    private final UiCommand cmdNew = this::newGauntlet;
    private final UiCommand cmdOpen = this::openGauntlet;

    /* (non-Javadoc)
     * @see forge.gui.home.ICSubmenu#initialize()
     */
    @Override
    public void update() {
        SwingUtilities.invokeLater(view::focusName);
    }

    @Override
    public void register() {
    }

    /* (non-Javadoc)
     * @see forge.gui.home.ICSubmenu#initialize()
     */
    @Override
    public void initialize() {
        view.getLstRight().setSelectionMode(ListSelectionModel.SINGLE_SELECTION);

        view.getBtnRight().setCommand(cmdAddDeck);
        view.getBtnLeft().setCommand(cmdRemoveDeck);
        view.getBtnUp().setCommand(cmdDeckUp);
        view.getBtnDown().setCommand(cmdDeckDown);

        view.getBtnSave().setCommand(cmdSave);
        view.getBtnOpen().setCommand(cmdOpen);
        view.getBtnNew().setCommand(cmdNew);

        view.getLstLeft().initialize();
        // updateDecks();
    }

    private void addDeck() {
        final Deck deckToAdd = view.getLstLeft().getPlayer() != null ? view.getLstLeft().getPlayer().getDeck() : null;
        if (null == deckToAdd) {
            return;
        }
        workingDecks.add(deckToAdd);
        view.getLblSave().setVisible(false);
        dumpDecksIntoList();
    }

    private void removeDeck() {
        final int selection = view.getLstRight().getSelectedIndex();

        if (selection == -1) { return; }

        workingDecks.remove(selection);

        view.getLblSave().setVisible(false);
        dumpDecksIntoList();
    }

    private void deckUp() {
        final int oldIndex = view.getLstRight().getSelectedIndex();

        if (oldIndex <= 0) { return; }

        final Deck movingDeck = workingDecks.remove(oldIndex);
        workingDecks.add(oldIndex - 1, movingDeck);

        view.getLblSave().setVisible(false);
        dumpDecksIntoList();
        view.getLstRight().setSelectedIndex(oldIndex - 1);
    }

    private void deckDown() {
        final int oldIndex = view.getLstRight().getSelectedIndex();

        if (oldIndex == -1 || oldIndex == workingDecks.size() - 1) { return; }

        final Deck movingDeck = workingDecks.remove(oldIndex);
        workingDecks.add(oldIndex + 1, movingDeck);

        view.getLblSave().setVisible(false);
        dumpDecksIntoList();
        view.getLstRight().setSelectedIndex(oldIndex + 1);
    }

    private void dumpDecksIntoList() {
        final List<String> names = new ArrayList<>();

        for (final Deck d : workingDecks) {
            names.add(d.getName());
        }

        view.getLstRight().setListData(names.toArray(ArrayUtils.EMPTY_STRING_ARRAY));
    }

    private boolean saveGauntlet() {
        final String name = GauntletBuilds.save(view.getTxfFilename().getText(), workingDecks, false);
        if (name == null) { return false; }

        view.getTxfFilename().setText(name);
        view.getLblSave().setVisible(false);
        return true;
    }

    private boolean openGauntlet() {
        final Gauntlet gauntlet = GauntletBuilds.open(false);
        if (gauntlet == null) { return false; }

        workingDecks.clear();
        workingDecks.addAll(gauntlet.getDecks());

        view.getTxfFilename().setText(gauntlet.getName());
        dumpDecksIntoList();
        return true;
    }

    private boolean newGauntlet() {
        workingDecks.clear();
        dumpDecksIntoList();
        view.getTxfFilename().setText("");
        return true;
    }
}
