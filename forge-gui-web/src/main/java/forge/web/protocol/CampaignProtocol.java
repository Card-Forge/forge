package forge.web.protocol;

import forge.card.CardRarity;
import forge.gamemodes.planarconquest.ConquestEvent.ChaosWheelOutcome;
import forge.web.protocol.MessageJson.Command;
import forge.web.protocol.MessageJson.Message;
import forge.web.protocol.MessageJson.Nullable;
import forge.web.protocol.ToBrowser.CatalogueRow;

import java.util.List;
import java.util.Map;

/** The messages every campaign mode shares, in both directions. Each mode's own are in a class of their own. */
public final class CampaignProtocol {
    private CampaignProtocol() {
    }

    /** Campaign commands that are only their name. */
    public enum CampaignPlain { campaignLeave, rewardClaim, trading, campaignPrefs }

    @Command
    public record CampaignBare(CampaignPlain t) {
    }

    /** Opens a campaign mode's saved games. */
    @Command("campaignOpen")
    public record CampaignOpen(String mode) {
    }

    @Command("campaignLoad")
    public record CampaignLoad(String name) {
    }

    @Command("campaignRename")
    public record CampaignRename(String name, String to) {
    }

    @Command("campaignDelete")
    public record CampaignDelete(String name) {
    }

    /** Asks for a campaign's statistics. scope narrows them to one scope the mode offers. Null asks for all of them. */
    @Command("campaignStats")
    public record CampaignStatsQuery(@Nullable String scope) {
    }

    /** Sets one of a mode's preferences. key is the key its row was sent with. */
    @Command("campaignPref")
    public record CampaignPref(String key, String value) {
    }

    /** Copies picked from one of a campaign's lists. key is a card's image key, which names a printing, or a product's key. */
    public record TradePick(String key, int count) {
    }

    /** Trades the picks out of a list. source is the list's name, the same name a catalogue query uses. */
    @Command("trade")
    public record Trade(String source, List<TradePick> picks) {
    }

    /**
     * One of a campaign's currencies: its skin icon's name, the amount the player has, and a text name for a reader who cannot see the icon.
     * text is drawn in place of the amount, and glyph, an icon of the mode's own, in place of the skin's. term is the text of its tooltip.
     */
    public record Balance(String icon, int amount, String label, @Nullable String text, @Nullable String glyph, @Nullable String term) {
        public Balance(final String icon, final int amount, final String label) {
            this(icon, amount, label, null, null, null);
        }
    }

    /** What the bar above every campaign page shows: the save's name, a line under it, and its balances. fresh names the new items on each tab, by tab. */
    @Message("campaignBar")
    public record CampaignBar(String name, String line, List<Balance> balances, Map<String, List<String>> fresh) {
    }

    /**
     * A button of the result screen. action is nextGame, leave, restart, quit or the mode's own. quit leaves a match that is not over.
     * One of the mode's own leaves the match with that action as the choice. disabled is why the button cannot be pressed.
     * confirm is what the player must accept before the button acts.
     */
    public record ResultButton(String label, String action, boolean primary, @Nullable String disabled, @Nullable String confirm) {
        public ResultButton(final String label, final String action, final boolean primary) {
            this(label, action, primary, null, null);
        }
    }

    /** A game of a campaign's match ended. line is the text under the result screen's heading, and detail a second line under it, if the mode has any. */
    @Message("campaignResult")
    public record CampaignResult(boolean won, boolean matchOver, @Nullable String line, @Nullable String detail, List<ResultButton> buttons) {
    }

    /** A statistics figure: its amount, and the total it is out of when it is a share. text is drawn in place of the amount and of a share's percentage. */
    public record Figure(String label, int amount, @Nullable Integer of, @Nullable String text) {
        public Figure(final String label, final int amount, final Integer of) {
            this(label, amount, of, null);
        }
    }

    public record StatTable(List<String> headers, List<List<String>> rows) {
    }

    /** scopes lists what the figures can be narrowed to. scope is the one they are for, or null for all. allScopes is the label for all. */
    @Message("campaignStats")
    public record CampaignStats(String title, List<Figure> figures, List<StatTable> tables, List<String> scopes, @Nullable String scope,
            @Nullable String allScopes) {
    }

    /** column, when given, is which of the values on one row this is, such as a difficulty's own. */
    public record PrefRow(String key, String label, String group, String value, @Nullable String column) {
    }

    /** A mode's preferences. Each is saved when it changes. note says whose they are. problem says why the last change was refused. */
    @Message("campaignPrefs")
    public record CampaignPrefs(String title, List<PrefRow> rows, String note, @Nullable String problem) {
    }

    /** One of a campaign's lists of cards: the source used to ask for its cards, and how many cards it holds. */
    public record TradeList(String source, int count) {
    }

    /** Something for sale that is not a card, such as a booster or a deck. key is what a trade picks it by. */
    public record Product(String key, String kind, String name, String image, int price) {
    }

    /** The lists a campaign trades between, a line about what a trade pays, and the groups the lists can be narrowed to. extras are the player's cards beyond what a deck can use. */
    @Message("trading")
    public record Trading(List<TradeList> lists, String note, @Nullable List<String> groups, List<Product> products, List<CatalogueRow> extras) {
    }

    /** A card from a booster. paid is what a duplicate was turned into, or 0 for a card the player keeps. */
    public record PackCard(String name, String image, CardRarity rarity, int paid) {
    }

    /** LOST_CARDS are cards lost to ante. WHEEL and CHAOS_BOOSTER are Conquest's own, and its page draws them. */
    public enum RewardKind {
        AMOUNT, MESSAGE, CARDS, LOST_CARDS, BOOSTER, WHEEL, CHAOS_BOOSTER
    }

    /** One step a reward shows. icon is the balance it pays into, or a message's picture. outcome is where a WHEEL stops. */
    public record RewardStep(RewardKind kind, int amount, @Nullable String icon, @Nullable String title, @Nullable RewardMessage message,
            @Nullable List<PackCard> cards, @Nullable RewardPack pack, @Nullable ChaosWheelOutcome outcome) {
    }

    /** What a MESSAGE step says. balance is the icon of the balance that the step's amount was paid into, or null when it paid nothing. */
    public record RewardMessage(List<RewardLine> lines, @Nullable String balance) {
    }

    /** A line of a message. amount is what a line of a breakdown counts up to. */
    public record RewardLine(String text, @Nullable Integer amount) {
    }

    /** A booster, as the number-th of total. image is the picture of a booster from one set. art is the picture for a printed wrapper. */
    public record RewardPack(String name, @Nullable String image, @Nullable String art, int number, int total) {
    }

    /** What a match gave. It is already saved, and the browser shows it step by step. */
    @Message("reward")
    public record Reward(List<RewardStep> steps) {
    }
}
