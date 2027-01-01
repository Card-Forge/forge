package forge.web.campaign;

import forge.game.GameView;
import forge.gamemodes.limited.BoosterDraft;
import forge.gamemodes.match.PreparedMatch;
import forge.item.PaperCard;
import forge.localinstance.skin.ISkinImage;
import forge.web.deck.DeckWorkspace;
import forge.web.limited.DraftOwner;
import forge.web.protocol.BrowserChannel;
import forge.web.protocol.CampaignProtocol.*;
import forge.web.protocol.FromBrowser.CatalogueQuery;
import forge.web.protocol.ToBrowser.CataloguePage;

import java.util.List;
import java.util.function.Supplier;

/**
 * A campaign mode as a session sees it, over Forge's single model of that mode.
 * Only the host's session opens a campaign. It makes every call on its campaign thread ({@code CampaignSession.run}),
 * so nothing here takes a lock. {@link #handles}, {@link #anywhere}, {@link #deckCommand}, {@link #browserHere}, {@link #result},
 * {@link #announced} and {@link #leavingMatch} may be called from any thread.
 */
public interface Campaign {
    /** What a mode's own pages need from the session. */
    interface Host {
        boolean hosting();

        CampaignSession.Session session();

        /** Sends what the campaign stage draws again. */
        void show();

        DeckWorkspace decks();

        /** The campaign made a save and opened it, so the session moves to that save. */
        void opened(String save);

        /**
         * Starts a match the campaign built, if the browser is still at that mode and save. failed undoes what preparing it did.
         * It runs once, on this thread or the host UI thread, whenever the match does not start.
         */
        void startMatch(String mode, String save, Supplier<PreparedMatch> prepare, Runnable failed);

        /** Opens a draft the campaign built. Returns false when the browser is already in a draft. owner is told of its end on the campaign thread. */
        boolean startDraft(BoosterDraft draft, DraftOwner owner);
    }

    /** Whether a command is one of the mode's own. */
    boolean handles(Record command);

    /**
     * Whether a command of the mode's own is taken wherever the browser is, and not only on the mode's pages. It is given no save.
     * It runs on the campaign thread, and the mode checks for itself that the host sent it.
     */
    default boolean anywhere(final Record command) {
        return false;
    }

    /**
     * Runs a deck command made on the mode's pages, for a mode whose decks belong to a thread of its own.
     * Called on the thread the command arrives on, so it must not wait. False leaves the command to the campaign thread.
     */
    default boolean deckCommand(final BrowserChannel channel, final Record command, final Host host) {
        return false;
    }

    /** The host's browser went away from this mode's pages or its match, or came back to its match. Called under the session's lock, so it must not wait. */
    default void browserHere(final boolean here) {
    }

    /** The saved games, shown while no save is open, as the mode's own message. Null when the mode has sent its pages itself. Reading them is slow. */
    Record saves();

    /** Asked before the player leaves this mode or its open save, and before this mode opens another save. */
    default boolean mayLeave() {
        return true;
    }

    /** A save, or with null the pages shown with no save open, is about to open. It opens when then is run, which may be later and on another thread. */
    default void opening(final String save, final Host host, final Runnable then) {
        then.run();
    }

    /** Makes a save the one Forge has open, and returns its name. Returns null when no save has that name or it cannot be read. */
    String open(String save);

    /** Renames a save. Returns why it cannot be renamed, or null when it is done. */
    default String rename(final String name, final String to) {
        return null;
    }

    default void delete(final String name) {
    }

    /** The data an open campaign's pages are drawn from. It is sent whenever it may have changed. */
    List<Record> page();

    /** What the last match gave that has not been shown yet, or null. */
    default Reward reward() {
        return null;
    }

    /** Forge announced something with a picture, such as an unlocked commander, on this mode's pages or in its match. Called on any thread. */
    default void announced(final ISkinImage image, final String message, final String title) {
    }

    /** Forge showed cards outside a game, such as an opened booster, on this mode's pages or in its match. */
    default void cardsShown(final String title, final List<PaperCard> cards) {
    }

    /** Called when the reward has been shown. The campaign then goes on to whatever comes next. */
    default void claim(final Host host) {
    }

    /** Whether the human plays with the avatar and sleeve the mode gave them, not the player's own. */
    default boolean keepsLooks() {
        return false;
    }

    /** A game of the campaign's match ended. It is recorded and rewarded here. hostGame is the host's own view, the only view that knows the match. */
    CampaignResult gameOver(GameView hostGame);

    /** The game's result was sent to the browser. A question asked here is shown after the result. */
    default void resultSent() {
    }

    /** The result of the game just ended, while its match is still open, or null. */
    default CampaignResult result() {
        return null;
    }

    /** The player is leaving the match, whose table is still open. Called on the thread that closes it. */
    default void leavingMatch() {
    }

    /**
     * The match was left. Its result is dropped with it. choice is the action of the result's button that was pressed, if it was one of the mode's own, or null.
     * It comes unchecked from the browser, so the mode compares it with the buttons of its own result.
     */
    void left(String choice);

    default CataloguePage cards(final CatalogueQuery q) {
        return null;
    }

    /** The lists whose cards are traded, by size. */
    default Trading trading() {
        return null;
    }

    /** Trades the picks out of the list of that source. Returns why it cannot, or null when it is done. */
    default String trade(final String source, final List<TradePick> picks) {
        return null;
    }

    default CampaignStats stats(final String scope) {
        return null;
    }

    /** The mode's preferences. problem is why the last change was refused, if it was. */
    default CampaignPrefs prefs(final String problem) {
        return null;
    }

    /** Sets a preference and saves. Returns why it cannot, or null when it is set. */
    default String setPref(final String key, final String value) {
        return null;
    }

    /** A command of the mode's own. save is null when none is open. */
    void handle(BrowserChannel channel, Record command, String save, Host host);
}
