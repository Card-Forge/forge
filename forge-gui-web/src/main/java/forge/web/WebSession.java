package forge.web;

import com.google.gson.JsonObject;
import forge.PlayerIdentity;
import forge.deck.DeckGroup;
import forge.game.GameType;
import forge.game.GameView;
import forge.gamemodes.limited.BoosterDraft;
import forge.gamemodes.match.GameLobby.GameLobbyData;
import forge.gamemodes.match.HostedMatch;
import forge.gamemodes.match.NextGameDecision;
import forge.gamemodes.net.EventFormat;
import forge.gamemodes.tournament.Tournament;
import forge.gamemodes.net.server.ServerGameLobby;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.util.IHasForgeLog;
import forge.util.Localizer;
import forge.util.LogSafe;
import forge.util.storage.IStorage;
import forge.web.campaign.Campaign;
import forge.web.campaign.CampaignSession;
import forge.web.campaign.planarconquest.ConquestGame;
import forge.web.campaign.quest.QuestGame;
import forge.web.campaign.rogue.RogueGame;
import forge.web.deck.CardCatalog;
import forge.web.deck.DeckCatalog;
import forge.web.deck.DeckWorkspace;
import forge.web.gauntlet.GauntletSession;
import forge.web.images.SkinSprites;
import forge.web.limited.Draft;
import forge.web.limited.DraftOwner;
import forge.web.limited.EventSeat;
import forge.web.limited.OfflineDraft;
import forge.web.limited.OfflinePools;
import forge.web.limited.OfflineLimited;
import forge.web.lobby.Lobby;
import forge.web.lobby.LobbyFormats;
import forge.web.match.NetplaySeat;
import forge.web.match.WebGuiGame;
import forge.web.protocol.BrowserChannel;
import forge.web.protocol.Commands;
import forge.web.protocol.Commands.Handler;
import forge.web.protocol.FromBrowser.*;
import forge.web.protocol.ProtocolTypes;
import forge.web.protocol.ToBrowser.*;
import forge.web.protocol.MessageJson;
import forge.web.puzzle.PuzzleSession;
import forge.web.tournament.TournamentSession;
import org.apache.commons.lang3.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * One browser's session. Its current place is one {@link Stage}, which changes only through {@link #move}, apart from the session closing. Stages include the menu,
 * the table and a match. The session holds or gives up the host's seat, shows a browser that connects again the place it left, and
 * passes each message to the part that handles it.
 */
public final class WebSession implements IHasForgeLog {
    private static final int CARD_SEARCH_LIMIT = 60;
    /** Chat is shown to every player, so a message is limited to a length that a chat box can hold. */
    private static final int MOST_CHAT_CHARS = 500;
    /** Long enough for any name a player types, short enough to fit on a seat plate. */
    static final int MAX_NAME_LENGTH = 24;
    private static final AtomicInteger SESSIONS = new AtomicInteger();
    /** The commands the session handles itself. The rest belong to the table, the deck editor, the Limited pages, the match or a campaign. */
    public static final Commands<WebSession> COMMANDS = new Commands<WebSession>()
            .on(PageError.class, (s, ch, e) -> netLog.warn("Page error for {}: {}", s.label(), LogSafe.forLog(e.text(), 1500)))
            .on(SetName.class, (s, ch, n) -> s.rename(ch, n.name(), n.avatar(), n.sleeve()))
            // A join that found no seat leaves the browser on the waiting page, which offers to try again
            .on(Plain.join, (s, ch, c) -> s.joinHostGame())
            .on(ClaimHost.class, (s, ch, c) -> s.claimHost(ch, c.password()))
            // Opening a game connects a client to the server, which is done on the host UI thread
            .on(Plain.lobby, (s, ch, c) -> s.ui.invokeInEdtLater(() -> s.openLobby(ch, false, null)))
            .on(Invite.class, (s, ch, i) -> s.ui.invokeInEdtLater(() -> s.openLobby(ch, true, i.limited())))
            .on(Plain.leaveLobby, (s, ch, c) -> s.ui.invokeInEdtLater(s::leaveLobby))
            .on(GiveSeat.class, host((s, ch, g) -> s.sessions.giveSeat(g.from(), g.to())))
            .on(DropPlayer.class, host((s, ch, d) -> s.sessions.dropPlayer(d.name())))
            .on(Say.class, (s, ch, say) -> {
                final String text = say.text();
                if (text != null && !text.isBlank()) {
                    s.sessions.say(s, text.length() > MOST_CHAT_CHARS ? text.substring(0, MOST_CHAT_CHARS) : text);
                }
            })
            // One set of host questions serves the whole process, so only the host's browser may answer them
            .on(HostChoiceAnswer.class, host((s, ch, a) -> s.ui.hostQuestions().answer(a.id(), a.value())))
            // Finding the external address is a web request, so it cannot run on the socket thread
            .on(Plain.addresses, host((s, ch, c) -> s.ui.runBackgroundTask("Addresses", () -> ch.send(new Addresses(s.sessions.inviteUrls())))))
            .on(Plain.cardSets, (s, ch, c) -> ch.send(CardCatalog.sets()))
            // The list is the host's preference and changes the card database, so only the host reads or sets it, on the host UI thread
            .on(Plain.excludedSets, host((s, ch, c) -> s.ui.invokeInEdtLater(() -> ch.send(Options.exclusions()))))
            .on(SetExcludedSets.class, host((s, ch, x) -> s.ui.invokeInEdtLater(() -> Options.setExclusions(x.ticked(), x.partly(), x.tags()))))
            .on(SearchCards.class, (s, ch, q) -> s.decks.inTurn(() -> ch.send(new CardSearch(CardCatalog.searchCardNames(q.query(), CARD_SEARCH_LIMIT)))))
            .on(AskPrintings.class, (s, ch, a) -> s.decks.inTurn(() -> ch.send(new Printings(a.name(), CardCatalog.printings(a.name(),
                    a.cardPool() == null ? null : FModel.getFormats().getFormat(a.cardPool()))))))
            // Starting a match can ask host questions, so it runs on the host UI thread and never blocks a socket thread
            .on(Start.class, (s, ch, st) -> s.ui.invokeInEdtLater(() -> s.start(ch, st)))
            .on(Leave.class, (s, ch, l) -> s.ui.invokeInEdtLater(() -> s.leave(l.choice())))
            .on(LimitedOpen.class, WebSession::openLimited)
            .on(Plain.limitedLeave, (s, ch, c) -> s.atPool(e -> new Menu()))
            .on(Plain.poolClose, (s, ch, c) -> s.atPool(e -> new Event(e.kind(), null)))
            .on(PoolOpen.class, (s, ch, o) -> {
                s.atPool(e -> new Event(e.kind(), o.name()));
                s.tournament.openPool(ch);
            })
            .on(DraftMove.class, (s, ch, m) -> {
                final Draft draft = s.draft();
                if (draft != null) {
                    draft.move(m.index(), m.sideboard());
                }
            })
            .on(DraftPick.class, (s, ch, p) -> {
                final Draft draft = s.draft();
                if (draft != null) {
                    draft.pick(p.step(), p.index(), p.sideboard());
                }
            })
            // A cheat asks its questions as the game does and waits for the answers, so it runs on its own thread
            .on(Dev.class, host((s, ch, d) -> {
                if (s.stage instanceof Playing playing) {
                    s.ui.runBackgroundTask("Dev mode", () -> DevMode.run(s.local, playing.gui(), d, ch));
                }
            }))
            // A setting changed before a match is used to set up the match. During a match the game is told as well
            .on(SetSetting.class, (s, ch, set) -> {
                if (s.stage instanceof Playing p) {
                    p.gui().setSetting(set);
                } else {
                    // The host's settings are Forge's preferences, which are written on the host UI thread
                    s.ui.invokeInEdtLater(() -> {
                        Options.set(s.settings, null, set.key(), set.value());
                        // It changes which of the listed and seated decks are legal
                        if ("allowCustomCards".equals(set.key())) {
                            s.lobby.queueDecks(ch, s.decks::inTurn);
                            s.local.pushLobby();
                        }
                    });
                }
            })
            .on(SetStops.class, (s, ch, stops) -> {
                if (s.stage instanceof Playing p) {
                    p.gui().setStops(stops);
                } else {
                    s.ui.invokeInEdtLater(() -> Options.setStops(s.settings, stops.mine(), stops.phases()));
                }
            });
    private final Lobby lobby;
    /** The deck editor and importer. They open beside the menu or the table and are not a stage of their own. */
    private final DeckWorkspace decks;
    private final WebGuiBase ui;
    private final WebHub sessions;
    /** True for the browser that claimed the host's seat. Only that browser may set up the table. */
    private volatile boolean isHost;
    /** Whether this browser is on the machine running the server. It takes the host's seat without the host password. */
    private final boolean onThisMachine;
    private final NetplaySeat local = new NetplaySeat();
    private volatile BrowserChannel browser;
    private volatile Stage stage = new Menu();
    /** This player's settings: a guest's own, or the host's, which are Forge's preferences. */
    private volatile PlayerSettings settings = PlayerSettings.fresh();
    /** The name this browser chose to play under. Null until it chooses one. */
    private volatile String name;
    /** The avatar chosen next to the name, held here before any seat exists. Null until it chooses one. */
    private volatile Integer avatar;
    /** A guest's last chosen sleeve, from its browser. Null until it chooses one, and the seat then keeps the sleeve it was given. */
    private volatile Integer sleeve;
    private final OfflineLimited limited;
    private final TournamentSession tournament;
    private final PuzzleSession puzzles;
    private final GauntletSession gauntlets;
    private final EventSeat eventSeat;
    private final TableCommands table;
    private final CampaignSession campaigns;
    private final Map<String, Campaign> modes = new LinkedHashMap<>();
    /**
     * Tells sessions apart. A browser that is moved to another session, such as a seat handed over, sees the number change. The log also uses it,
     * because the player may have no name yet, or the same name as another.
     */
    private final int number = SESSIONS.incrementAndGet();
    /** When the browser last left, or 0 if it has never left. */
    private volatile long leftAt;

    /** Where the browser is. Each stage holds only what exists at that stage. */
    public sealed interface Stage permits Menu, Opening, Setup, Event, InCampaign, Tourney, Puzzles, Gauntlets, Playing { }

    /** The start page. For a guest, this is waiting for the host to open a game. */
    public record Menu() implements Stage { }

    /** Taking a seat. The table is built while the browser waits, and nothing may change it until the seat is taken. */
    record Opening() implements Stage { }

    /** Match setup, at a seat whose GUI the match will be played through. Invited means others can join. */
    public record Setup(WebGuiGame gui, boolean invited) implements Stage { }

    /** The Limited pages for a kind of event: the saved pools and the setup form. When pool is not null, that pool's opponents screen is shown. */
    public record Event(EventFormat kind, String pool) implements Stage {
        public IStorage<DeckGroup> storage() {
            return OfflinePools.storage(kind);
        }

        public GameType type() {
            return kind == EventFormat.BOOSTER_DRAFT ? GameType.Draft : GameType.Sealed;
        }
    }

    /** A campaign mode's pages. While save is null they list its saved games, otherwise they show the open save. */
    public record InCampaign(String mode, String save) implements Stage { }

    /** A tournament started from a table. table is that table, which ending the tournament sets up again. */
    public record Tourney(Lobby.Kept table) implements Stage { }

    /** The list of puzzles. */
    public record Puzzles() implements Stage { }

    /** The list of gauntlets, or the open one's page. open is its name, or null. */
    public record Gauntlets(String open) implements Stage { }

    /** In a match, playing it or watching the computer play it. back is where leaving returns to: a pool, a campaign, a tournament, the puzzles, a gauntlet, or null for the table. */
    public record Playing(WebGuiGame gui, boolean invited, boolean spectating, Stage back) implements Stage { }

    /** This session's name in the log. */
    String label() {
        final String who = playerName();
        return "#" + number + " " + (StringUtils.isBlank(who) ? "unnamed" : who);
    }

    /** How long the browser was gone before it came back just now, or -1 on its first connection. */
    long secondsAway() {
        final long left = leftAt;
        return left == 0 ? -1 : (System.currentTimeMillis() - left) / 1000;
    }

    WebSession(final WebGuiBase ui, final WebHub sessions, final boolean onThisMachine) {
        this.onThisMachine = onThisMachine;
        this.ui = ui;
        this.sessions = sessions;
        final Map<String, DeckCatalog.OnDevice> device = new ConcurrentHashMap<>();
        this.lobby = new Lobby(local, () -> !isHost, device, ui);
        this.decks = new DeckWorkspace(lobby, ui, () -> isHost, () -> stage instanceof Setup, device);
        this.tournament = new TournamentSession(this, ui, lobby, decks, local);
        this.limited = new OfflineLimited(this, ui, lobby, decks, local, tournament);
        this.puzzles = new PuzzleSession(this, ui, local);
        this.gauntlets = new GauntletSession(this, ui, lobby, decks, tournament);
        this.eventSeat = new EventSeat(this, ui, lobby, decks, local, sessions::hostLobby, sessions::seatsChanged);
        this.table = new TableCommands(this, lobby, decks, limited, ui, sessions);
        modes.put("planarconquest", new ConquestGame());
        modes.put(QuestGame.MODE, new QuestGame());
        modes.put(RogueGame.MODE, RogueGame.shared());
        this.campaigns = new CampaignSession(new CampaignHost(), modes);
    }

    /** Puts mode in the table in place of any mode of that name, so a test can open a mode it scripts. Returns the session the modes run on. */
    CampaignSession addCampaign(final String name, final Campaign mode) {
        modes.put(name, mode);
        return campaigns;
    }

    /** Takes the host's seat. Host dialogs go to whoever holds the seat, so they are sent to this session. */
    void becomeHost() {
        isHost = true;
        saveName();
        settings = PlayerSettings.saved();
        ui.setNoticeSink(notice -> {
            final BrowserChannel b = browser;
            if (b != null) {
                b.send(notice);
            }
        });
    }

    /** Gives up the host's seat, which another browser may then take. */
    void loseHost() {
        isHost = false;
        tournament.close();
        settings = PlayerSettings.fresh();
        local.disownServer();
    }

    private boolean needsHostPassword() {
        return !onThisMachine && ServerControl.hostPasswordSet();
    }

    /** Where the browser is. Only {@link #move} changes it, apart from the session closing. */
    public Stage stage() {
        return stage;
    }

    /** Whether this session is holding a game open. This keeps the host's seat reserved. */
    boolean hasGame() {
        final Stage now = stage;
        return now instanceof Setup || now instanceof Event || now instanceof InCampaign || now instanceof Tourney || now instanceof Puzzles
                || now instanceof Gauntlets || now instanceof Playing;
    }

    /** Moves to the next stage only if the browser is still at the stage the caller saw. The old GUI is closed unless the new stage keeps it. */
    public synchronized boolean move(final Stage from, final Stage next) {
        if (stage != from) {
            return false;
        }
        // A tournament match left by any route is reported, before its match closes
        if (from instanceof Playing && !(next instanceof Playing)) {
            tournament.leftMatch();
        }
        stage = next;
        netLog.info("{}: {} to {}", label(), from.getClass().getSimpleName(), next.getClass().getSimpleName());
        final WebGuiGame old = guiOf(from);
        if (old != null && old != guiOf(next)) {
            old.close();
        }
        tell(hello());
        // The panel of who is here shows every stage: waiting, joining, at a table or playing
        sessions.announcePresence();
        return true;
    }

    private static WebGuiGame guiOf(final Stage stage) {
        if (stage instanceof Setup s) {
            return s.gui();
        }
        return stage instanceof Playing p ? p.gui() : null;
    }

    /** The host's seat was freed or taken, so a waiting browser is told again what it may do. */
    void hostSeatChanged() {
        if (!isHost) {
            tell(hello());
        }
    }

    public PlayerSettings settings() {
        return settings;
    }

    /** The saved player name belongs to the host, so only a host that has not chosen a name plays under it. */
    public String playerName() {
        final String chosen = name;
        return chosen != null || !isHost ? chosen : FModel.getPreferences().getPref(FPref.PLAYER_NAME);
    }

    Lobby lobby() {
        return lobby;
    }

    NetplaySeat local() {
        return local;
    }

    EventSeat eventSeat() {
        return eventSeat;
    }

    public boolean attached() {
        return browser != null;
    }

    public BrowserChannel browser() {
        return browser;
    }

    /** Whether this guest holds a seat at the host's table. It keeps the seat while its browser is gone. */
    boolean seatedAsGuest() {
        final Stage now = stage;
        return !isHost && (now instanceof Setup || now instanceof Playing p && p.invited());
    }

    /** Whether this browser holds the host's seat. It can hold the seat before it opens a table, unlike {@link NetplaySeat#isHost}. */
    public boolean hosting() {
        return isHost;
    }

    /** The avatar chosen on the start page. The first avatar until one is chosen. */
    public int avatarIndex() {
        final Integer face = avatar;
        return face == null ? 0 : face;
    }

    /** The player's name and looks on this browser. */
    public PlayerIdentity identity() {
        return new PlayerIdentity(playerName(), avatarIndex(), NetplaySeat.storedIndex(FPref.UI_SLEEVES, 0), "");
    }

    /** What this session is doing, for the panel that says who is here. */
    Doing doing() {
        final Stage now = stage;
        if (now instanceof Playing p) {
            return p.spectating() ? Doing.watching : Doing.playing;
        }
        if (now instanceof Setup) {
            return Doing.table;
        }
        return now instanceof Opening ? Doing.joining : Doing.waiting;
    }

    public void tell(final Record message) {
        final BrowserChannel b = browser;
        if (b != null) {
            b.send(message);
        }
    }

    /** Shows the browser the game that a match is played through, when a browser is attached. */
    public void attach(final WebGuiGame gui) {
        final BrowserChannel b = browser;
        if (b != null) {
            gui.attach(b);
        }
    }

    /** A browser connected, for the first time or again. It is shown the place that its stage records. */
    synchronized void connected(final BrowserChannel channel) {
        final BrowserChannel previous = browser;
        browser = channel;
        decks.attach(channel);
        final Stage now = stage;
        if (previous != null) {
            // Another tab of this browser took over, so the old tab must not act for this seat
            previous.close();
            if (now instanceof Playing p) {
                p.gui().detach(previous);
            }
        }
        channel.send(hello());
        // These are the same for the whole run, so a browser gets them once instead of with every table change
        channel.send(new Formats(LobbyFormats.choices()));
        if (isHost) {
            ui.hostQuestions().replay(channel::send);
        }
        decks.reconnected(channel);
        if (now instanceof Playing p) {
            p.gui().attach(channel);
            tournament.resend(channel);
            campaigns.reconnected(channel, now);
            if (p.back() instanceof Puzzles) {
                puzzles.resend(channel);
            }
        } else if (now instanceof Setup) {
            // Match setup is drawn from the table, and only these messages describe the table
            lobby.queueDecks(channel, decks::inTurn);
            lobby.sendState(channel);
            if (isHost && lobby.events().settingUpEvent()) {
                table.sendEventOptions(channel);
            }
            eventSeat.reconnected(channel);
        } else if (now instanceof Tourney) {
            tournament.resend(channel);
        } else if (now instanceof Puzzles) {
            puzzles.sendList(channel);
        } else if (now instanceof Gauntlets g) {
            tournament.resend(channel);
            if (g.open() == null) {
                gauntlets.sendList(channel);
            }
        } else if (now instanceof Event) {
            limited.sendLimited(channel);
            limited.resendDraft(channel);
        } else if (now instanceof InCampaign) {
            campaigns.reconnected(channel, now);
            limited.resendDraft(channel);
        } else if (now instanceof Menu) {
            // A guest that arrives while a game is open takes a seat without being asked, once it has a name
            joinHostGame();
        }
    }

    synchronized void disconnected(final BrowserChannel channel) {
        if (browser != channel) {
            return;
        }
        browser = null;
        leftAt = System.currentTimeMillis();
        decks.attach(null);
        if (stage instanceof Playing p) {
            p.gui().detach(channel);
        }
        campaigns.disconnected(stage);
    }

    private static <T extends Record> Handler<WebSession, T> host(final Handler<WebSession, T> handler) {
        return (s, ch, c) -> {
            if (s.isHost) {
                handler.run(s, ch, c);
            }
        };
    }

    void onMessage(final BrowserChannel channel, final JsonObject msg) {
        final Record command = MessageJson.decode(msg);
        if (command == null) {
            netLog.warn("Unknown browser message {}", LogSafe.forLog(msg.toString(), 200));
        } else if (COMMANDS.run(this, channel, command) || TableCommands.COMMANDS.run(table, channel, command)
                || OfflineLimited.COMMANDS.run(limited, channel, command)
                || TournamentSession.COMMANDS.run(tournament, channel, command)
                || PuzzleSession.COMMANDS.run(puzzles, channel, command)
                || GauntletSession.COMMANDS.run(gauntlets, channel, command)) {
            return;
        } else if (DeckWorkspace.COMMANDS.handles(command)) {
            deckCommand(channel, command);
        } else if (WebGuiGame.COMMANDS.handles(command)) {
            if (stage instanceof Playing p) {
                // HostedMatch ignores the next-game choice of a seat the AI took, so the spectator starts the next game itself
                if (p.spectating() && command instanceof NextGame n && n.decision() == NextGameDecision.CONTINUE) {
                    local.continueMatch();
                } else {
                    p.gui().onCommand(channel, command);
                }
            }
        } else if (campaigns.handles(command)) {
            campaigns.run(channel, command);
        }
    }

    /** A deck editor or importer command. A match fills the whole page, so deck commands are ignored during one. */
    private void deckCommand(final BrowserChannel channel, final Record command) {
        if (campaigns.deckCommand(channel, command) || stage instanceof Playing) {
            return;
        }
        final boolean closing = command instanceof Bare b && b.t() == Plain.editorClose && stage instanceof Event;
        // The deck thread keeps editor saves and imports off the socket threads, in order with deck searches
        decks.inTurn(() -> {
            // Send the pools first, because closing the editor lists every deck again before the page changes
            if (closing) {
                channel.send(OfflinePools.pools());
            }
            DeckWorkspace.COMMANDS.run(decks, channel, command);
        });
    }

    private void claimHost(final BrowserChannel channel, final String password) {
        if (needsHostPassword() && !ServerControl.hostPasswordMatches(password)) {
            channel.send(error(Localizer.getInstance().getMessage("lblWebSessionWrongHostPassword")));
        } else if (!sessions.claimHost(this)) {
            channel.send(error(Localizer.getInstance().getMessage("lblWebSessionAlreadyHosting")));
        }
        channel.send(hello());
    }

    private void leaveLobby() {
        final Stage now = stage;
        if (now instanceof Setup && move(now, new Menu())) {
            local.endMatch();
            if (isHost) {
                sessions.hostGameClosed();
            }
        }
    }

    private void openLimited(final BrowserChannel channel, final LimitedOpen open) {
        final EventFormat kind = open.kind() == EventFormat.BOOSTER_DRAFT ? EventFormat.BOOSTER_DRAFT : EventFormat.SEALED;
        final Stage now = stage;
        if (isHost && ((now instanceof Event e && e.kind() == kind)
                || ((now instanceof Menu || now instanceof Event) && move(now, new Event(kind, null))))) {
            limited.sendLimited(channel);
        }
    }

    /** Moves between the Limited pages, while the browser is on one. */
    private void atPool(final Function<Event, Stage> next) {
        final Stage now = stage;
        if (now instanceof Event e) {
            move(now, next.apply(e));
        }
    }

    /** Opens match setup: a game of this machine's own, set up for an event when limited is not null, or a seat in the host's game. Tells the browser the result. */
    private void openLobby(final BrowserChannel channel, final boolean invite, final EventFormat limited) {
        if (!isHost) {
            joinHostGame();
            return;
        }
        final Stage from = stage;
        final Opening opening = new Opening();
        // Leaving the old stage closes its match or table before the new one is built
        if (from instanceof Opening || !move(from, opening)) {
            return;
        }
        // A new table replaces the old one, so anyone seated at the old table is told it has closed before it is removed
        if (from instanceof Setup || from instanceof Playing) {
            sessions.hostGameClosed();
        }
        final WebGuiGame gui = new WebGuiGame(settings);
        lobby.forget();
        lobby.setShareable(invite);
        eventSeat.newTable(gui);
        try {
            local.openHost(playerName(), gui, this::lobbyChanged, this::chatted);
            if (invite) {
                // Someone must be able to sit down, so the second seat is left open instead of filled
                lobby.openSeat(1);
            }
            if (limited == null) {
                lobby.restoreSetup(invite);
            }
        } catch (final RuntimeException e) {
            netLog.error(e, "Could not open the lobby");
            gui.close();
            move(opening, new Menu());
            // The move's hello clears the browser's last error, so the reason must be sent after it
            channel.send(error(Localizer.getInstance().getMessage("lblWebSessionLobbyFailed", String.valueOf(e.getMessage()))));
            return;
        }
        if (!move(opening, new Setup(gui, invite))) {
            gui.close();
            return;
        }
        applyChosenAvatar();
        if (limited != null) {
            table.setLimited(channel, limited);
        }
        lobby.queueDecks(channel, decks::inTurn);
        lobby.sendState(channel);
        sessions.hostGameOpened();
    }

    /** Leaves the table for its tournament's page. The table closes, and each match of the tournament gets a table of its own. */
    public boolean tableToTourney(final Setup from, final Tourney next) {
        if (!move(from, next)) {
            return false;
        }
        local.endMatch();
        sessions.hostGameClosed();
        return true;
    }

    /** Sets up the table a tournament was started from again, as leaving a match sets up its table again. */
    public void tourneyToTable(final Tourney from) {
        final BrowserChannel b = browser;
        if (b == null) {
            move(from, new Menu());
        } else if (stage == from) {
            openLobby(b, false, null);
            restoreTable(b, from.table());
        }
    }

    private void restoreTable(final BrowserChannel b, final Lobby.Kept kept) {
        lobby.restore(kept);
        lobby.relistDecks(b, decks::inTurn);
        lobby.sendState(b);
    }

    /** Takes a seat in the host's game. Runs off the host UI thread, because taking a seat waits for the server. */
    void joinHostGame() {
        final String seatName = name;
        final Opening joining = new Opening();
        final Stage from = stage;
        // Only one seat is taken at a time. The stage shows that a join is in progress until it succeeds or fails
        if (isHost || !(from instanceof Menu) || !sessions.hostHasGame() || sessions.hostPlaying() || browser == null || seatName == null
                || !move(from, joining)) {
            return;
        }
        ui.runBackgroundTask("Joining", () -> {
            ui.invokeInEdtAndWait(lobby::forget);
            final WebGuiGame gui = new WebGuiGame(settings);
            gui.whenOpened(() -> guestMatchOpened(gui));
            eventSeat.newTable(gui);
            try {
                local.openGuest(seatName, gui, this::lobbyChanged, this::chatted, this::gameGone);
            } catch (final RuntimeException e) {
                netLog.error(e, "Could not take a seat");
                gui.close();
                move(joining, new Menu());
                // The waiting card already says "Could not take a seat", so only the reason is sent
                tell(error(e.getMessage()));
                return;
            }
            if (!move(joining, new Setup(gui, true))) {
                // The game closed while the seat was being taken
                gui.close();
                local.endMatch();
                return;
            }
            ui.invokeInEdtLater(() -> {
                applyChosenAvatar();
                final BrowserChannel b = browser;
                if (b != null) {
                    lobby.queueDecks(b, decks::inTurn);
                    lobby.sendState(b);
                }
            });
        });
    }

    /** The host started the match, so this guest's browser follows its seat into the game. */
    private void guestMatchOpened(final WebGuiGame gui) {
        final Stage now = stage;
        if (now instanceof Setup s && s.gui() == gui && move(now, new Playing(gui, true, false, null))) {
            attach(gui);
        }
    }

    /** The host's game ended for this guest. Its seat is removed and its browser waits for the next game. */
    void gameGone() {
        final Stage now = stage;
        if (!(now instanceof Menu) && move(now, new Menu())) {
            local.endMatch();
        }
    }

    /** The table changed. The browser is shown it only once it is set up. Until then it is still being built. */
    void lobbyChanged() {
        ui.invokeInEdtLater(() -> {
            if (isHost) {
                sessions.seatsMayHaveChanged();
            }
            final BrowserChannel b = browser;
            if (b != null && stage instanceof Setup) {
                // A guest learns the host's format or card pool only here, so its deck list is rebuilt here too
                lobby.relistDecks(b, decks::inTurn);
                lobby.sendState(b);
            }
        });
    }

    private void chatted(final String from, final String text) {
        if (from == null) {
            tell(new ChatLine(null, text, false));
        } else if (isHost) {
            // Lines typed in a browser here already went out through WebHub.say, so relay passes on only desktop and mobile players' lines
            sessions.relay(from, text);
        }
    }

    /** Keeps the host's name as the profile's name too, because a pool's opponents are named to differ from it. */
    private void saveName() {
        final String chosen = name;
        if (isHost && chosen != null) {
            ui.invokeInEdtLater(() -> {
                FModel.getPreferences().setPref(FPref.PLAYER_NAME, chosen);
                FModel.getPreferences().save();
            });
        }
    }

    /** Takes the name this browser asked for, unless the name has a problem. A guest waiting for a name then takes its seat. */
    private void rename(final BrowserChannel channel, final String wanted, final Integer face, final Integer back) {
        final String problem = nameProblem(wanted);
        if (problem != null) {
            channel.send(error(problem));
            return;
        }
        netLog.info("{} takes the name {}.", label(), LogSafe.forLog(wanted.trim()));
        name = wanted.trim();
        saveName();
        if (face != null) {
            avatar = face;
        }
        if (back != null) {
            sleeve = back;
        }
        ui.invokeInEdtLater(this::applyChosenAvatar);
        channel.send(hello());
        sessions.announcePresence();
        joinHostGame();
    }

    /** Puts the avatar chosen on the start page on this session's seat, once it has a seat. A guest's remembered sleeve goes on it too. */
    private void applyChosenAvatar() {
        final Integer face = avatar;
        final Integer back = sleeve;
        final int seat = local.webSeat();
        if (seat < 0 || !(stage instanceof Setup)) {
            return;
        }
        if (face != null) {
            lobby.setAvatar(seat, face);
        }
        // A guest's seat starts with the host's sleeve, because the netplay login reads the host's preferences
        if (back != null && !isHost) {
            lobby.setSleeve(seat, back);
        }
    }

    /** Why a name cannot be this player's, or null if it can. */
    private String nameProblem(final String wanted) {
        final String trimmed = wanted == null ? "" : wanted.trim();
        if (trimmed.isEmpty()) {
            return Localizer.getInstance().getMessage("lblWebSessionNameEmpty");
        }
        if (trimmed.length() > MAX_NAME_LENGTH) {
            return Localizer.getInstance().getMessage("lblWebDeckStoreNameTooLong", MAX_NAME_LENGTH);
        }
        if (sessions.nameTaken(trimmed, this)) {
            return Localizer.getInstance().getMessage("lblWebSessionNameTaken", trimmed);
        }
        return null;
    }

    void applySeat(final BrowserChannel channel, final SetSeat seat) {
        // The name on the player's own seat is the name they play under, so it follows the same rules as the first name they chose
        if (seat.name() != null && seat.index() == local.webSeat()) {
            final String problem = nameProblem(seat.name());
            if (problem != null) {
                // Match setup has no line for errors, and the seat keeps its old name, so a notice is enough
                channel.send(new Notice(Localizer.getInstance().getMessage("lblWebSessionNameNotChanged"), problem, false));
            } else {
                name = seat.name().trim();
                saveName();
                lobby.setName(seat.index(), name);
            }
        } else if (seat.name() != null) {
            lobby.setName(seat.index(), seat.name());
        }
        if (seat.deck() != null) {
            lobby.setDeck(seat.index(), seat.deck());
        }
        if (seat.avatar() != null && lobby.setAvatar(seat.index(), seat.avatar()) && seat.index() == local.webSeat()) {
            // The avatar on the player's own seat is the one shown for them everywhere else too
            avatar = seat.avatar();
            sessions.announcePresence();
        }
        if (seat.sleeve() != null) {
            lobby.setSleeve(seat.index(), seat.sleeve());
            if (seat.index() == local.webSeat()) {
                sleeve = seat.sleeve();
            }
        }
        if (seat.commander() != null) {
            lobby.setCommander(seat.index(), seat.commander());
        }
        if (seat.aiProfile() != null) {
            lobby.setAiProfile(seat.index(), seat.aiProfile());
        }
    }

    public Hello hello() {
        final Stage now = stage;
        return new Hello(screen(now), now instanceof Playing p && p.spectating(), isHost,
                // Nobody becomes host by arriving, so a browser is offered the host's seat whenever it is free
                !isHost && sessions.hostSeatFree(), needsHostPassword(),
                // A game with no invited players has nobody to talk to, so the browser hides the chat completely
                invited(now) || !isHost,
                playerName(),
                // Seat 0 is the player and seat 1 the opponent, as in the desktop lobby's saved choices
                seatIndices(FPref.UI_AVATARS), seatIndices(FPref.UI_SLEEVES),
                SkinSprites.avatarCount(), SkinSprites.sleeveCount(), DeckCatalog.savedSleeveArt(),
                now instanceof Event e ? e.pool() : null,
                now instanceof Event e ? e.kind() : null, limited.draft() != null || (now instanceof Setup && eventSeat.drafting()),
                now instanceof InCampaign m ? m.mode() : null,
                // The open save is named during its matches too, so the result screen knows which save's ending it shows
                now instanceof InCampaign c ? c.save() : now instanceof Playing p && p.back() instanceof InCampaign c ? c.save() : null,
                // The jar's manifest holds the version, so a server run from classes has none
                WebSession.class.getPackage().getImplementationVersion(),
                ProtocolTypes.fingerprint(),
                // The menu's volume slider and music need the settings before any match sends them with its controls
                Options.values(settings), Tournament.Settings.DEFAULT, number);
    }

    private static Screen screen(final Stage stage) {
        if (stage instanceof Opening) {
            return Screen.opening;
        }
        if (stage instanceof Setup) {
            return Screen.setup;
        }
        if (stage instanceof Event) {
            return Screen.event;
        }
        if (stage instanceof InCampaign) {
            return Screen.campaign;
        }
        if (stage instanceof Tourney) {
            return Screen.tourney;
        }
        if (stage instanceof Puzzles) {
            return Screen.puzzles;
        }
        if (stage instanceof Gauntlets) {
            return Screen.gauntlets;
        }
        return stage instanceof Playing ? Screen.playing : Screen.menu;
    }

    /** The draft this browser picks in: its own draft against the computer, or its seat's draft while the table drafts. */
    private Draft draft() {
        final OfflineDraft offline = limited.draft();
        return offline != null ? offline : stage instanceof Setup ? eventSeat.draft() : null;
    }

    /** Starts a match that a campaign built, over netplay. Leaving it returns to the campaign's page. failed undoes the preparation. */
    private void startCampaignMatch(final InCampaign back, final Consumer<WebGuiGame> start, final Runnable failed, final Consumer<GameView> gameOver) {
        final boolean started = playAlone(back, false, start, () -> {
            final HostedMatch match = local.hostedMatch();
            gameOver.accept(match == null ? null : match.getGameView());
        });
        if (!started) {
            try {
                failed.run();
            } finally {
                campaigns.show();
            }
        }
    }

    /**
     * Plays a match that a game mode built, over netplay. start starts it at a table of its own, and leaving it returns to back, the
     * page the browser is on. False when the match did not start. The browser is then back on that page and has been told why.
     */
    public boolean playAlone(final Stage back, final boolean spectating, final Consumer<WebGuiGame> start, final Runnable gameOver) {
        final Playing playing = new Playing(new WebGuiGame(settings), false, spectating, back);
        if (!move(back, playing)) {
            playing.gui().close();
            return false;
        }
        attach(playing.gui());
        playing.gui().onGameOver(gameOver);
        try {
            start.accept(playing.gui());
            return true;
        } catch (final RuntimeException | Error ex) {
            netLog.error(ex, "Could not start the match");
            local.endMatch();
            move(playing, back);
            tell(error(Localizer.getInstance().getMessage("lblWebSessionMatchFailed", String.valueOf(ex.getMessage()))));
            return false;
        }
    }

    static boolean invited(final Stage stage) {
        if (stage instanceof Setup s) {
            return s.invited();
        }
        return stage instanceof Playing p && p.invited();
    }

    private static List<Integer> seatIndices(final FPref pref) {
        return List.of(NetplaySeat.storedIndex(pref, 0), NetplaySeat.storedIndex(pref, 1));
    }

    public static ErrorMessage error(final String message) {
        return new ErrorMessage(message);
    }

    private void start(final BrowserChannel channel, final Start msg) {
        if (!isHost) {
            channel.send(error(Localizer.getInstance().getMessage("lblWebSessionHostStarts")));
            return;
        }
        final Stage from = stage;
        if (!(from instanceof Setup setup)) {
            channel.send(error(Localizer.getInstance().getMessage("lblWebSessionNoLobby")));
            return;
        }
        if (lobby.tournament().isOn()) {
            tournament.startAtTable(channel, setup);
            return;
        }
        final List<String> problems = lobby.problems();
        if (!problems.isEmpty()) {
            channel.send(error(problems.get(0)));
            return;
        }
        // Saves the seats' looks and the host's name, so HostedMatch does not ask for a name
        lobby.saveLooks();
        // Prepared before leaving the lobby, so the page stays where it was if the host backs out of the illegal-deck question
        final Runnable begin;
        try {
            begin = local.prepare();
        } catch (final RuntimeException e) {
            netLog.error(e, "Could not start the match");
            channel.send(error(Localizer.getInstance().getMessage("lblWebSessionMatchFailed", String.valueOf(e.getMessage()))));
            return;
        }
        if (begin == null) {
            return;
        }
        final Playing playing = new Playing(setup.gui(), setup.invited(), msg.spectate(), null);
        if (!move(from, playing)) {
            return;
        }
        attach(playing.gui());
        try {
            begin.run();
            if (playing.spectating()) {
                local.spectate();
            }
        } catch (final RuntimeException e) {
            netLog.error(e, "Could not start the match");
            local.endMatch();
            move(playing, new Menu());
            // The table closed with the match, and nothing else tells the guests seated at it
            sessions.hostGameClosed();
            channel.send(error(Localizer.getInstance().getMessage("lblWebSessionMatchFailed", String.valueOf(e.getMessage()))));
        }
    }

    /** Leaves the match: to the pool, campaign, tournament, puzzles or gauntlet it came from, to a new table of the same kind for the host, or to the menu for a guest. */
    public void leave(final String choice) {
        final Stage from = stage;
        if (!(from instanceof Playing playing)) {
            return;
        }
        final BrowserChannel b = browser;
        if (playing.back() != null) {
            tournament.leftMatch();
            if (playing.back() instanceof InCampaign c) {
                campaigns.leavingMatch(c);
            }
            local.endMatch();
            if (playing.back() instanceof InCampaign c) {
                campaigns.left(playing, c, choice);
            } else if (move(from, playing.back()) && b != null) {
                if (playing.back() instanceof Tourney || playing.back() instanceof Gauntlets) {
                    tournament.resend(b);
                } else if (playing.back() instanceof Puzzles) {
                    puzzles.sendList(b);
                } else {
                    limited.sendLimited(b);
                }
            }
            return;
        }
        if (isHost && b != null) {
            // An event's matches follow one another, so the new table plays the same event's decks
            final ServerGameLobby was = local.hostedLobby();
            final GameLobbyData data = was == null ? null : was.getData();
            final String event = data != null && data.isLimitedMode() ? data.getActiveEventId() : null;
            final GameType type = data == null ? null : data.getLimitedType();
            final boolean decksOnly = data != null && data.isActiveConformance();
            // The new table gets the old table's settings, so a rematch needs no new choices
            final Lobby.Kept kept = event == null ? lobby.keep() : null;
            // Opening the lobby leaves the match and closes it
            openLobby(b, playing.invited(), null);
            if (event != null) {
                lobby.events().playEvent(event, type, decksOnly);
                lobby.relistDecks(b, decks::inTurn);
            } else if (kept != null) {
                restoreTable(b, kept);
            }
        } else if (move(from, new Menu())) {
            local.endMatch();
            joinHostGame();
        }
    }

    /** Releases this browser's match and seat without stopping the process. */
    void shutdown() {
        tournament.close();
        closeGui();
        local.shutdown();
    }

    /** Each GUI holds its own thread, so a closing session must close its GUI. */
    private synchronized void closeGui() {
        final WebGuiGame gui = guiOf(stage);
        stage = new Menu();
        if (gui != null) {
            gui.close();
        }
    }

    private final class CampaignHost implements CampaignSession.Session {
        @Override
        public boolean hosting() {
            return isHost;
        }

        @Override
        public Stage stage() {
            return stage;
        }

        @Override
        public boolean move(final Stage from, final Stage next) {
            return WebSession.this.move(from, next);
        }

        @Override
        public void tell(final Record message) {
            WebSession.this.tell(message);
        }

        @Override
        public Record hello() {
            return WebSession.this.hello();
        }

        @Override
        public BrowserChannel browser() {
            return browser;
        }

        @Override
        public DeckWorkspace decks() {
            return decks;
        }

        @Override
        public WebGuiBase ui() {
            return ui;
        }

        @Override
        public String playerName() {
            return WebSession.this.playerName();
        }

        @Override
        public int avatarIndex() {
            return WebSession.this.avatarIndex();
        }

        @Override
        public NetplaySeat local() {
            return local;
        }

        @Override
        public void startMatch(final InCampaign back, final Consumer<WebGuiGame> start, final Runnable failed, final Consumer<GameView> gameOver) {
            // A match is started on the host UI thread, like a table's match. The campaign's code waits for it
            ui.invokeInEdtAndWait(() -> startCampaignMatch(back, start, failed, gameOver));
        }

        @Override
        public boolean startDraft(final BoosterDraft draft, final DraftOwner owner) {
            return limited.startDraft(draft, owner);
        }
    }
}
