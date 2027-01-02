package forge.web.limited;

import forge.LobbyPlayer;
import forge.deck.Deck;
import forge.deck.DeckGroup;
import forge.game.GameType;
import forge.game.player.RegisteredPlayer;
import forge.gamemodes.limited.BoosterDraft;
import forge.gamemodes.limited.LimitedMatch;
import forge.gamemodes.net.EventFormat;
import forge.gamemodes.net.server.FServerManager;
import forge.gamemodes.net.server.ServerGameLobby;
import forge.gamemodes.tournament.Tournament.Settings;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.player.LobbyPlayerHuman;
import forge.util.IHasForgeLog;
import forge.util.Localizer;
import forge.util.storage.IStorage;
import forge.web.WebGuiBase;
import forge.web.WebSession;
import forge.web.WebSession.Event;
import forge.web.WebSession.Stage;
import forge.web.deck.DeckCatalog;
import forge.web.deck.DeckFacts;
import forge.web.deck.DeckWorkspace;
import forge.web.deck.DeckStore;
import forge.web.lobby.Lobby;
import forge.web.match.NetplaySeat;
import forge.web.protocol.BrowserChannel;
import forge.web.protocol.Commands;
import forge.web.protocol.FromBrowser.*;
import forge.web.protocol.ToBrowser.*;
import forge.web.tournament.TournamentSession;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** One session's Limited play against the computer: its sealed pools and its draft. */
public final class OfflineLimited implements IHasForgeLog {
    private final WebSession session;
    private final WebGuiBase ui;
    private final Lobby lobby;
    private final DeckWorkspace decks;
    private final NetplaySeat local;
    private final TournamentSession tournament;
    /** Whether a sealed pool is being opened. Opening takes seconds and may wait for an answer from the player. */
    private final AtomicBoolean openingPacks = new AtomicBoolean();
    /** A match seats at most eight players, so a game against several opponents has at most seven. */
    private static final int MOST_OPPONENTS = 7;
    private volatile OfflineDraft draft;
    /** Whom the draft is played for, or null when it is the Limited pages' own. */
    private volatile DraftOwner owner;

    public OfflineLimited(final WebSession session, final WebGuiBase ui, final Lobby lobby, final DeckWorkspace decks, final NetplaySeat local,
            final TournamentSession tournament) {
        this.session = session;
        this.ui = ui;
        this.lobby = lobby;
        this.decks = decks;
        this.local = local;
        this.tournament = tournament;
    }

    public static final Commands<OfflineLimited> COMMANDS = new Commands<OfflineLimited>()
            // Opening and deleting a pool read files, so they run on the deck thread in order with the editor's commands
            .on(PoolEdit.class, (l, ch, e) -> l.decks.inTurn(() -> l.editPool(ch, e.name())))
            .on(PoolDelete.class, (l, ch, d) -> l.decks.inTurn(() -> l.deletePool(ch, d.name())))
            .on(PoolTourney.class, (l, ch, p) -> l.decks.inTurn(() -> l.planTourney(ch, p)))
            .on(SealedCreate.class, OfflineLimited::createSealed)
            .on(DraftStart.class, OfflineLimited::startDraft)
            .on(DraftSave.class, OfflineLimited::saveDraft)
            .on(Plain.draftDiscard, (l, ch, c) -> l.discardDraft())
            // A match is started on the host UI thread, like a table's match
            .on(PoolPlay.class, (l, ch, play) -> l.ui.invokeInEdtLater(() -> l.playPool(ch, play)));

    /** Sends the pools and the setup form's options, which the Limited pages are drawn from. Reading the lists reads files, so it runs as a background task. */
    public void sendLimited(final BrowserChannel channel) {
        ui.runBackgroundTask("Limited", () -> {
            channel.send(OfflinePools.pools());
            channel.send(OfflinePools.options());
            tournament.resend(channel);
        });
    }

    private void editPool(final BrowserChannel channel, final String name) {
        final Event e = session.stage() instanceof Event event ? event : null;
        final DeckGroup group = e == null ? null : e.storage().get(name);
        if (group == null) {
            channel.send(WebSession.error(Localizer.getInstance().getMessage("lblWebSessionNoPool", name)));
            return;
        }
        decks.openPool(group.getHumanDeck(), e.storage(), LimitedMatch.resolveGameType(e.type(), group.getHumanDeck()), channel);
    }

    private void deletePool(final BrowserChannel channel, final String name) {
        final Stage now = session.stage();
        if (!session.hosting() || !(now instanceof Event e)) {
            return;
        }
        if (name.equals(decks.openPoolName())) {
            channel.send(WebSession.error(Localizer.getInstance().getMessage("lblWebSessionClosePoolDeck", name)));
            return;
        }
        synchronized (DeckCatalog.DECKS) {
            if (e.storage().contains(name)) {
                e.storage().delete(name);
            }
        }
        tournament.forgetPool(e.kind(), name);
        if (name.equals(e.pool())) {
            session.move(now, new Event(e.kind(), null));
        }
        channel.send(OfflinePools.pools());
    }

    private void planTourney(final BrowserChannel channel, final PoolTourney choice) {
        if (!session.hosting() || !(session.stage() instanceof Event e)) {
            return;
        }
        final DeckGroup group = e.storage().get(choice.name());
        if (group != null) {
            OfflinePools.plan(e.kind(), group, choice.tourney());
            channel.send(OfflinePools.pools());
        }
    }

    /** Opens a sealed pool as desktop's sealed screen does, then opens its deck in the editor. The check for a name already in use comes first. */
    private void createSealed(final BrowserChannel channel, final SealedCreate create) {
        if (!session.hosting() || !(session.stage() instanceof Event e) || e.kind() != EventFormat.SEALED) {
            return;
        }
        final String name = create.name() == null ? "" : create.name().trim();
        final String problem = DeckStore.nameProblem(name);
        if (problem != null) {
            channel.send(WebSession.error(problem));
            return;
        }
        if (FModel.getDecks().getSealed().contains(name) && !create.replace()) {
            channel.send(new NameTaken(name));
            return;
        }
        // A second request while the first is still opening would pass the name check above and replace the first pool
        if (!openingPacks.compareAndSet(false, true)) {
            channel.send(WebSession.error(Localizer.getInstance().getMessage("lblWebSessionOpeningPacks")));
            return;
        }
        // Opening can wait for an answer from the player, so the results go to whichever browser is attached when it finishes
        ui.runBackgroundTask("Sealed", () -> {
            final DeckGroup group;
            // Freed once the pool is stored, before the browser hears of it, so a replace sent on seeing the editor is not refused
            try {
                group = OfflinePools.create(create, name);
                if (group != null) {
                    OfflinePools.store(EventFormat.SEALED, group, create.tourney());
                    tournament.forgetPool(EventFormat.SEALED, name);
                }
            } catch (final IllegalArgumentException ex) {
                session.tell(WebSession.error(ex.getMessage()));
                return;
            } finally {
                openingPacks.set(false);
            }
            if (group == null) {
                return;
            }
            final Stage now = session.stage();
            if (now instanceof Event) {
                session.move(now, new Event(EventFormat.SEALED, name));
            }
            session.tell(OfflinePools.pools());
            session.tell(new PacksOpened(null, 0, DraftView.boosterImageOf(group.getHumanDeck().getAllCardsInASinglePool().toFlatList())));
            decks.openPool(group.getHumanDeck(), FModel.getDecks().getSealed(), GameType.Sealed, session.browser());
        });
    }

    /** Starts an offline booster draft against the computer, as desktop's Draft screen does. One runs at a time. */
    private void startDraft(final BrowserChannel channel, final DraftStart start) {
        synchronized (session) {
            final Stage now = session.stage();
            if (!session.hosting() || !(now instanceof Event e) || e.kind() != EventFormat.BOOSTER_DRAFT) {
                return;
            }
            if (draft != null) {
                channel.send(WebSession.error(Localizer.getInstance().getMessage("lblWebSessionDraftRunning")));
                return;
            }
            final Supplier<BoosterDraft> make;
            try {
                make = OfflinePools.draft(start);
            } catch (final IllegalArgumentException ex) {
                channel.send(WebSession.error(ex.getMessage()));
                return;
            }
            beginDraft(() -> {
                final BoosterDraft made = make.get();
                made.initializeBoosters();
                return made;
            }, start.tourney(), null);
            session.move(now, new Event(EventFormat.BOOSTER_DRAFT, null));
        }
    }

    private void beginDraft(final Supplier<BoosterDraft> make, final Settings tourney, final DraftOwner keeper) {
        owner = keeper;
        draft = new OfflineDraft(make, session.playerName(), session::tell, problem -> {
            discardDraft();
            session.tell(WebSession.error(problem));
        }, tourney);
    }

    /** Opens a draft that a campaign built, whose packs are dealt. Returns false when a draft is already running. */
    public boolean startDraft(final BoosterDraft dealt, final DraftOwner keeper) {
        synchronized (session) {
            if (draft != null) {
                return false;
            }
            beginDraft(() -> dealt, null, keeper);
        }
        session.tell(session.hello());
        return true;
    }

    /** The draft against the computer that is being played, or null. */
    public OfflineDraft draft() {
        return draft;
    }

    public void resendDraft(final BrowserChannel channel) {
        final OfflineDraft now = draft;
        if (now != null && now.latest() != null) {
            channel.send(now.latest());
        }
    }

    /** Closes this draft. Returns false when it was closed already, so that its owner is told of its end only once. */
    private boolean endDraft(final OfflineDraft ended) {
        synchronized (session) {
            if (ended == null || draft != ended) {
                return false;
            }
            draft = null;
            owner = null;
        }
        ended.close();
        final Stage now = session.stage();
        if (now instanceof Event e) {
            session.move(now, new Event(e.kind(), e.pool()));
        } else {
            session.tell(session.hello());
        }
        return true;
    }

    /** Stops the draft without saving it, as desktop's "quit without saving" does. */
    private void discardDraft() {
        final OfflineDraft running;
        final DraftOwner keeper;
        synchronized (session) {
            running = draft;
            keeper = owner;
        }
        if (endDraft(running) && keeper != null) {
            keeper.discarded().run();
        }
    }

    /** Saves a finished draft as desktop does, then opens its deck. It asks before replacing a draft of the same name. */
    private void saveDraft(final BrowserChannel channel, final DraftSave save) {
        final OfflineDraft draft = this.draft;
        if (!session.hosting() || draft == null || draft.latest() == null || !draft.latest().done()) {
            return;
        }
        final DraftOwner keeper = owner;
        if (keeper != null) {
            saveDraft(draft, keeper.deckName(), group -> {
                if (endDraft(draft)) {
                    keeper.saved().accept(group);
                }
            });
            return;
        }
        final String name = save.name() == null ? "" : save.name().trim();
        final String problem = DeckStore.nameProblem(name);
        if (problem != null) {
            channel.send(WebSession.error(problem));
            return;
        }
        final IStorage<DeckGroup> drafts = OfflinePools.storage(EventFormat.BOOSTER_DRAFT);
        if (drafts.contains(name) && !save.replace()) {
            channel.send(new NameTaken(name));
            return;
        }
        saveDraft(draft, name, group -> {
            OfflinePools.store(EventFormat.BOOSTER_DRAFT, group, draft.tourney());
            tournament.forgetPool(EventFormat.BOOSTER_DRAFT, name);
            endDraft(draft);
            final Stage now = session.stage();
            if (now instanceof Event) {
                session.move(now, new Event(EventFormat.BOOSTER_DRAFT, name));
            }
            session.tell(OfflinePools.pools());
            decks.openPool(group.getHumanDeck(), drafts, LimitedMatch.resolveGameType(GameType.Draft, group.getHumanDeck()), session.browser());
        });
    }

    private void saveDraft(final OfflineDraft draft, final String name, final Consumer<DeckGroup> store) {
        // Run off the draft's own thread, because closing the draft interrupts that thread
        draft.save(name).whenCompleteAsync((group, ex) -> {
            if (ex != null) {
                session.tell(WebSession.error(Localizer.getInstance().getMessage("lblWebSessionDraftSaveFailed", String.valueOf(ex.getMessage()))));
                return;
            }
            store.accept(group);
        });
    }

    /** Plays a pool's deck against one opponent, or several at once. Afterwards it returns to the pool. */
    private void playPool(final BrowserChannel channel, final PoolPlay play) {
        final Event event = session.stage() instanceof Event e ? e : null;
        final DeckGroup group = event == null ? null : event.storage().get(play.name());
        if (!session.hosting() || group == null) {
            return;
        }
        final List<Deck> ai = group.getAiDecks();
        final Deck human = group.getHumanDeck();
        final GameType limitedType = LimitedMatch.resolveGameType(event.type(), human);
        final String illegal = DeckFacts.problem(human, limitedType, null);
        if (illegal != null) {
            channel.send(WebSession.error(Localizer.getInstance().getMessage("lblWebSessionYourDeck", illegal)));
            return;
        }
        if (play.games() == 1 || play.games() == 3 || play.games() == 5) {
            FModel.getPreferences().setPref(FPref.UI_MATCHES_PER_GAME, String.valueOf(play.games()));
            FModel.getPreferences().save();
        }
        final PoolPlayMode mode = play.mode() == null ? PoolPlayMode.one : play.mode();
        final List<Integer> numbers = new ArrayList<>();
        if (mode == PoolPlayMode.several) {
            final int count = Math.min(Math.min(play.count(), MOST_OPPONENTS), ai.size());
            if (event.type() != GameType.Draft || count < 2) {
                channel.send(WebSession.error(Localizer.getInstance().getMessage("lblWebSessionSeveralNeedsDraft")));
                return;
            }
            // Opponents are chosen at random, as on desktop's draft screen
            for (int i = 1; i <= ai.size(); i++) {
                numbers.add(i);
            }
            Collections.shuffle(numbers);
            numbers.subList(count, numbers.size()).clear();
        } else {
            if (play.opponent() < 0 || play.opponent() >= ai.size()) {
                channel.send(WebSession.error(Localizer.getInstance().getMessage("lblWebSessionNoSuchOpponent")));
                return;
            }
            numbers.add(play.opponent() + 1);
        }
        final List<Deck> opponents = numbers.stream().map(n -> ai.get(n - 1)).toList();
        session.playAlone(event, false, gui -> {
            final ServerGameLobby table = local.openAlone(session.playerName(), gui);
            table.setLimitedType(limitedType);
            final int seat = local.webSeat();
            // LimitedMatch starts the match itself, as for desktop's Limited screens
            ui.playSolo(new WebGuiBase.SoloTable(() -> FServerManager.getInstance().getGui(seat), (match, rules, players, me, begin) -> {
                dress(me);
                begin.run();
                table.adopt(match, Map.of(me, table.getSlot(seat)));
            }));
            try {
                FModel.getLimitedMatch().startMatch(event.type(), human, opponents);
            } finally {
                ui.playSolo(null);
            }
        }, () -> { });
    }

    /** Gives the player their name and looks on this browser. */
    private void dress(final RegisteredPlayer me) {
        final LobbyPlayer dressed = new LobbyPlayerHuman(session.identity());
        dressed.setSleeveArtKey(me.getDeck().getSleeveArtKey());
        dressed.setSleeveArtOffset(me.getDeck().getSleeveArtOffset());
        me.setPlayer(dressed);
    }
}
