package forge.gamemodes.limited;

import java.io.File;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import forge.deck.Deck;
import forge.deck.DeckGroup;
import forge.deck.io.DeckSerializer;
import forge.game.GameType;
import forge.gamemodes.gauntlet.GauntletIO;
import forge.gamemodes.gauntlet.GauntletRun;
import forge.gamemodes.tournament.Tournament.AiMatches;
import forge.gamemodes.tournament.Tournament.BetweenRounds;
import forge.gamemodes.tournament.Tournament.GauntletLoss;
import forge.gamemodes.tournament.Tournament.MatchShape;
import forge.gamemodes.tournament.Tournament.Settings;
import forge.gamemodes.tournament.Tournament.Structure;
import forge.gamemodes.tournament.TournamentField;
import forge.gamemodes.tournament.TournamentSaves;
import forge.gamemodes.tournament.TournamentView;
import forge.gui.util.SOptionPane;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.player.GamePlayerUtil;
import forge.util.Aggregates;
import forge.util.FileUtil;
import forge.util.Localizer;
import forge.util.storage.IStorage;

/** A gauntlet against the AI decks saved with a draft or sealed pool. Its run is saved in the pool's folder, where web keeps a pool's tournament. */
public final class LimitedGauntlet implements GauntletRun.Kept {
    public enum Choice { NEW, RESUME, CANCEL }

    private final GameType mode;
    private final IStorage<DeckGroup> pools;
    private final DeckGroup pool;
    private final File folder;
    private TournamentField run;

    /** mode is Draft or Sealed. The pool must have AI decks. */
    public LimitedGauntlet(final GameType mode, final Deck humanDeck) {
        this.mode = mode;
        pools = LimitedMatch.getPools(mode);
        pool = pools.get(humanDeck.getName());
        folder = new File(pools.getFullPath(), pool.getBestFileName());
        final TournamentField saved = TournamentSaves.load(saveFile());
        // On Windows, pools whose names differ only in case share a folder
        run = saved != null && saved.tournament().view().name().equals(pool.getName()) && isAgainstPool(saved) ? saved : null;
    }

    /** False for a run left by another pool that this one was saved over. */
    private boolean isAgainstPool(final TournamentField saved) {
        return IntStream.range(1, saved.tournament().view().entrants().size())
                .allMatch(seat -> pool.getAiDecks().stream().anyMatch(d -> d.getMain().equals(saved.deck(seat).getMain())));
    }

    /** Asks the player about a tournament the pool has not finished, if there is one. On mobile, do not call it on the GUI thread. */
    public Choice choose() {
        if (run == null || run.tournament().isOver()) {
            return Choice.NEW;
        }
        final Localizer localizer = Localizer.getInstance();
        final TournamentView view = run.tournament().view();
        final String title = localizer.getMessage("lblGauntlet");
        final String cancel = localizer.getMessage("lblCancel");
        if (view.settings().structure() != Structure.GAUNTLET) {
            return SOptionPane.showOptionDialog(localizer.getMessage("lblGauntletReplacesTournament"), title, SOptionPane.WARNING_ICON,
                    List.of(localizer.getMessage("lblReplace"), cancel), 1) == 0 ? Choice.NEW : Choice.CANCEL;
        }
        return switch (SOptionPane.showOptionDialog(localizer.getMessage("lblGauntletInProgress", view.round(), view.rounds()), title,
                SOptionPane.QUESTION_ICON, List.of(localizer.getMessage("lblResume"), localizer.getMessage("lblStartAgain"), cancel))) {
            case 0 -> Choice.RESUME;
            case 1 -> Choice.NEW;
            default -> Choice.CANCEL;
        };
    }

    /** Opens the next match of the run, or of a new one against this many opponents. */
    public void play(final Choice choice, final int opponents) {
        if (choice == Choice.CANCEL || !GauntletRun.canStart()) {
            return;
        }
        if (choice == Choice.NEW) {
            newRun(opponents);
        }
        GauntletRun.start(this);
    }

    /** Starts a new run against the first AI decks, in order. A single opponent is a random one. */
    private void newRun(final int opponents) {
        if (run == null) {
            // A pool is named by its deck, so a renamed folder or an old one can have another name
            FileUtil.ensureDirectoryExists(folder);
            GauntletIO.setRunAside(folder);
        }
        final int all = pool.getAiDecks().size();
        final List<Integer> places = opponents == 1 ? List.of(Aggregates.randomInt(0, all - 1))
                : IntStream.range(0, Math.min(opponents, all)).boxed().collect(Collectors.toList());
        run = TournamentField.enterPool(pool, mode, GamePlayerUtil.getGuiPlayer().getIdentity(),
                new Settings(Structure.GAUNTLET, 0, FModel.getPreferences().getPrefInt(FPref.UI_MATCHES_PER_GAME), AiMatches.WEIGHTED,
                        BetweenRounds.FREE, MatchShape.ONE_V_ONE, GauntletLoss.REPLAYS), places);
        write();
    }

    @Override
    public TournamentField getRun() {
        return run;
    }

    @Override
    public void updateDeck() {
        final DeckGroup now = pools.get(pool.getName());
        if (now == null || !saveFile().isFile() || DeckSerializer.serializeDeck(now.getHumanDeck()).equals(DeckSerializer.serializeDeck(run.deck(0)))) {
            return;
        }
        if (FModel.getLimitedMatch().getDeckProblem(mode, now.getHumanDeck()) != null || !run.change(0, now.getHumanDeck())) {
            GauntletRun.tell("lblGauntletKeepsDeck");
        }
    }

    @Override
    public void save() {
        // The save goes with a pool that is deleted or replaced during a match, and must not come back
        if (saveFile().isFile()) {
            write();
        }
    }

    @Override
    public boolean settle() {
        if (!run.tournament().isOver()) {
            return false;
        }
        TournamentSaves.delete(saveFile());
        return true;
    }

    private void write() {
        TournamentSaves.write(saveFile(), run);
    }

    private File saveFile() {
        return TournamentSaves.poolSave(folder);
    }
}
