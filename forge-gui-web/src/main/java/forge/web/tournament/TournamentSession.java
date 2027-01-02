package forge.web.tournament;

import forge.LobbyPlayer;
import forge.deck.Deck;
import forge.deck.DeckGroup;
import forge.game.player.RegisteredPlayer;
import forge.gamemodes.limited.LimitedMatch;
import forge.gamemodes.match.HostedMatch;
import forge.gamemodes.match.PreparedMatch;
import forge.gamemodes.net.EventFormat;
import forge.gamemodes.net.server.ServerGameLobby;
import forge.gamemodes.tournament.Tournament;
import forge.gamemodes.tournament.Tournament.BetweenRounds;
import forge.gamemodes.tournament.Tournament.Settings;
import forge.gamemodes.tournament.TournamentField;
import forge.gamemodes.tournament.TournamentRunner;
import forge.gamemodes.tournament.TournamentSaves;
import forge.gamemodes.tournament.TournamentSaves.Listed;
import forge.gamemodes.tournament.TournamentSaves.SaveFile;
import forge.gamemodes.tournament.TournamentView;
import forge.gamemodes.tournament.TournamentView.Standing;
import forge.gamemodes.tournament.system.TournamentPairing;
import forge.player.GamePlayerUtil;
import forge.player.LobbyPlayerHuman;
import forge.util.IHasForgeLog;
import forge.util.Localizer;
import forge.web.WebGuiBase;
import forge.web.WebSession;
import forge.web.WebSession.Event;
import forge.web.WebSession.Gauntlets;
import forge.web.WebSession.Setup;
import forge.web.WebSession.Stage;
import forge.web.WebSession.Tourney;
import forge.web.deck.DeckFacts;
import forge.web.deck.DeckStore;
import forge.web.deck.DeckWorkspace;
import forge.web.deck.LegalityScope;
import forge.web.limited.OfflinePools;
import forge.web.lobby.Lobby;
import forge.web.match.NetplaySeat;
import forge.web.protocol.BrowserChannel;
import forge.web.protocol.Commands;
import forge.web.protocol.Commands.Handler;
import forge.web.protocol.FromBrowser.MatchAction;
import forge.web.protocol.FromBrowser.Plain;
import forge.web.protocol.FromBrowser.TourneyDelete;
import forge.web.protocol.FromBrowser.TourneyLoad;
import forge.web.protocol.FromBrowser.TourneyMatch;
import forge.web.protocol.FromBrowser.TourneyRename;
import forge.web.protocol.FromBrowser.TourneyStart;
import forge.web.protocol.ToBrowser.PoolRun;
import forge.web.protocol.ToBrowser.TourneyGauntlet;
import forge.web.protocol.ToBrowser.TourneyMessage;
import forge.web.protocol.ToBrowser.TourneySave;
import forge.web.protocol.ToBrowser.TourneySaves;
import forge.web.protocol.ToBrowser.TourneyState;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/** One session's tournament against the computer: a saved pool's decks, the AI seats at a table, or a gauntlet. Its {@link TournamentRunner} runs the matches. */
public final class TournamentSession implements IHasForgeLog {
    /** The player's entrant, and the player's seat. */
    private static final int PLAYER = 0;

    private final WebSession session;
    private final WebGuiBase ui;
    private final Lobby lobby;
    private final DeckWorkspace decks;
    private final NetplaySeat local;
    /** The open tournament, or null. Only the host UI thread opens or closes one. */
    private volatile Open open;

    public TournamentSession(final WebSession session, final WebGuiBase ui, final Lobby lobby, final DeckWorkspace decks, final NetplaySeat local) {
        this.session = session;
        this.ui = ui;
        this.lobby = lobby;
        this.decks = decks;
        this.local = local;
    }

    public static final Commands<TournamentSession> COMMANDS = new Commands<TournamentSession>()
            // The pool's tournament is chosen on the deck thread, so a start first waits for a choice sent before it
            .on(TourneyStart.class, host((o, ch, c) -> o.decks.inTurn(() -> o.ui.invokeInEdtLater(() -> o.start(ch, c)))))
            .on(TourneyLoad.class, host((o, ch, c) -> o.ui.invokeInEdtLater(() -> o.load(ch, c.id()))))
            .on(Plain.tourneyEnd, host((o, ch, c) -> o.ui.invokeInEdtLater(o::end)))
            .on(Plain.tourneyReady, host((o, ch, c) -> o.ui.invokeInEdtLater(() -> o.ready(ch))))
            .on(Plain.tourneyNext, host((o, ch, c) -> o.ui.invokeInEdtLater(() -> o.next(ch))))
            .on(Plain.tourneyEdit, host((o, ch, c) -> o.decks.inTurn(() -> o.edit(ch))))
            .on(Plain.tourneySimulateAll, host((o, ch, c) -> o.withRunner(r -> r.queueRound(false))))
            .on(Plain.tourneyWeighted, host((o, ch, c) -> o.withRunner(TournamentRunner::finishWeighted)))
            .on(TourneyMatch.class, host((o, ch, c) -> o.withRunner(r -> matchAction(r, c))))
            // Every save is read and replayed for the list
            .on(Plain.tourneySaves, host((o, ch, c) -> o.decks.inTurn(() -> ch.send(saves()))))
            .on(TourneyRename.class, host((o, ch, c) -> o.ui.invokeInEdtLater(() -> {
                o.rename(c.id(), c.name().trim());
                o.decks.inTurn(() -> ch.send(saves()));
            })))
            .on(TourneyDelete.class, host((o, ch, c) -> o.decks.inTurn(() -> {
                final Open now = o.open;
                if (now == null || !c.id().equals(now.id)) {
                    TournamentSaves.delete(TournamentSaves.save(c.id()));
                }
                ch.send(saves());
            })));

    /** The saved tournaments are the host's, and a guest's page has no tournaments. */
    private static <T extends Record> Handler<TournamentSession, T> host(final Handler<TournamentSession, T> handler) {
        return (o, ch, c) -> {
            if (o.session.hosting()) {
                handler.run(o, ch, c);
            }
        };
    }

    /** An open tournament and the file it saves to. back is the page its matches return to: a table's tournament page, a pool's page, or a gauntlet's. */
    private final class Open implements TournamentRunner.Host {
        private final String id;
        private final Stage back;
        private final File file;
        private final TournamentRunner runner;
        /** Null unless it is a gauntlet from the gauntlets page. */
        private TourneyGauntlet gauntlet;
        /** The player's deck as last edited, while the tournament does not allow it. Otherwise null, and the tournament has the edited deck. */
        private volatile Deck refused;
        /** Whether a match is on screen. One that did not start is not a match the player left. */
        private volatile boolean playing;
        /** Whether the save was deleted, so that it is not written again. Another pool may have the folder by then. */
        private boolean deleted;

        private Open(final TournamentField field, final Stage back, final String id, final File file) {
            this.id = id;
            this.back = back;
            this.file = file;
            runner = new TournamentRunner(field, this);
        }

        @Override
        public void open(final TournamentPairing pairing) {
            ui.invokeInEdtLater(() -> {
                if (open == this && !playOnScreen(pairing)) {
                    runner.failedToOpen(pairing);
                }
            });
        }

        // Synchronized so that an older save cannot overwrite a newer one
        @Override
        public synchronized void save() {
            if (!deleted) {
                TournamentSaves.write(file, runner.field());
            }
        }

        private synchronized void delete() {
            if (!deleted) {
                deleted = true;
                TournamentSaves.delete(file);
            }
        }

        private synchronized boolean isDeleted() {
            return deleted;
        }

        /** Why the player may not play this deck next, or null. One illegal deck may replace another, which the host allowed at the start. */
        private String change(final Deck deck) {
            final TournamentField field = runner.field();
            final String illegal = DeckFacts.problem(deck, field.format(), field.cardPool());
            if (illegal != null && DeckFacts.problem(field.deck(PLAYER), field.format(), field.cardPool()) == null) {
                return Localizer.getInstance().getMessage("lblWebSessionYourDeck", illegal);
            }
            return field.change(PLAYER, deck) ? null : Localizer.getInstance().getMessage("lblWebTourneyDeckChangeRefused");
        }

        /** Takes a table tournament's deck from the editor after each edit. A deck part way through a swap is refused until the swap is done. */
        private void edited(final Deck deck) {
            refused = change(deck) == null ? null : deck;
            if (refused == null && open == this) {
                save();
            }
        }

        @Override
        public void changed() {
            if (open == this) {
                send();
            }
        }

        /** Opens the player's own match, or an AI match they watch from its first seat, which the AI plays. */
        private boolean playOnScreen(final TournamentPairing pairing) {
            // The player may have left the tournament's page since they asked for this match
            final Stage page = session.stage();
            if (!back.equals(page)) {
                return false;
            }
            final Tournament t = runner.tournament();
            final boolean watching = !t.hasHuman(pairing);
            final int screen = watching ? t.seats(Tournament.entrants(pairing).get(0)).get(0) : PLAYER;
            playing = session.playAlone(page, watching, gui -> {
                final TournamentField field = runner.field();
                final LobbyPlayer mine = new LobbyPlayerHuman(field.player(screen));
                final List<RegisteredPlayer> players = field.players(pairing, seat -> seat == screen ? mine : GamePlayerUtil.createAiPlayer(field.player(seat), null));
                final RegisteredPlayer me = players.stream().filter(p -> p.getPlayer() == mine).findFirst().orElseThrow();
                final ServerGameLobby table = local.openAlone(session.playerName(), gui);
                if (back instanceof Event) {
                    table.setLimitedType(field.format());
                }
                table.getSlot(local.webSeat()).setAiProfile(field.player(screen).aiProfile());
                table.startPrepared(new PreparedMatch(field.rules(), null, players, me), local.webSeat());
                if (watching) {
                    local.spectate();
                }
            }, () -> {
                final HostedMatch match = local.hostedMatch();
                if (match != null) {
                    runner.gameEnded(pairing, match.getMatch());
                }
            });
            return playing;
        }
    }

    private void withRunner(final Consumer<TournamentRunner> command) {
        final Open now = open;
        if (now != null) {
            command.accept(now.runner);
        }
    }

    private static void matchAction(final TournamentRunner runner, final TourneyMatch command) {
        final TournamentPairing pairing = runner.tournament().pairing(command.round(), command.match());
        if (pairing == null || command.action() == null) {
            return;
        }
        if (command.action() == MatchAction.STOP) {
            runner.stop(pairing);
        } else {
            runner.queue(pairing, command.action() == MatchAction.WATCH);
        }
    }

    /** Renames a save. The open tournament is renamed too, because its next save would bring the old name back. */
    private void rename(final String id, final String name) {
        if (name.isEmpty() || name.length() > DeckStore.MAX_NAME) {
            return;
        }
        final Open now = open;
        if (now != null && id.equals(now.id)) {
            now.runner.tournament().rename(name);
            now.save();
            return;
        }
        final File save = TournamentSaves.save(id);
        final SaveFile file = TournamentSaves.read(save);
        if (file != null) {
            TournamentSaves.write(save, file.named(name));
        }
    }

    /** Whether a match of the open tournament is on screen, so it cannot be left for another. */
    public boolean inMatch() {
        final Open now = open;
        return now != null && now.runner.onScreen() != null;
    }

    /** Starts the tournament chosen for a pool in place of any saved for it, because a pool keeps one. */
    private void start(final BrowserChannel channel, final TourneyStart start) {
        if (!session.hosting() || inMatch() || start.pool() == null || !(session.stage() instanceof Event e)) {
            return;
        }
        final DeckGroup group = e.storage().get(start.pool());
        final Settings settings = group == null ? null : OfflinePools.planned(e.kind(), group);
        if (settings == null) {
            return;
        }
        final String illegal = DeckFacts.problem(group.getHumanDeck(), LimitedMatch.resolveGameType(e.type(), group.getHumanDeck()), null);
        final String problem = illegal != null ? Localizer.getInstance().getMessage("lblWebSessionYourDeck", illegal)
                : settings.structure().problem(group.getAiDecks().size() + 1, false);
        if (problem != null) {
            channel.send(WebSession.error(problem));
            return;
        }
        begin(new Open(TournamentField.enterPool(group, e.type(), session.identity(), settings), new Event(e.kind(), start.pool()),
                TournamentSaves.newId(), OfflinePools.tourneySave(e.kind(), group)));
    }

    /** Starts the table's tournament between its seats, then leaves the table for the tournament's page. Runs on the host UI thread. */
    public void startAtTable(final BrowserChannel channel, final Setup setup) {
        final List<String> problems = lobby.problems();
        if (!problems.isEmpty()) {
            channel.send(WebSession.error(problems.get(0)));
            return;
        }
        if (!lobby.allowsDecks()) {
            return;
        }
        lobby.saveLooks();
        // Read before the table closes
        final TournamentField field = lobby.tournament().enter();
        final Tourney back = new Tourney(lobby.keep());
        if (session.tableToTourney(setup, back)) {
            final String id = TournamentSaves.newId();
            begin(new Open(field, back, id, TournamentSaves.save(id)));
        }
    }

    /** Forgets the tournament of a pool that was deleted, or replaced by a new one of its name. One with a match on screen ends when the match is left. */
    public void forgetPool(final EventFormat kind, final String pool) {
        ui.invokeInEdtLater(() -> {
            final Open now = open;
            if (now == null || !now.back.equals(new Event(kind, pool))) {
                return;
            }
            now.delete();
            end();
        });
    }

    /** Opens a table's saved tournament and leaves the table for its page. Runs on the host UI thread. */
    private void load(final BrowserChannel channel, final String id) {
        if (inMatch() || !(session.stage() instanceof Setup setup)) {
            return;
        }
        final File save = TournamentSaves.save(id);
        final TournamentField field = TournamentSaves.load(save);
        if (field == null) {
            channel.send(WebSession.error(Localizer.getInstance().getMessage("lblWebTourneyLoadFailed")));
            return;
        }
        final Tourney table = new Tourney(lobby.keep());
        if (session.tableToTourney(setup, table)) {
            begin(new Open(field, table, id, save));
        }
    }

    /** Opens the unfinished tournament saved for the pool whose page the player opened, if it has one that is not open yet. */
    public void openPool(final BrowserChannel channel) {
        ui.invokeInEdtLater(() -> {
            if (!session.hosting() || inMatch() || !(session.stage() instanceof Event e) || e.pool() == null) {
                return;
            }
            final Open now = open;
            final DeckGroup group = e.storage().get(e.pool());
            if (group == null || now != null && now.back.equals(e)) {
                return;
            }
            final File save = OfflinePools.tourneySave(e.kind(), group);
            if (run(save) == null) {
                return;
            }
            final TournamentField field = TournamentSaves.load(save);
            if (field == null) {
                channel.send(WebSession.error(Localizer.getInstance().getMessage("lblWebTourneyLoadFailed")));
            } else {
                begin(new Open(field, e, TournamentSaves.newId(), save));
            }
        });
    }

    /** Opens a gauntlet's run. Runs on the host UI thread. */
    public void openGauntlet(final Gauntlets page, final TournamentField field, final File save, final TourneyGauntlet gauntlet) {
        final Open next = new Open(field, page, TournamentSaves.newId(), save);
        next.gauntlet = gauntlet;
        begin(next);
    }

    /** Opens a tournament in place of the open one, which stays saved. */
    private void begin(final Open next) {
        final Open was = open;
        open = next;
        send();
        close(was);
        next.save();
        if (next.back instanceof Event) {
            tellPools();
        }
    }

    private static void close(final Open tournament) {
        if (tournament == null) {
            return;
        }
        try {
            tournament.runner.close();
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /** Closes the open tournament, which stays saved, because the session is closing or has lost the host's seat. */
    public void close() {
        ui.invokeInEdtLater(() -> {
            final Open was = open;
            open = null;
            close(was);
        });
    }

    /** Opens the player's deck in the editor between rounds. A pool's is edited in its pool instead. */
    private void edit(final BrowserChannel channel) {
        final Open now = open;
        if (now == null || now.back instanceof Event || inMatch() || now.runner.tournament().settings().between() == BetweenRounds.LOCKED) {
            return;
        }
        final Deck refused = now.refused;
        final TournamentField field = now.runner.field();
        decks.openTournamentDeck(refused != null ? refused : field.deck(PLAYER), now::edited, LegalityScope.of(field.format(), field.cardPool()), channel);
    }

    /** Readies the player for their match. A deck they edited since the last round is taken first, if Between rounds allows the change. */
    private void ready(final BrowserChannel channel) {
        final Open now = open;
        if (now == null || inMatch()) {
            return;
        }
        if (now.runner.tournament().settings().between() != BetweenRounds.LOCKED) {
            final Deck edited = now.back instanceof Event pool ? poolDeck(pool) : now.refused;
            final String problem = edited == null ? null : now.change(edited);
            if (problem != null) {
                channel.send(WebSession.error(problem));
                return;
            }
            now.refused = null;
        }
        now.runner.ready(PLAYER);
        now.save();
    }

    /** Leaves the match on screen and readies the player for their next. An undecided match stays open, because leaving it would lose it. */
    private void next(final BrowserChannel channel) {
        final Open now = open;
        final TournamentPairing shown = now == null ? null : now.runner.onScreen();
        if (shown != null && !now.runner.tournament().undecided().contains(shown)) {
            session.leave(null);
            ready(channel);
        }
    }

    private static Deck poolDeck(final Event pool) {
        final DeckGroup group = pool.storage().get(pool.pool());
        return group == null ? null : group.getHumanDeck();
    }

    /** Leaves the tournament. A table's stays saved and the table is set up again. A pool's is ended, and its save deleted. A gauntlet's stays saved. */
    public void end() {
        final Open now = open;
        if (now == null || inMatch()) {
            return;
        }
        open = null;
        close(now);
        send();
        if (now.back instanceof Tourney table) {
            session.tourneyToTable(table);
        } else if (now.back instanceof Event) {
            now.delete();
            tellPools();
        }
    }

    /** Each pool's row shows how far its tournament is. */
    private void tellPools() {
        decks.inTurn(() -> session.tell(OfflinePools.pools()));
    }

    /** The player left the match on screen, if it is a tournament's. Called before the host's match closes. */
    public void leftMatch() {
        final Open now = open;
        if (now == null || !now.playing) {
            return;
        }
        now.playing = false;
        final TournamentPairing pairing = now.runner.onScreen();
        if (pairing == null) {
            return;
        }
        final HostedMatch match = local.hostedMatch();
        if (match != null) {
            now.runner.gameEnded(pairing, match.getMatch());
        }
        now.runner.left(pairing, PLAYER);
        if (now.isDeleted()) {
            ui.invokeInEdtLater(this::end);
        }
    }

    /** The tables' saved tournaments as the browser lists them, running ones first, then by the day saved. Each is replayed for its progress. */
    public static TourneySaves saves() {
        final List<TourneySave> out = new ArrayList<>();
        for (final Listed s : TournamentSaves.list()) {
            try {
                final TournamentView v = Tournament.fromSaved(s.file().tournament()).view();
                final Standing mine = v.standing(PLAYER);
                out.add(new TourneySave(s.id(), v.name(), v.settings().structure(), v.round(), v.rounds(),
                        v.over(), mine.wins(), mine.losses(), v.place(PLAYER), Objects.requireNonNullElse(s.file().savedOn(), "")));
            } catch (final RuntimeException ex) {
                netLog.warn(ex, "Saved tournament {} could not be replayed", s.id());
            }
        }
        out.sort(Comparator.comparing(TourneySave::over).thenComparing(TourneySave::saved, Comparator.reverseOrder()));
        return new TourneySaves(out);
    }

    /** How far the tournament saved for a pool is, or null if there is none to go on with. */
    public static PoolRun run(final File save) {
        final SaveFile file = TournamentSaves.read(save);
        if (file == null) {
            return null;
        }
        try {
            final TournamentView v = Tournament.fromSaved(file.tournament()).view();
            return v.over() ? null : new PoolRun(v.settings().structure(), v.round(), v.rounds());
        } catch (final RuntimeException ex) {
            netLog.warn(ex, "Saved tournament {} could not be replayed", save);
            return null;
        }
    }

    private TourneyMessage state() {
        final Open now = open;
        final Event pool = now != null && now.back instanceof Event e ? e : null;
        return new TourneyMessage(now == null ? null : new TourneyState(now.id, pool == null ? null : pool.kind(), pool == null ? null : pool.pool(),
                now.runner.view(), now.runner.onScreen() != null, now.runner.field().player(PLAYER).avatar(), now.gauntlet));
    }

    // Synchronized so that an older state cannot reach the browser after a newer one
    private synchronized void send() {
        session.tell(state());
    }

    public synchronized void resend(final BrowserChannel channel) {
        channel.send(state());
    }
}
