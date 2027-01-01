package forge.web.puzzle;

import forge.LobbyPlayer;
import forge.card.CardDb;
import forge.card.CardEdition;
import forge.game.player.RegisteredPlayer;
import forge.game.zone.ZoneType;
import forge.gamemodes.match.HostedMatch;
import forge.gamemodes.match.PreparedMatch;
import forge.gamemodes.net.server.FServerManager;
import forge.gamemodes.net.server.RemoteClientGuiGame;
import forge.gamemodes.net.server.ServerGameLobby;
import forge.gamemodes.puzzle.Puzzle;
import forge.gamemodes.puzzle.PuzzleIO;
import forge.gui.GuiBase;
import forge.item.PaperCard;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.web.WebGuiBase;
import forge.web.WebSession;
import forge.web.WebSession.Menu;
import forge.web.WebSession.Puzzles;
import forge.web.WebSession.Stage;
import forge.web.match.NetplaySeat;
import forge.web.match.WebGuiGame;
import forge.web.protocol.BrowserChannel;
import forge.web.protocol.Commands;
import forge.web.protocol.FromBrowser.Plain;
import forge.web.protocol.FromBrowser.PuzzleStart;
import forge.web.protocol.ToBrowser.PuzzleList;
import forge.web.protocol.ToBrowser.PuzzlePlayed;
import forge.web.protocol.ToBrowser.PuzzleRow;

import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/** One session's puzzles: the list the host picks from, and the match that plays one. */
public final class PuzzleSession {
    /** The zones a puzzle's cards are listed from, in the order they are searched for a picture. */
    private static final List<ZoneType> LISTED = List.of(ZoneType.Hand, ZoneType.Battlefield, ZoneType.Graveyard, ZoneType.Command, ZoneType.Exile);

    private static final Comparator<CardEdition> NEWEST_FIRST = Comparator.comparing(CardEdition::getDate).reversed().thenComparing(CardEdition::getName);

    private final WebSession session;
    private final WebGuiBase ui;
    private final NetplaySeat local;
    /** The puzzles as last listed, which a start picks from. */
    private volatile List<Puzzle> listed = List.of();
    /** The last puzzle started. */
    private volatile Puzzle played;

    public PuzzleSession(final WebSession session, final WebGuiBase ui, final NetplaySeat local) {
        this.session = session;
        this.ui = ui;
        this.local = local;
    }

    public static final Commands<PuzzleSession> COMMANDS = new Commands<PuzzleSession>()
            .on(Plain.puzzlesOpen, (p, ch, c) -> {
                final Stage now = p.session.stage();
                if (p.session.hosting() && now instanceof Menu && p.session.move(now, new Puzzles())) {
                    p.sendList(ch);
                }
            })
            .on(Plain.puzzlesLeave, (p, ch, c) -> {
                final Stage now = p.session.stage();
                if (now instanceof Puzzles) {
                    p.session.move(now, new Menu());
                }
            })
            .on(PuzzleStart.class, (p, ch, s) -> p.ui.invokeInEdtLater(() -> p.start(s.id())));

    /** Reads every puzzle file, which is too slow for a socket thread. */
    public void sendList(final BrowserChannel channel) {
        ui.runBackgroundTask("Puzzles", () -> {
            final List<Puzzle> puzzles = PuzzleIO.loadPuzzles();
            listed = puzzles;
            final Map<Puzzle, CardEdition> sets = new HashMap<>();
            for (final Puzzle p : puzzles) {
                sets.put(p, setOf(p.getFilename()));
            }
            channel.send(new PuzzleList(puzzles.stream()
                    .sorted(Comparator.comparing((Puzzle p) -> sets.get(p), Comparator.nullsLast(NEWEST_FIRST)).thenComparing(Puzzle::getName))
                    .map(p -> row(p, sets.get(p))).toList()));
        });
    }

    /** The set a Possibility Storm puzzle was made for. Only the file name has its code, as in PS_MH31 for the first Modern Horizons 3 puzzle. */
    private static CardEdition setOf(final String filename) {
        if (filename.startsWith("PS_")) {
            for (int end = filename.length(); end > "PS_".length(); end--) {
                final CardEdition set = FModel.getMagicDb().getEditions().get(filename.substring("PS_".length(), end));
                if (set != null) {
                    return set;
                }
            }
        }
        return null;
    }

    private static PuzzleRow row(final Puzzle p, final CardEdition set) {
        final Set<String> cards = new LinkedHashSet<>();
        for (int player = 0; player < 2; player++) {
            for (final ZoneType zone : LISTED) {
                // The opponent's hand is hidden when the puzzle starts
                if (player == 0 || zone != ZoneType.Hand) {
                    cards.addAll(p.getCardNames(player, zone));
                }
            }
        }
        return new PuzzleRow(p.getFilename(), p.getName(), set == null ? null : set.getName(), artOf(cards, set), List.copyOf(cards), p.getDifficulty(),
                p.getGoal(), p.getTurnsLeft(), p.getDescription(), p.getAIName(), p.isHumanControl(), p.getCompleted());
    }

    /** The first card that is not a land, in the puzzle's own set if it was printed there. */
    private static String artOf(final Set<String> cards, final CardEdition set) {
        final CardDb db = FModel.getMagicDb().getCommonCards();
        for (final String name : cards) {
            final PaperCard card = db.getCard(name);
            if (card != null && !card.getRules().getType().isLand()) {
                final PaperCard inSet = set == null ? null : db.getCard(name, set.getCode());
                return (inSet == null ? card : inSet).getImageKey(false);
            }
        }
        return null;
    }

    private void start(final String id) {
        final Stage page = session.stage();
        final Puzzle puzzle = listed.stream().filter(p -> p.getFilename().equals(id)).findFirst().orElse(null);
        if (puzzle != null && page instanceof Puzzles) {
            played = puzzle;
            session.playAlone(page, false, gui -> play(puzzle, gui), () -> { });
        }
    }

    /** Tells a page that reloaded during a puzzle which one is being played. */
    public void resend(final BrowserChannel channel) {
        channel.send(playing(played));
    }

    private static PuzzlePlayed playing(final Puzzle p) {
        return new PuzzlePlayed(row(p, setOf(p.getFilename())), p.getTurns());
    }

    private void play(final Puzzle puzzle, final WebGuiGame gui) {
        session.tell(playing(puzzle));
        final PreparedMatch prepared = Puzzle.prepareMatch();
        final RegisteredPlayer human = prepared.human();
        // The puzzle finds the human by Forge's own player object, so its name and looks are set on that object
        final LobbyPlayer me = human.getPlayer();
        me.setName(session.playerName());
        me.setAvatarIndex(session.avatarIndex());
        me.setSleeveIndex(NetplaySeat.storedIndex(FPref.UI_SLEEVES, 0));

        final ServerGameLobby table = local.openAlone(session.playerName(), gui);
        final int seat = local.webSeat();
        final RemoteClientGuiGame seatGui = (RemoteClientGuiGame) FServerManager.getInstance().getGui(seat);
        final HostedMatch match = GuiBase.getInterface().hostMatch();
        final AtomicBoolean briefed = new AtomicBoolean();
        match.setStartGameHook(() -> {
            puzzle.applyToGame(match.getGame());
            // A restart runs this again, and the player has read the briefing by then
            if (briefed.compareAndSet(false, true)) {
                // Nothing sends the board while the game waits
                seatGui.updateGameView();
                gui.awaitStart();
            }
        });
        match.setEndGameHook(() -> puzzle.savePuzzleSolve(match.getGame().getOutcome().isWinner(me)));
        table.startPrepared(match, prepared, seat);
    }
}
