package forge.web.gauntlet;

import forge.deck.Deck;
import forge.deck.DeckType;
import forge.game.GameType;
import forge.gamemodes.gauntlet.Gauntlet;
import forge.gamemodes.gauntlet.GauntletIO;
import forge.gamemodes.gauntlet.GauntletUtil;
import forge.gamemodes.tournament.TournamentSaves;
import forge.model.FModel;
import forge.util.Localizer;
import forge.web.WebGuiBase;
import forge.web.WebSession;
import forge.web.WebSession.Gauntlets;
import forge.web.WebSession.Menu;
import forge.web.WebSession.Stage;
import forge.web.deck.DeckFacts;
import forge.web.deck.DeckWorkspace;
import forge.web.lobby.Lobby;
import forge.web.protocol.BrowserChannel;
import forge.web.protocol.Commands;
import forge.web.protocol.FromBrowser.GauntletDelete;
import forge.web.protocol.FromBrowser.GauntletPlay;
import forge.web.protocol.FromBrowser.GauntletQuick;
import forge.web.protocol.FromBrowser.GauntletRename;
import forge.web.protocol.FromBrowser.GauntletStart;
import forge.web.protocol.FromBrowser.Plain;
import forge.web.protocol.ToBrowser.GauntletList;
import forge.web.protocol.ToBrowser.GauntletOpponent;
import forge.web.protocol.ToBrowser.GauntletRow;
import forge.web.protocol.ToBrowser.TourneyGauntlet;
import forge.web.tournament.TournamentSession;

import java.util.ArrayList;
import java.util.List;

/** One session's gauntlets: the list the host picks from, and the one that is open. {@link TournamentSession} plays its matches. */
public final class GauntletSession {
    private static final int FEWEST_OPPONENTS = 3;
    private static final int MOST_OPPONENTS = 50;

    private final WebSession session;
    private final WebGuiBase ui;
    private final Lobby lobby;
    private final DeckWorkspace decks;
    private final TournamentSession tournament;
    /** The gauntlets as last listed, which a command picks from. Empty once one is opened, because its run changes them. */
    private volatile List<Gauntlet> saved = List.of();
    private volatile List<Gauntlet> contests = List.of();
    /** The last gauntlet opened. Only the host UI thread uses it. */
    private Gauntlet opened;

    public GauntletSession(final WebSession session, final WebGuiBase ui, final Lobby lobby, final DeckWorkspace decks, final TournamentSession tournament) {
        this.session = session;
        this.ui = ui;
        this.lobby = lobby;
        this.decks = decks;
        this.tournament = tournament;
    }

    public static final Commands<GauntletSession> COMMANDS = new Commands<GauntletSession>()
            .on(Plain.gauntletsOpen, (g, ch, c) -> {
                final Stage now = g.session.stage();
                if (g.session.hosting() && now instanceof Menu && g.session.move(now, new Gauntlets(null))) {
                    g.sendList(ch);
                }
            })
            .on(Plain.gauntletsLeave, (g, ch, c) -> g.ui.invokeInEdtLater(() -> g.leave(new Menu())))
            .on(Plain.gauntletClose, (g, ch, c) -> g.ui.invokeInEdtLater(() -> {
                g.leave(new Gauntlets(null));
                g.sendList(ch);
            }))
            .on(GauntletStart.class, (g, ch, s) -> g.ui.invokeInEdtLater(() -> g.start(ch, s)))
            .on(GauntletPlay.class, (g, ch, p) -> g.ui.invokeInEdtLater(() -> g.play(ch, p)))
            .on(GauntletQuick.class, (g, ch, q) -> {
                final Stage asked = g.session.stage();
                g.decks.inTurn(() -> g.quick(ch, q, asked));
            })
            .on(GauntletRename.class, (g, ch, r) -> g.decks.inTurn(() -> g.rename(ch, r)))
            .on(GauntletDelete.class, (g, ch, d) -> g.decks.inTurn(() -> {
                final Gauntlet gauntlet = named(g.saved, d.name());
                if (gauntlet != null && g.listing()) {
                    GauntletIO.delete(gauntlet);
                    g.sendList(ch);
                }
            }));

    /** Reads every gauntlet, unless one is open. Reading a finished run puts it back to its first opponent, and its result may still be on screen. */
    public void sendList(final BrowserChannel channel) {
        decks.inTurn(() -> {
            if (listing()) {
                saved = GauntletIO.list();
                contests = GauntletIO.contests();
                channel.send(new GauntletList(saved.stream().map(g -> row(g, g.getName(), false)).toList(),
                        contests.stream().map(c -> row(c, c.getTitle(), GauntletIO.isCompleted(c))).toList(), quickTypes(), commanderTypes()));
            }
        });
    }

    /** The kinds of deck a quick gauntlet can draw on. An archetype's are built from the deck generation matrix, which loads at startup only when the settings ask for it. */
    private static List<DeckType> quickTypes() {
        final List<DeckType> out = new ArrayList<>(List.of(DeckType.CUSTOM_DECK, DeckType.PRECONSTRUCTED_DECK, DeckType.QUEST_OPPONENT_DECK, DeckType.THEME_DECK,
                DeckType.COLOR_DECK, DeckType.STANDARD_COLOR_DECK, DeckType.MODERN_COLOR_DECK, DeckType.PAUPER_COLOR_DECK));
        if (FModel.isdeckGenMatrixLoaded()) {
            out.addAll(List.of(DeckType.STANDARD_CARDGEN_DECK, DeckType.PIONEER_CARDGEN_DECK, DeckType.HISTORIC_CARDGEN_DECK, DeckType.MODERN_CARDGEN_DECK,
                    DeckType.LEGACY_CARDGEN_DECK, DeckType.VINTAGE_CARDGEN_DECK, DeckType.PAUPER_CARDGEN_DECK));
        }
        return out;
    }

    /** As quickTypes(), for Commander. The player's own decks are offered only if there are some, because an opponent drawn from none is left out. */
    private static List<DeckType> commanderTypes() {
        final List<DeckType> out = new ArrayList<>(List.of(DeckType.PRECON_COMMANDER_DECK, DeckType.RANDOM_COMMANDER_DECK));
        if (FModel.getDecks().getCommander().size() > 0) {
            out.add(0, DeckType.COMMANDER_DECK);
        }
        return out;
    }

    private static List<Deck> opponents(final Gauntlet g) {
        return g.getRun() == null ? g.getDecks() : Gauntlet.opponents(g.getRun());
    }

    private static GauntletRow row(final Gauntlet g, final String name, final boolean completed) {
        final Gauntlet.Details details = g.getDetails();
        final List<Deck> opponents = opponents(g);
        final Deck mine = g.getUserDeck();
        return new GauntletRow(g.getName(), name, details.description(), details.format(), details.date(), DeckFacts.cover(opponents.get(opponents.size() - 1)),
                opponents.stream().map(Deck::getName).toList(), g.isCommander(), completed, g.getWins(), mine == null ? null : mine.getName(),
                mine == null ? null : DeckFacts.colors(mine));
    }

    private boolean listing() {
        return session.stage() instanceof Gauntlets page && page.open() == null;
    }

    private static Gauntlet named(final List<Gauntlet> gauntlets, final String name) {
        return gauntlets.stream().filter(g -> g.getName().equals(name)).findFirst().orElse(null);
    }

    private void leave(final Stage next) {
        if (session.stage() instanceof Gauntlets page && !tournament.inMatch() && session.move(page, next) && page.open() != null) {
            tournament.end();
        }
    }

    private void start(final BrowserChannel channel, final GauntletStart start) {
        final Gauntlet contest = named(contests, start.contest());
        final Deck deck = contest == null || !listing() ? null : deck(channel, start.deck(), contest.isCommander());
        if (deck != null) {
            restart(GauntletIO.startContest(contest, null), deck);
        }
    }

    /** Continues a saved gauntlet, or starts it again with another deck. One that is open can only start again, once its run is lost. */
    private void play(final BrowserChannel channel, final GauntletPlay play) {
        final boolean again = !listing();
        final Gauntlet gauntlet = again ? opened : named(saved, play.name());
        if (gauntlet == null || again && (!(session.stage() instanceof Gauntlets) || !gauntlet.getRun().tournament().isOver() || gauntlet.getWins() == opponents(gauntlet).size())) {
            return;
        }
        final Deck deck = play.deck() == null ? gauntlet.getUserDeck() : deck(channel, play.deck(), gauntlet.isCommander());
        if (deck == null) {
            return;
        }
        if (again || play.deck() != null) {
            restart(gauntlet, deck);
        } else {
            open(gauntlet);
        }
    }

    /** Generating the opponents' decks can take seconds, so only the last step runs on the host UI thread. It is dropped if the player has left the page they asked from. */
    private void quick(final BrowserChannel channel, final GauntletQuick quick, final Stage asked) {
        final List<DeckType> types = new ArrayList<>(quick.types());
        types.retainAll(quick.commander() ? commanderTypes() : quickTypes());
        final Deck deck = types.isEmpty() || !listing() ? null : deck(channel, quick.deck(), quick.commander());
        if (deck == null) {
            return;
        }
        final int count = Math.max(FEWEST_OPPONENTS, Math.min(MOST_OPPONENTS, quick.opponents()));
        final List<Deck> opponents = quick.commander() ? GauntletUtil.commanderDecks(count, types) : GauntletUtil.quickDecks(count, types, null);
        ui.invokeInEdtLater(() -> {
            if (!listing() || session.stage() != asked) {
                return;
            }
            Lobby.saveMatchLength(quick.games());
            final String name = GauntletIO.nextName(quick.commander() ? GauntletIO.PREFIX_COMMANDER : GauntletIO.PREFIX_QUICK);
            restart(GauntletIO.create(name, opponents, quick.commander(), null), deck);
        });
    }

    /** The listed deck with this key. Null if it may not be played, and the player is then told why. */
    private Deck deck(final BrowserChannel channel, final String key, final boolean commander) {
        final Deck deck = lobby.catalog().deck(key);
        final String problem = DeckFacts.problem(deck, commander ? GameType.CommanderGauntlet : GameType.Gauntlet, null);
        if (problem != null) {
            channel.send(WebSession.error(Localizer.getInstance().getMessage("lblWebSessionYourDeck", problem)));
            return null;
        }
        return deck;
    }

    private void restart(final Gauntlet gauntlet, final Deck deck) {
        gauntlet.newRun(deck, session.identity(), 0);
        open(gauntlet);
    }

    private void open(final Gauntlet gauntlet) {
        final Gauntlets page = new Gauntlets(gauntlet.getName());
        if (!(session.stage() instanceof Gauntlets now) || !session.move(now, page)) {
            return;
        }
        opened = gauntlet;
        saved = List.of();
        contests = List.of();
        final Deck mine = gauntlet.getUserDeck();
        tournament.openGauntlet(page, gauntlet.getRun(), TournamentSaves.poolSave(gauntlet.getFolder()),
                new TourneyGauntlet(gauntlet.getName(), gauntlet.getDetails().description(), gauntlet.getDetails().date(), gauntlet.isCommander(), mine.getName(),
                        DeckFacts.colors(mine),
                        opponents(gauntlet).stream().map(d -> new GauntletOpponent(d.getName(), DeckFacts.cover(d))).toList()));
    }

    private void rename(final BrowserChannel channel, final GauntletRename rename) {
        final Gauntlet gauntlet = named(saved, rename.name());
        if (gauntlet == null || !listing()) {
            return;
        }
        final String name = GauntletIO.cleanName(rename.to());
        final String problem = name.isEmpty() ? "lblPleaseSpecifyGauntletName" : GauntletIO.isTaken(name) ? "lblGauntletNameExistsPleasePickAnotherName" : null;
        if (problem != null) {
            channel.send(WebSession.error(Localizer.getInstance().getMessage(problem)));
            return;
        }
        GauntletIO.rename(gauntlet, name);
        sendList(channel);
    }
}
