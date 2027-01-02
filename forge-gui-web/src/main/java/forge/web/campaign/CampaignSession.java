package forge.web.campaign;

import forge.game.GameView;
import forge.gamemodes.limited.BoosterDraft;
import forge.gamemodes.match.PreparedMatch;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.web.WebGuiBase;
import forge.web.WebSession;
import forge.web.WebSession.InCampaign;
import forge.web.WebSession.Menu;
import forge.web.WebSession.Playing;
import forge.web.WebSession.Stage;
import forge.web.deck.DeckWorkspace;
import forge.web.limited.DraftOwner;
import forge.web.match.NetplaySeat;
import forge.web.match.WebGuiGame;
import forge.web.protocol.BrowserChannel;
import forge.web.protocol.CampaignProtocol.*;
import forge.web.protocol.Commands;
import forge.web.protocol.Commands.Handler;
import forge.web.protocol.FromBrowser.Bare;
import forge.web.protocol.FromBrowser.CatalogueQuery;
import forge.web.protocol.FromBrowser.Plain;
import forge.web.protocol.ToBrowser.Notice;

import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** One session's campaign modes. It holds the commands their pages share, the thread they run on, and what they show as the browser moves between pages. */
public final class CampaignSession {
    /** What the campaigns need from the browser's session. */
    public interface Session {
        boolean hosting();

        Stage stage();

        boolean move(Stage from, Stage next);

        void tell(Record message);

        Record hello();

        BrowserChannel browser();

        DeckWorkspace decks();

        WebGuiBase ui();

        String playerName();

        int avatarIndex();

        NetplaySeat local();

        /**
         * Starts a match that a campaign builds. Leaving the match returns to back. start builds the match on the GUI it is played
         * through, and throws if it cannot. gameOver receives each game's end with the host's view of it.
         * failed undoes the preparation, and runs once if the match does not start.
         */
        void startMatch(InCampaign back, Consumer<WebGuiGame> start, Runnable failed, Consumer<GameView> gameOver);

        /** Opens a draft that a campaign built, on the campaign's pages. Returns false when this browser is already in a draft. */
        boolean startDraft(BoosterDraft draft, DraftOwner owner);
    }

    private final Session session;
    /** The modes by the name the browser opens them by. */
    private final Map<String, Campaign> modes;
    /** One thread for the work of every mode that has none of its own, because the campaign model is Forge's own and has no locking. */
    private final Executor work = WebGuiBase.worker("WebCampaign");

    public CampaignSession(final Session session, final Map<String, Campaign> modes) {
        this.session = session;
        this.modes = modes;
    }

    private final Campaign.Host host = new Campaign.Host() {
        @Override
        public boolean hosting() {
            return session.hosting();
        }

        @Override
        public Session session() {
            return session;
        }

        @Override
        public void show() {
            CampaignSession.this.show();
        }

        @Override
        public DeckWorkspace decks() {
            return session.decks();
        }

        @Override
        public void opened(final String save) {
            final Stage from = session.stage();
            if (from instanceof InCampaign c && c.save() == null && session.move(from, new InCampaign(c.mode(), save))) {
                show();
            }
        }

        @Override
        public void startMatch(final String mode, final String save, final Supplier<PreparedMatch> prepare, final Runnable failed) {
            if (!(session.stage() instanceof InCampaign back) || !back.equals(new InCampaign(mode, save))) {
                failed.run();
                return;
            }
            // A game's result belongs to the campaign that started it, wherever the browser is when the result is recorded
            final Campaign campaign = modes.get(mode);
            session.startMatch(back, gui -> {
                final PreparedMatch prepared = prepare.get();
                if (prepared == null) {
                    throw new IllegalStateException("A match is already being played");
                }
                // The game names its winner by this name. The board finds the seat by the session's player name
                prepared.human().getPlayer().setName(session.playerName());
                if (!campaign.keepsLooks()) {
                    prepared.human().getPlayer().setAvatarIndex(session.avatarIndex());
                    prepared.human().getPlayer().setSleeveIndex(NetplaySeat.storedIndex(FPref.UI_SLEEVES, 0));
                }
                final NetplaySeat local = session.local();
                local.openAlone(session.playerName(), gui).startPrepared(prepared, Map.of(prepared.human(), local.webSeat()));
            }, failed, game -> run(() -> {
                final Record result = campaign.gameOver(game);
                if (result != null) {
                    session.tell(result);
                    campaign.resultSent();
                }
            }));
        }

        @Override
        public boolean startDraft(final BoosterDraft draft, final DraftOwner owner) {
            return session.startDraft(draft, new DraftOwner(owner.deckName(), decks -> run(() -> owner.saved().accept(decks)), () -> run(owner.discarded())));
        }
    };

    public void run(final Runnable job) {
        work.execute(job);
    }

    /** A command that works on the open save of a campaign. */
    private interface OpenHandler<T> {
        void run(CampaignSession campaigns, BrowserChannel channel, Campaign campaign, T command);
    }

    /** Runs on the campaign's thread, and only while one of its saves is open. */
    private static <T extends Record> Handler<CampaignSession, T> inOpen(final OpenHandler<T> handler) {
        return (s, ch, command) -> s.run(() -> {
            if (s.session.stage() instanceof InCampaign c && c.save() != null) {
                handler.run(s, ch, s.modes.get(c.mode()), command);
            }
        });
    }

    /** Runs on the campaign's thread while a mode is open, with or without a save. A mode's preferences belong to the process, not to a save. */
    private static <T extends Record> Handler<CampaignSession, T> inMode(final OpenHandler<T> handler) {
        return (s, ch, command) -> s.run(() -> {
            if (s.session.stage() instanceof InCampaign c) {
                handler.run(s, ch, s.modes.get(c.mode()), command);
            }
        });
    }

    /** Sends a mode's answer. A mode without that page has none. */
    private static void send(final BrowserChannel channel, final Record answer) {
        if (answer != null) {
            channel.send(answer);
        }
    }

    /** The commands every mode's pages share. Each mode's own are in its table. */
    public static final Commands<CampaignSession> COMMANDS = new Commands<CampaignSession>()
            // A campaign is Forge's own, with one per process, so only the host may open it
            .on(CampaignOpen.class, (s, ch, o) -> {
                if (s.session.hosting() && s.modes.containsKey(o.mode())) {
                    s.run(() -> s.open(o.mode(), null));
                }
            })
            .on(CampaignLoad.class, (s, ch, l) -> s.run(() -> {
                if (s.session.stage() instanceof InCampaign c) {
                    s.open(c.mode(), l.name());
                }
            }))
            .on(CampaignPlain.campaignLeave, (s, ch, l) -> s.run(() -> {
                final Stage now = s.session.stage();
                if (now instanceof InCampaign c) {
                    if (c.save() != null) {
                        s.open(c.mode(), null);
                    } else if (s.modes.get(c.mode()).mayLeave()) {
                        s.session.move(now, new Menu());
                    }
                }
            }))
            .on(CampaignRename.class, (s, ch, r) -> s.run(() -> s.shelf(ch, campaign -> campaign.rename(r.name(), r.to()))))
            .on(CampaignDelete.class, (s, ch, d) -> s.run(() -> s.shelf(ch, campaign -> {
                campaign.delete(d.name());
                return null;
            })))
            .on(CampaignPlain.rewardClaim, inOpen((s, ch, campaign, c) -> campaign.claim(s.host)))
            .on(CampaignStatsQuery.class, inOpen((s, ch, campaign, q) -> send(ch, campaign.stats(q.scope()))))
            .on(CampaignPlain.campaignPrefs, inMode((s, ch, campaign, c) -> send(ch, campaign.prefs(null))))
            .on(CampaignPref.class, inMode((s, ch, campaign, p) -> send(ch, campaign.prefs(campaign.setPref(p.key(), p.value())))))
            .on(CampaignPlain.trading, inOpen((s, ch, campaign, c) -> send(ch, campaign.trading())))
            .on(Trade.class, inOpen((s, ch, campaign, trade) -> {
                final String problem = campaign.trade(trade.source(), trade.picks());
                if (problem != null) {
                    ch.send(new Notice(problem, null, false));
                }
                // The traded cards may have been on any of the campaign's pages
                campaign.page().forEach(m -> ch.send(m));
                send(ch, campaign.reward());
                send(ch, campaign.trading());
            }));

    public boolean handles(final Record command) {
        return COMMANDS.handles(command) || modes.values().stream().anyMatch(m -> m.handles(command));
    }

    public void run(final BrowserChannel channel, final Record command) {
        if (COMMANDS.run(this, channel, command)) {
            return;
        }
        for (final Campaign campaign : modes.values()) {
            if (campaign.anywhere(command)) {
                run(() -> campaign.handle(channel, command, null, host));
                return;
            }
        }
        // Every other command from a campaign's pages belongs to the open mode
        run(() -> {
            if (session.stage() instanceof InCampaign c) {
                modes.get(c.mode()).handle(channel, command, c.save(), host);
            }
        });
    }

    /** A deck command. The campaigns take it when it is about their own cards or was made on their pages. Returns whether they took it. */
    public boolean deckCommand(final BrowserChannel channel, final Record command) {
        if (session.stage() instanceof InCampaign c && modes.get(c.mode()).deckCommand(channel, command, host)) {
            return true;
        }
        if (command instanceof CatalogueQuery q && q.source() != null) {
            // A campaign's own cards, which do not need an open deck
            inOpen((s, ch, campaign, c) -> send(ch, campaign.cards(q))).run(this, channel, command);
            return true;
        }
        if (!(session.stage() instanceof InCampaign)) {
            return false;
        }
        // A campaign's collection editor reads and saves the campaign's cards. Only the campaign thread may touch them
        run(() -> DeckWorkspace.COMMANDS.run(session.decks(), channel, command));
        // A deck may have changed size or become playable, and the campaign's pages show both
        if (command instanceof Bare b && b.t() == Plain.editorClose) {
            inOpen((s, ch, campaign, c) -> campaign.page().forEach(m -> ch.send(m))).run(this, channel, command);
        }
        return true;
    }

    /** The browser reconnected at stage now, so what a campaign shows there is sent to it again. */
    public void reconnected(final BrowserChannel channel, final Stage now) {
        if (now instanceof Playing p && p.back() instanceof InCampaign c) {
            modes.get(c.mode()).browserHere(true);
            send(channel, modes.get(c.mode()).result());
        } else if (now instanceof InCampaign) {
            run(this::show);
        }
    }

    /** The browser went away while at stage now. */
    public void disconnected(final Stage now) {
        withMode(now, m -> m.browserHere(false));
    }

    /** Runs action on the mode whose pages or match are open at that stage, if there is one. */
    private void withMode(final Stage now, final Consumer<Campaign> action) {
        if ((now instanceof Playing p ? p.back() : now) instanceof InCampaign c) {
            action.accept(modes.get(c.mode()));
        }
    }

    /** The player is leaving the match that was started from back, and its table is still open. */
    public void leavingMatch(final InCampaign back) {
        modes.get(back.mode()).leavingMatch();
    }

    /** The player left the match that was started from back. choice is the result's button that was pressed, or null. */
    public void left(final Playing from, final InCampaign back, final String choice) {
        // Queued after the last game's result, so the campaign records the game before it is told the match was left
        final Campaign campaign = modes.get(back.mode());
        run(() -> {
            if (session.stage() == from) {
                campaign.left(choice);
                if (session.move(from, back) && session.browser() != null) {
                    show();
                }
            }
        });
    }

    /** Sends what the campaign stage draws: the saved games when no save is open, or the open save's pages and any reward not yet shown. */
    public void show() {
        if (!(session.stage() instanceof InCampaign c)) {
            return;
        }
        final Campaign campaign = modes.get(c.mode());
        if (c.save() == null) {
            final Record saves = campaign.saves();
            if (saves != null) {
                session.tell(saves);
            }
        } else {
            campaign.page().forEach(session::tell);
            final Reward pending = campaign.reward();
            if (pending != null) {
                session.tell(pending);
            }
        }
    }

    /** Opens the pages a campaign shows with no save open, or one save. Reading a save is slow, so this runs as campaign work. */
    private void open(final String mode, final String save) {
        final Stage from = session.stage();
        final Campaign campaign = modes.get(mode);
        if (campaign == null || !(from instanceof Menu || from instanceof InCampaign)) {
            return;
        }
        if (from instanceof InCampaign c && !modes.get(c.mode()).mayLeave()) {
            return;
        }
        session.ui().setAnnouncer((image, message, title) -> withMode(session.stage(), m -> m.announced(image, message, title)));
        session.ui().setCardsSink((title, cards) -> withMode(session.stage(), m -> m.cardsShown(title, cards)));
        campaign.opening(save, host, () -> {
            // The mode may have kept this until the player had gone elsewhere
            if (session.stage() != from) {
                return;
            }
            // A deck from the campaign being left can no longer be built
            session.decks().closeCollectionDeck(session.browser());
            if (session.move(from, new InCampaign(mode, save == null ? null : campaign.open(save)))) {
                show();
            }
        });
    }

    /** Applies a change from the menu of a saved game in the saves list. change returns why it could not be made, or null. */
    private void shelf(final BrowserChannel channel, final Function<Campaign, String> change) {
        if (!session.hosting() || !(session.stage() instanceof InCampaign c) || c.save() != null) {
            return;
        }
        final Campaign campaign = modes.get(c.mode());
        final String problem = change.apply(campaign);
        send(channel, campaign.saves());
        // The hello clears an error left by an earlier change, so the problem is sent after it
        channel.send(session.hello());
        if (problem != null) {
            channel.send(WebSession.error(problem));
        }
    }
}
