package forge.screens.deckeditor.controllers;

import forge.deck.DeckProxy;
import forge.gui.framework.ICDoc;
import forge.screens.deckeditor.views.VTinyLeadersDecks;

/**
 * Controls the "Tiny Leaders Decks" panel in the deck editor UI.
 *
 * <br><br><i>(C at beginning of class name denotes a control class.)</i>
 *
 */
public enum CTinyLeadersDecks implements ICDoc {
    SINGLETON_INSTANCE(VTinyLeadersDecks.SINGLETON_INSTANCE),
    REBORN(VTinyLeadersDecks.REBORN);

    private final VTinyLeadersDecks view;

    CTinyLeadersDecks(VTinyLeadersDecks view) {
        this.view = view;
    }

    //========== Overridden methods

    @Override
    public void register() {
    }

    /* (non-Javadoc)
     * @see forge.gui.framework.ICDoc#initialize()
     */
    @Override
    public void initialize() {
        refresh();
    }

    public void refresh() {
        CAllDecks.refreshDeckManager(view.getLstDecks(), this == REBORN ? DeckProxy.getTinyLeadersRebornDecksForEditing() : DeckProxy.getTinyLeadersDecksForEditing());
    }

    /* (non-Javadoc)
     * @see forge.gui.framework.ICDoc#update()
     */
    @Override
    public void update() {
        CAllDecks.updateDeckManager(view.getLstDecks());
    }
}
