package forge.web.protocol;

import com.google.gson.JsonObject;
import com.google.gson.annotations.SerializedName;
import forge.MulliganDefs.MulliganRule;
import forge.card.CardRarity;
import forge.card.DraftOptions.DoublePick;
import forge.deck.CommanderBracketCalculator;
import forge.deck.CommanderOptions;
import forge.deck.DeckSection;
import forge.deck.DeckType;
import forge.game.GameEntityView;
import forge.game.GameFormat.FormatType;
import forge.game.GameLogEntry;
import forge.game.GameLogVerbosity;
import forge.game.GameType;
import forge.game.card.CardView;
import forge.game.phase.PhaseType;
import forge.game.player.PlayerView;
import forge.game.zone.ZoneType;
import forge.gamemodes.match.DeclineScope;
import forge.gamemodes.match.LobbySlotType;
import forge.gamemodes.net.EventPhase;
import forge.gamemodes.net.EventFormat;
import forge.gamemodes.tournament.Tournament.MatchShape;
import forge.gamemodes.tournament.Tournament.Settings;
import forge.gamemodes.tournament.Tournament.Structure;
import forge.gamemodes.tournament.TournamentView;
import forge.player.AutoYieldStore.TriggerDecision;
import forge.web.protocol.FromBrowser.DeckQueryKind;
import forge.web.protocol.FromBrowser.TableTourney;
import forge.web.protocol.MessageJson.Event;
import forge.web.protocol.MessageJson.Message;
import forge.web.protocol.MessageJson.Nullable;
import forge.web.protocol.MessageJson.Request;
import forge.web.protocol.MessageJson.Ts;

import java.util.List;
import java.util.Map;

/** Every message the server sends the browser, as records. The build generates src/main/ts/protocol.gen.ts from this file, so a changed record fails the build wherever the browser reads it. */
public final class ToBrowser {
    private ToBrowser() {
    }

    /** A pointer to an object in the game's table, by its delta key. MessageJson writes a CardView or PlayerView in this form. */
    public record Ref(int ref) {
    }

    /** The page the browser shows: the start page, a seat being taken, match setup, the Limited pages, a campaign page, a table's tournament, the puzzles, the gauntlets, or a match. */
    public enum Screen { menu, opening, setup, event, campaign, tourney, puzzles, gauntlets, playing }

    /**
     * eventKind is set on the event screen, and campaign on the campaign screen.
     * hostPassword says the host's seat needs the password from this browser.
     * newTourney is what a new tournament starts with.
     * protocol is an epoch and a hash of protocol.gen.ts, so a program can refuse a server whose protocol it was not built for.
     */
    @Message("hello")
    public record Hello(Screen screen, boolean spectating, boolean host,
            boolean canClaimHost, boolean hostPassword, boolean networked, @Nullable String playerName, List<Integer> avatars, List<Integer> sleeves, int avatarCount,
            int sleeveCount, List<SavedSleeveArt> sleeveArt, @Nullable String eventPool,
            @Nullable EventFormat eventKind, boolean drafting, @Nullable String campaign, @Nullable String campaignSave,
            @Nullable String version, @Nullable String protocol, ServerSettings settings, Settings newTourney, int session) {
    }

    public record SavedSleeveArt(String key, int offset) {
    }

    /** Everyone on this server who has set a name, for the panel that shows who is here. */
    @Message("presence")
    public record Presence(List<Person> people) {
    }

    public enum Doing { waiting, joining, table, playing, watching }

    /** disconnected is true for a guest whose browser has disconnected while the guest holds a seat. */
    public record Person(String name, int avatar, Doing doing, boolean host, boolean disconnected) {
    }

    @Message("error")
    public record ErrorMessage(String message) {
    }

    @Message("notice")
    public record Notice(@Nullable String title, @Nullable String message, boolean error) {
    }

    /** The auto-yields and trigger answers the player has set, and whether either kind is switched off. */
    @Message("autoDecisions")
    /** The remembered decisions, as YieldController keeps them: the abilities always yielded to, and each trigger's answer. */
    public record AutoDecisions(List<String> yields, Map<String, TriggerDecision> triggers, boolean yieldsOff, boolean triggersOff) {
    }

    /** A draw offer: who made it, whether it is still open, and whether this player still has to answer. The browser clears its offer when it closes. */
    @Message("drawOffer")
    public record DrawOffer(@Nullable PlayerView offerer, boolean open, boolean mine, boolean waitingOnMe) {
    }

    @Message("decks")
    public record Decks(GameType format, List<DeckSummary> decks, @Nullable String cardPool, @Nullable DeckGenOptions deckGen) {
    }

    /** How the host's generators build their decks, as desktop's lobby sets it. Sent only to the host, because these are the host's preferences. */
    public record DeckGenOptions(boolean singletons, boolean noArtifacts) {
    }

    /**
     * A deck in the finder. A generator's entry is only a name until it is picked, so it has no counts.
     * aiSkips counts the main deck's cards the AI will not play. It is left out when there are none.
     */
    public record DeckSummary(String key, String name, String source, String colors, @Nullable Boolean generated,
            @Nullable String note, @Nullable Integer main, @Nullable Integer sideboard, @Nullable String problem,
            @Nullable List<String> legalIn, @Nullable String formats, @Nullable String sleeveArt,
            @Nullable Integer sleeveOffset, @Nullable Boolean readOnly, @Nullable String sourceUrl,
            @Nullable Integer bracket, @Nullable Integer averageMana, @Nullable Boolean favourite,
            @Nullable Integer aiSkips) {
    }

    /** The keys of the listed decks that a card or set filter matches, for the query it answers. */
    @Message("deckMatches")
    public record DeckMatches(DeckQueryKind kind, String value, List<String> keys) {
    }

    @Message("deckDetails")
    public record DeckDetailsMessage(DeckDetails deck) {
    }

    /** aiSkips names the main deck's cards the AI will not play. It is left out when the AI plays them all. cover is the image key of the card the deck box shows. */
    public record DeckDetails(String key, String name, @Nullable String problem, String colors, DeckStats stats,
            List<EditorGroup> main, List<EditorCard> sideboard, @Nullable String sleeveArt, int sleeveOffset,
            @Nullable CommanderBracketCalculator.Result bracket, @Nullable List<String> aiSkips, @Nullable String cover) {
    }

    /**
     * Forge's DeckStatistics for the main deck and commanders, as mobile shows them. total counts the commanders with the main deck.
     * curve counts the nonland cards by mana value, and its last entry holds that value and above. spells is the part of each entry
     * that is instants and sorceries. symbols counts the mana symbols in their costs as W, U, B, R, G and C.
     */
    public record DeckStats(int total, int main, int sideboard, int lands, float averageMana, List<Integer> curve, List<Integer> spells,
            List<TypeCount> types, List<Integer> symbols) {
    }

    public record TypeCount(String name, int count) {
    }

    /** Match setup. No table means no lobby is open. */
    @Message("lobby")
    public record LobbyMessage(@Nullable LobbyTable table) {
    }

    /** tourney is set while the host's own table, which no one else can join, plays a tournament in place of one match. */
    public record LobbyTable(boolean host, int mySeat, boolean shareable, GameType format,
            @Nullable String cardPool, List<Format> casualVariants, List<GameType> variantsOn,
            int maxSeats, int gamesPerMatch, List<Seat> seats, List<String> problems, boolean canStart,
            List<String> illegalDecks, boolean legalityEnforced, @Nullable LimitedTable limited, int maxBracket,
            List<String> overBracket, int teams, boolean fixedPairs, List<Integer> teamChoices, List<String> aiProfiles,
            @Nullable TableTourneyState tourney) {
    }

    /** A Limited table's event. */
    public record LimitedTable(EventFormat kind, @Nullable String product, int podSize, @Nullable DoublePick pickRule, int timer,
            @Nullable EventPhase phase, @Nullable String activeEventId, boolean eventDecksOnly, boolean started,
            List<PastEvent> pastEvents) {
    }

    /** An earlier event whose decks the host keeps: its kind, its product, when it was played (yyyy-MM-dd HH:mm), and the names of its decks, the AI players' included. */
    public record PastEvent(String id, EventFormat kind, String product, String date, List<String> decks) {
    }

    /** Every entry of the lobby's Format menu, in FormatChoices' order. The deck finder and editor offer the same entries. Sent each time a browser connects. */
    @Message("formats")
    public record Formats(List<Format> formats) {
    }

    /** Every edition, newest first, for the catalogue's set filter. The browser asks for it the first time that filter opens. */
    @Message("cardSets")
    public record CardSets(List<Edition> sets) {
    }

    /**
     * A format as the lobby offers it: the heading it is listed under, a description, and short facts about its deck and life.
     * heading is FormatChoices' heading, as desktop's Format menu shows it. pool is set for a legality format, which is played as Constructed with that card pool.
     * deckCards is the deck size a player builds to, or null when every deck is dealt. deckAtLeast means the deck may be larger.
     */
    public record Format(String id, String name, String heading, @Nullable FormatType pool, boolean commander, String desc, List<String> facts, @Nullable Integer deckCards,
            boolean deckAtLeast) {
    }

    /** sittingOut means the seat sits out the next match. aiProfile is how an AI seat plays. */
    public record Seat(@Nullable String name, LobbySlotType type, boolean mine, boolean mayEdit, boolean ready, int avatar,
            int sleeve, @Nullable String deck, @Nullable String deckName, int deckSize, String colors,
            @Nullable String problem, @Nullable String sleeveArt, int sleeveOffset, @Nullable String role,
            @Nullable SeatExtra planes, @Nullable SeatExtra schemes, @Nullable SeatExtra vanguard, boolean sittingOut,
            @Nullable String commander, @Nullable Integer bracket, @Nullable Integer team, List<CommanderChoice> commanderChoices,
            @Nullable String aiProfile) {
    }

    /** A commander that can lead a seat's deck, as desktop's lobby offers it. name is the leader's name, two joined by +. image is the first one's picture.
     *  kind says whether it is the deck's own, one its file suggests, or another card in the deck. chosen says whether it leads now. */
    public record CommanderChoice(String name, String image, CommanderOptions.Kind kind, boolean chosen) {
    }

    /** A planar deck, scheme deck or avatar a seat brings: its name, its size, a detail such as modifiers, and a problem. */
    public record SeatExtra(String label, int count, @Nullable String detail, @Nullable String problem) {
    }

    /** What a seat may choose for one extra section. An avatar choice includes its image and its two modifiers. A deck choice includes a few cards that picture it.
     * editable says this browser may change the saved planar deck itself. Otherwise its editor opens a copy. chosen is the key of the seat's choice, when this browser made it. */
    @Message("extraChoices")
    public record ExtraChoices(String section, int index, List<ExtraChoice> choices, @Nullable String chosen) {
    }

    public record ExtraChoice(String key, String label, @Nullable Integer count, @Nullable String problem,
            @Nullable String image, @Nullable Integer hand, @Nullable Integer life, List<ExtraCard> cards, boolean editable) {
    }

    public record ExtraCard(String name, String image) {
    }

    @Message("addresses")
    public record Addresses(List<Address> list) {
    }

    public record Address(String label, String url) {
    }

    /** A line with no sender is an announcement from netplay itself. earlier marks a line replayed from before this browser connected. */
    @Message("chat")
    public record ChatLine(@Nullable String from, String text, boolean earlier) {
    }

    /** hiddenBySwitch counts the matching cards the deck can't use. It is sent only when nothing else matched. */
    @Message("catalogue")
    /** printed: the filters chose the printing each row shows, so the browser shows it in place of its own preferred printing. */
    public record CataloguePage(int request, List<CatalogueRow> rows, int total, int offset, int hiddenBySwitch, boolean ranked,
            boolean printed, @Nullable String source) {
        /** The same page, marked with the mode's list it belongs to, so the browser never shows one list's cards as another's. */
        public CataloguePage from(final String list) {
            return new CataloguePage(request, rows, total, offset, hiddenBySwitch, ranked, printed, list);
        }
    }

    /** The deck open in the editor, or none when the editor is closed. */
    @Message("editor")
    public record EditorMessage(@Nullable EditorState state) {
    }

    /**
     * inBrowser says the deck is saved in a guest's browser, not in the host's decks. copyOf names a read-only deck that the first change will copy.
     * commanderZone says the format has a commander. anyPartner says any card may join the commander, as deck legality is off. copyLimit is the most copies allowed of a card other than a basic land, or null for no limit.
     * fixed says a collection, a game mode or a tournament owns the deck, so its name and check cannot change and it cannot be deleted.
     * mainOnly says only the main deck can change.
     */
    public record EditorState(String name, String check, GameType format, @Nullable String cardPool, boolean unrestricted,
            boolean inBrowser, @Nullable String copyOf, List<EditorCard> commanders, boolean commanderZone, boolean commanderWanted, boolean anyPartner,
            @Nullable Integer copyLimit, String identity,
            List<EditorGroup> main, List<EditorCard> sideboard, List<EditorLand> lands, DeckStats stats,
            @Nullable String verdict, boolean canUndo, @Nullable String landed,
            boolean limited, @Nullable String landSet, List<Edition> landSets, @Nullable String collection, boolean fixed, boolean mainOnly,
            List<EditorSection> sections, @Nullable EditorRemovals removals, List<FormatCheck> formats) {
    }

    /** The deck checked against one entry of the format menu: its problem count and the verdict. noCommander marks a commander format's deck that has none. */
    public record FormatCheck(String id, int problems, @Nullable String verdict, boolean noCommander) {
    }

    /**
     * What taking cards out of a collection's main deck costs: the credits left, and the cards in it that cost none.
     * Such a deck adds only basic lands, from the lands bar.
     */
    public record EditorRemovals(int credits, List<String> free) {
    }

    /** A section a deck may have beyond the main deck, sideboard and commander, such as planes or schemes. */
    public record EditorSection(DeckSection section, String name, List<EditorCard> cards) {
    }

    public record EditorGroup(String heading, List<EditorCard> cards) {
    }

    /** One card name in a section, however many printings it is split over. mv and colors let the browser group it in other ways. most is its copy limit when it has too many copies. */
    public record EditorCard(String name, int count, String image, String cost, int mv, String colors, int printings,
            List<EditorPrinting> split, @Nullable String problem, @Nullable Integer most, boolean foil) {
    }

    /** How many copies of a card in one section are of one printing, named by its image key. */
    public record EditorPrinting(String key, int count) {
    }

    /** A basic land in the row under the main deck. allowed is false when the deck's commanders forbid it. image is the printing a new copy uses. */
    public record EditorLand(String name, int count, boolean allowed, String image) {
    }

    /** What reading a pasted, fetched or dropped list found: a mark for each line, the problems with their fixes, and the resulting deck. */
    @Message("importResult")
    public record ImportResult(int request, List<ImportLine> lines, List<ImportProblem> problems, ImportSummary summary,
            @Nullable String name, @Nullable Fetched fetched) {
    }

    /** A heading is a section heading or the deck's name. */
    public enum ImportLineKind { read, problem, ignored, heading }

    public record ImportLine(ImportLineKind kind) {
    }

    /** line counts from 0. It is -1 for a problem that belongs to no single line, such as a missing commander. */
    public record ImportProblem(int line, String title, String detail, List<ImportFix> fixes) {
    }

    public enum ImportFixKind { use, leaveOut, commander, other }

    /** text is the name to use, or the commander's. */
    public record ImportFix(ImportFixKind kind, @Nullable String text) {
    }

    public record ImportSummary(int cards, int sideboard, int notImported, @Nullable String commander, boolean commanderChosen,
            String colors, @Nullable String verdict, List<EditorGroup> main, List<EditorCard> sideboardCards) {
    }

    /** A list fetched from a site: which site, the link, the text the list was read from, and the format the site gave it. */
    public record Fetched(String site, String url, String text, GameType format) {
    }

    /** An import's name is already used by a deck. The browser asks whether to replace that deck or keep both. */
    @Message("nameTaken")
    public record NameTaken(String name) {
    }

    /**
     * In a collection, value is what exiling, retrieving, buying or selling the card is worth. problem is why it can't be exiled.
     * count is how many copies the list holds, owned how many the player has of a card for sale, and note a line under the card.
     * ownLimit is the most copies the card's own rules allow in any deck, in place of the format's limit, or null when its rules set none.
     * It is Integer.MAX_VALUE for a card a deck may hold any number of.
     */
    public record CatalogueRow(String name, String image, String cost, int mv, String colors, String type, @Nullable String pt,
            String heading, int inDeck, @Nullable String problem, @Nullable Boolean isNew, @Nullable Integer value,
            @Nullable Integer count, @Nullable Integer owned, @Nullable String note, @Nullable String key, @Nullable Integer ownLimit) {
    }

    @Message("cardSearch")
    public record CardSearch(List<String> names) {
    }

    @Message("printings")
    public record Printings(String name, List<Printing> printings) {
    }

    /** One printing of a card: its set's code and name, its year, the part of the set it is in (cards, borderless, showcase and so on), and why it can't be used, if it can't. */
    public record Printing(String name, String edition, String key, String setName, int year, @Nullable String style, @Nullable String problem) {
    }

    /** A guest's deck changed. text is the deck as .dck text to store in its browser, or null when the deck was deleted. */
    @Message("deviceDeck")
    public record DeviceDeck(String id, @Nullable String text, GameType format) {
    }

    /** The deck open in the editor as .dck text, for the browser to save as a file. */
    @Message("deckFileText")
    public record DeckFileText(String name, String text) {
    }

    /** A few buttons, or a list. */
    public enum HostChoiceKind { confirm, choices }

    /** How a question's options are drawn: as a list of names, or as cards, set packs, quest worlds or formats. */
    public enum HostLook { text, card, pack, world, format }

    /** An option of a question. line says a few words about it. sets and generated describe a quest world, where generated is as in QuestWorldRow. */
    public record HostOption(String name, List<String> images, @Nullable String line, List<String> sets, boolean generated) {
        public static HostOption named(final String name) {
            return new HostOption(name, List.of(), null, List.of(), false);
        }

        public static HostOption pictured(final String name, final String image) {
            return new HostOption(name, List.of(image), null, List.of(), false);
        }
    }

    /** A question outside a match, answered with the indices chosen. chosen is the option selected when it opens. */
    @Message("hostChoice")
    public record HostChoice(int id, HostChoiceKind kind, @Nullable String title, @Nullable String message, int min, int max, HostLook look,
            List<HostOption> options, @Nullable Integer chosen) {
    }

    /** A property set to null in a delta has returned to its default. events are in the order the game fired them. */
    @Message("state")
    public record StateMessage(boolean full, long seq, int root,
            @Ts("Record<string, TrackedProps>") Map<String, JsonObject> newObjects,
            @Ts("Record<string, TrackedDelta>") Map<String, JsonObject> deltas,
            List<Integer> visible, List<Integer> localPlayers, @Ts("GameEvent[]") List<Record> events) {
    }

    // Game events describe what happened, never how to show it

    /** A zone that belongs to one player, or to nobody (the stack). */
    public record Place(ZoneType zone, @Nullable PlayerView player) {
    }

    /** A null from means the card was created there. caster is set for a card put on the stack, because the browser does not have that card yet. */
    @Event("cardMoved")
    public record CardMoved(CardView card, @Nullable Place from, @Nullable Place to, @Nullable PlayerView caster) {
    }

    @Event("cardDamaged")
    public record CardDamaged(CardView card, @Nullable CardView source, int amount) {
    }

    @Event("playerDamaged")
    public record PlayerDamaged(PlayerView player, @Nullable CardView source, int amount, boolean combat) {
    }

    public record Attack(CardView attacker, @Nullable GameEntityView defender) {
    }

    @Event("attackersDeclared")
    public record AttackersDeclared(PlayerView player, List<Attack> attacks) {
    }

    public record Block(CardView blocker, CardView attacker) {
    }

    /** The blocks one defending player made. It is empty when that player blocked no attacker. */
    @Event("blockersDeclared")
    public record BlockersDeclared(PlayerView player, List<Block> blocks) {
    }

    /** A spell or an ability went onto the stack. */
    @Event("stackAdded")
    public record StackAdded(@Nullable PlayerView player) {
    }

    /** The card a spell or an ability came from, and whether it did nothing because its targets were gone. */
    @Event("stackResolved")
    public record StackResolved(@Nullable PlayerView player, @Nullable CardView source, boolean fizzled) {
    }

    /** Life gained or lost in any way, damage included. */
    @Event("lifeChanged")
    public record LifeChanged(PlayerView player, int from, int to) {
    }

    @Event("playerCounters")
    public record PlayerCounters(PlayerView player) {
    }

    @Event("cardCounters")
    public record CardCounters(CardView card) {
    }

    /** A null to means the card was removed from what it was attached to. */
    @Event("cardAttached")
    public record CardAttached(CardView card, @Nullable GameEntityView to) {
    }

    @Event("shuffled")
    public record Shuffled(PlayerView player) {
    }

    /** A game began. The first player is decided before anyone looks at a hand, so it is sent here. */
    @Event("gameStarted")
    public record GameStarted(PlayerView first) {
    }

    /** The coin toss before a match's first game. winner is the player who won it. */
    @Event("coinTossed")
    public record CoinTossed(PlayerView winner) {
    }

    /** A player took a mulligan before the game's first turn. */
    @Event("mulliganed")
    public record Mulliganed(PlayerView player) {
    }

    static final List<Class<? extends Record>> EVENTS = MessageJson.marked(Event.class);

    /** Why this player chooses who goes first: the player won the coin toss, or lost the last game. */
    public enum StarterChoice { toss, lastGame }

    /** The opening hand's two questions: keep it or take a mulligan, and which cards a London mulligan puts on the bottom. */
    public enum Opening { keep, bottom }

    /** endsTurn is true when the cancel button ends the turn, as the end turn shortcut does, and not when it undoes or declines. */
    @Message("prompt")
    public record Prompt(String message, boolean priority, @Nullable CardView card, PromptButton ok, PromptButton cancel,
            boolean focusOk, boolean paying, boolean endsTurn, List<CardView> selectable, int selectableMin, List<PlayerView> selectablePlayers,
            List<Integer> selectableStack, List<Integer> highlighted, @Nullable StarterChoice starterChoice, @Nullable Opening opening) {
    }

    /** The engine's buttons the page treats specially. Each is known by its label, which is the only thing the engine sends. */
    public enum ButtonKind { ok, auto, endTurn, alphaStrike, callBack }

    public record PromptButton(String label, boolean enabled, @Nullable ButtonKind kind) {
    }

    @Message("playable")
    public record Playable(List<CardView> cards, List<CardView> autoTap) {
    }

    @Message("zones")
    public record Zones(List<ShownZone> show) {
    }

    public record ShownZone(PlayerView player, ZoneType zone) {
    }

    /** The values of dev mode's two switches for the host's seat. */
    @Message("devState")
    public record DevState(boolean unlimitedLands, boolean viewAll) {
    }

    /** The game written out as a game state, for the browser to save as a file. */
    @Message("devDump")
    public record DevDump(String text) {
    }

    @Message("controls")
    public record Controls(List<PhaseType> myStops, List<PhaseType> otherStops, boolean autoPass, @Nullable String dayTime,
            @Nullable TurnMarker marker, boolean untilEndOfTurn, boolean untilStackEmpty, boolean canRepeat, ServerSettings settings) {
    }

    /** Pass priority until this phase of this side's turn. */
    public record TurnMarker(PhaseType phase, boolean mine) {
    }

    /** The Forge preferences the options dialog shares with the desktop client. */
    public record ServerSettings(boolean interruptAttackers, boolean interruptOpponentSpell, boolean interruptTargeting,
            boolean interruptTriggers, boolean interruptMassRemoval, boolean interruptReveal,
            DeclineScope suggestStackYield, DeclineScope suggestNoActions, boolean suppressAfterYield, boolean suppressOwnTurn,
            String autoYieldMode, GameLogVerbosity logDetail, boolean devMode,
            String highlightColor, int soundVolume, int musicVolume, String soundSet, List<String> soundSets,
            boolean filteredHands, MulliganRule mulliganRule, List<MulliganRule> mulliganRules,
            String aiProfile, List<String> aiProfiles, boolean ante, String undoMode, boolean draftRanking, List<ShortcutPref> shortcuts,
            int excludedSets, boolean allowCustomCards) {
    }

    /** The host's Excluded Sets list for its picker: every category and set, and the sets excluded whole or in part now. */
    @Message("excludedSets")
    public record ExcludedSets(List<ExclusionTag> tags, List<ExclusionGroup> groups, List<String> ticked, List<String> partly) {
    }

    /** A category of the Excluded Sets list, by its tag, its shown name, and whether it is excluded. */
    public record ExclusionTag(String id, String name, boolean excluded) {
    }

    /** The sets of one edition type, as desktop groups them. */
    public record ExclusionGroup(String name, List<ExclusionSet> sets) {
    }

    /** A set, the tags it carries as a whole, and the tags only some of its prints carry. */
    public record ExclusionSet(String code, String name, List<String> tags, List<String> printTags) {
    }

    /** One of Forge's keyboard shortcut preferences: its name, its label, and its keys and default keys as Java key codes separated by spaces. */
    public record ShortcutPref(String pref, String label, String keys, String defaultKeys) {
    }

    @Message("log")
    public record LogMessage(boolean full, List<LogEntry> entries) {
    }

    /** An engine log entry and its thumbnail. The browser gets an entry before the card it names, so the thumbnail is worked out here. */
    public record LogEntry(GameLogEntry entry, @Nullable String imageKey) {
    }

    @Message("detail")
    public record Detail(int key, List<CardFace> faces) {
    }

    /** One face of a card as the preview shows it. colors is the face's colour mask, in the same form as the Colors property. turn is the clockwise turn in degrees that makes a sideways picture readable. */
    public record CardFace(@Nullable String name, String cost, String type, @Nullable String pt, String text,
            @Nullable String imageKey, int colors, @Nullable String set, @Nullable CardRarity rarity, @Nullable Integer turn) {
    }

    @Message("playerDetail")
    public record PlayerDetail(int key, @Nullable String name, List<String> lines) {
    }

    /** What a right-click on a stack item offers. A field is present only when that choice applies. */
    @Message("stackMenu")
    public record StackMenu(int key, @Nullable Boolean autoYield, @Nullable TriggerDecision trigger) {
    }

    @Message("sound")
    public record Sound(String name, boolean sync) {
    }

    @Message("flash")
    public record Flash() {
    }

    /** The host reset the join token. The page asks for itself with the new token, so its cookie carries the new one. */
    @Message("joinToken")
    public record JoinToken(String token) {
    }

    /** A picture the page was told is missing has been downloaded. key is the key the page asked for, and art says it is sleeve art. */
    @Message("pictureReady")
    public record PictureReady(String key, boolean art) {
    }

    /** The game has ended. score is each player's games won in the match so far, once the engine has counted them. */
    @Message("gameOver")
    public record GameOver(List<MatchScore> score) {
    }

    public record MatchScore(PlayerView player, int won) {
    }

    /**
     * Which fields are set depends on the option: a card on the table, a card that is not (a split pile), or a player.
     * A card name to name has only its imageKey, for its preview. An ability gives the card it comes from as its source. A colour gives its mana symbol's letter.
     * sideways says a card that is not on the table is a plane or phenomenon, which is printed sideways.
     */
    public record RequestOption(String label, @Nullable CardView card, @Nullable String name, @Nullable String imageKey,
            @Nullable PlayerView player, @Nullable CardView source, @Nullable String symbol, boolean sideways) {
    }

    /** costs asks for a spell's optional costs, which have no way to decline. */
    public enum ChoiceKind { choices, reveal, costs }

    /**
     * A reveal only shows the list. stackKeys is set when every option is a spell on the stack, so the player picks it on the stack.
     */
    @Request
    public record ChoicesRequest(ChoiceKind kind, @Nullable String message, int min, int max, List<RequestOption> options,
            List<Integer> selected, @Nullable List<Integer> stackKeys, @Nullable Integer atX, @Nullable Integer atY,
            @SerializedName("default") List<Integer> defaultAnswer) {
    }

    public record OrderAnswer(List<Integer> indices, boolean remember) {
    }

    /** bottom is the label of the other end, for an order with a top and a bottom such as a library. faceDown lists the options that are face-down cards shown by their face. */
    @Request("order")
    public record OrderRequest(@Nullable String title, @Nullable String top, @Nullable String bottom, int min, int max, List<RequestOption> options,
            List<Integer> faceDown, List<Integer> selected, boolean remember, @Nullable CardView card, @SerializedName("default") OrderAnswer defaultAnswer) {
    }

    /** Scry and surveil: the whole library, with only the top cards movable. secondPile is where the other pile goes, the library meaning its bottom. */
    @Request("manipulate")
    public record ManipulateRequest(@Nullable String title, List<RequestOption> options, List<Integer> movable, ZoneType secondPile,
            @SerializedName("default") List<Integer> defaultAnswer) {
    }

    /** A row of buttons. The answer is the index of the button pressed. */
    @Request("option")
    public record OptionRequest(@Nullable String title, @Nullable String message, @Nullable CardView card, List<String> labels,
            @SerializedName("default") int defaultAnswer) {
    }

    /** Shows what the match is about. The game waits until the player starts it. */
    @Request("briefing")
    public record BriefingRequest() {
    }

    @Request("text")
    public record TextRequest(@Nullable String title, @Nullable String message, @Nullable String initial, boolean numeric,
            @SerializedName("default") @Nullable String defaultAnswer) {
    }

    /** A whole number from min up, and up to max when there is one. When maySkip allows it, null picks no number. */
    @Request("number")
    public record NumberRequest(@Nullable String message, int min, @Nullable Integer max, boolean maySkip,
            @SerializedName("default") @Nullable Integer defaultAnswer) {
    }

    /** Divide an amount among the options. When maySkip allows it, null skips. For combat damage, lethal is the damage that destroys each option. */
    @Request("distribute")
    public record DistributeRequest(@Nullable String message, int amount, int perMin, List<RequestOption> options, @Nullable CardView card,
            boolean maySkip, @SerializedName("default") List<Integer> defaultAnswer, @Nullable List<Integer> lethal) {
    }

    public record SideboardEntry(String name, String imageKey, int total) {
    }

    /** Between games: how many copies of each card go in the main deck. */
    @Request("sideboard")
    public record SideboardRequest(@Nullable String message, List<SideboardEntry> entries, List<Integer> main,
            @SerializedName("default") List<Integer> defaultAnswer) {
    }

    /** What the setup forms can offer, as desktop's dialogs list it. tourneys has the tournaments for 2 players first, then for each count up to a full pod. */
    @Message("limitedOptions")
    public record LimitedOptions(List<SealedBlock> blocks, List<SealedBlock> fantasyBlocks, List<Edition> prereleases,
            List<String> templates, List<DraftBlockOption> draftBlocks, List<DraftBlockOption> draftFantasyBlocks, List<DraftCube> cubes,
            List<String> themes, @Nullable String lastCube, List<TourneyChoices> tourneys) {
    }

    /** A draftable block. It has no combos when the set of each pack is chosen. podSize is the pod size a draft of it starts with. picks has its own pick rule for 2 drafters first, then for each count up to a full pod. */
    public record DraftBlockOption(String name, int packs, List<String> sets, List<String> codes, List<String> combos, int podSize, List<DoublePick> picks) {
    }

    /** A cube to draft, with the pod size a draft of it starts with. */
    public record DraftCube(String name, int podSize) {
    }

    /** A block's sealed product: how many packs, and the set combinations desktop offers for them. */
    public record SealedBlock(String name, int packs, List<String> codes, List<String> combos) {
    }

    /** A set's code and name. */
    public record Edition(String code, String name) {
    }

    /** The saved offline pools. */
    @Message("limitedPools")
    public record LimitedPools(List<PoolRow> sealed, List<PoolRow> draft) {
    }

    /** One saved pool. changed is the day it was last saved or played, as yyyy-MM-dd. choices are the tournaments its
     *  players can play, and tourney is the one chosen for it, or null. run is the unfinished one saved for it, which opening the pool loads. */
    public record PoolRow(String name, boolean built, int deckSize, String colors, @Nullable String changed, List<Opponent> opponents,
            TourneyChoices choices, @Nullable Settings tourney, @Nullable PoolRun run) {
    }

    /** How far the tournament being played with a pool is. */
    public record PoolRun(Structure structure, int round, int rounds) {
    }

    public record Opponent(String name, String colors) {
    }

    /** pick counts from 1 within the pack. direction is 1 while packs pass to the next seat and -1 while they pass to the previous one.
     *  packImage is the booster picture of the pack's set, or null when the pack has no main set. */
    @Message("draft")
    public record DraftState(int step, String product, int pack, int packs, int pick, int packSize, int direction, List<DraftSeat> seats,
            List<DraftCard> cards, List<DraftCard> picks, List<Integer> moved, int clockSeconds, int clockLeftMillis,
            List<DraftLogLine> log, boolean done, @Nullable String packImage) {
    }

    /** A sealed pool's packs are open, and its deck opens in the editor next. packImage is as in DraftState.
     *  An online event names its product and pack count. Offline they are left out, because the browser's own form chose them. */
    @Message("packsOpened")
    public record PacksOpened(@Nullable String product, int packs, @Nullable String packImage) {
    }

    /** A line of the draft log: the start of a pack, the player's own pick, or another seat's pick. */
    public enum DraftLogKind { pack, own, seat }

    public record DraftLogLine(DraftLogKind kind, String text) {
    }

    /** A seat in pass order, where seat 0 is the player: how many packs it holds, and whether its player has left. */
    public record DraftSeat(String name, boolean ai, int packs, boolean held) {
    }

    /** rank is desktop's draft score, up to 99, where higher is better. text is the rules text drawn when there is no picture. */
    public record DraftCard(String name, String image, String cost, int mv, String colors, String type, String text, @Nullable String pt,
            CardRarity rarity, @Nullable Integer rank, int pack, int pick, boolean sideboard) {
    }

    /** The session's tournament, or null when it has none. */
    @Message("tourney")
    public record TourneyMessage(@Nullable TourneyState tourney) {
    }

    /**
     * kind and pool name the saved pool the tournament is played with, and are null when it was started from a table. inMatch is true
     * while one of its matches is open, the player's own or one they watch. avatar is the player's. gauntlet is set only for a gauntlet from
     * the gauntlets page.
     */
    public record TourneyState(String id, @Nullable EventFormat kind, @Nullable String pool, TournamentView view, boolean inMatch, int avatar,
            @Nullable TourneyGauntlet gauntlet) {
    }

    /** A structure, the rounds a field plays it in, and why the field cannot play it, or null. */
    public record StructureChoice(Structure structure, int rounds, @Nullable String blocked) {
    }

    /** A match shape, and why the table's seats cannot be split into its teams, or null. */
    public record ShapeChoice(MatchShape shape, @Nullable String blocked) {
    }

    /** The tournaments a field can play: each structure and shape, and the Swiss round counts open to it. */
    public record TourneyChoices(List<StructureChoice> structures, List<ShapeChoice> shapes, List<Integer> swissRounds) {
    }

    /** The tournament a table plays in place of one match: the host's pick, its entrants, the rounds it plays, and the choices open to the table. */
    public record TableTourneyState(TableTourney pick, int entrants, int rounds, TourneyChoices choices) {
    }

    /** A table's saved tournament. place is the player's finishing place, or 0 while it runs. saved is an ISO date. */
    public record TourneySave(String id, String name, Structure structure, int round, int rounds,
            boolean over, int wins, int losses, int place, String saved) {
    }

    /** The tables' saved tournaments, running ones first, then the most recently saved. */
    @Message("tourneySaves")
    public record TourneySaves(List<TourneySave> saves) {
    }

    /** humanControl means the player makes the opponent's decisions too. opponent is a name the puzzle gives them. set is the name of the set the puzzle was made for, and art is a card's image key. */
    public record PuzzleRow(String id, String name, @Nullable String set, @Nullable String art, List<String> cards, @Nullable String difficulty,
            @Nullable String goal, int turnsLeft, @Nullable String description, @Nullable String opponent, boolean humanControl, boolean solved) {
    }

    /** The puzzle being played. lastTurn is the number of the turn it ends on. */
    @Message("puzzle")
    public record PuzzlePlayed(PuzzleRow puzzle, int lastTurn) {
    }

    /** Every puzzle, those for the newest set first. */
    @Message("puzzles")
    public record PuzzleList(List<PuzzleRow> puzzles) {
    }

    /**
     * A contest or one of the player's gauntlets. id is its folder's name. art is a card's image key. date is a year, a month or a day, as in
     * 2021-10. wins, deck and colors are the player's run, and a gauntlet with no run has no deck. completed is only for contests.
     */
    public record GauntletRow(String id, String name, @Nullable String description, @Nullable String format, @Nullable String date, @Nullable String art,
            List<String> opponents, boolean commander, boolean completed, int wins, @Nullable String deck, @Nullable String colors) {
    }

    @Message("gauntlets")
    public record GauntletList(List<GauntletRow> saved, List<GauntletRow> contests, List<DeckType> quickTypes, List<DeckType> commanderTypes) {
    }

    /** What a gauntlet's tournament does not say: its name, the player's deck, and the opponents' decks in the order they are played. */
    public record TourneyGauntlet(String name, @Nullable String description, @Nullable String date, boolean commander, String deck, String colors, List<GauntletOpponent> opponents) {
    }

    /** An opponent's deck. art is a card's image key. */
    public record GauntletOpponent(String name, @Nullable String art) {
    }

    /** Every message record. The TypeScript is generated from these. */
    static final List<Class<? extends Record>> MESSAGES = MessageJson.marked(Message.class);

    static final List<Class<? extends Record>> REQUESTS = MessageJson.marked(Request.class);
}
