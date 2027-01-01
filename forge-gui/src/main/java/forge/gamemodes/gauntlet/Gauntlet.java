package forge.gamemodes.gauntlet;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Set;

import forge.PlayerIdentity;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.GameType;
import forge.gamemodes.tournament.Tournament;
import forge.gamemodes.tournament.Tournament.AiMatches;
import forge.gamemodes.tournament.Tournament.BetweenRounds;
import forge.gamemodes.tournament.Tournament.Decided;
import forge.gamemodes.tournament.Tournament.GauntletLoss;
import forge.gamemodes.tournament.Tournament.MatchShape;
import forge.gamemodes.tournament.Tournament.Settings;
import forge.gamemodes.tournament.Tournament.Structure;
import forge.gamemodes.tournament.TournamentField;
import forge.gamemodes.tournament.TournamentSaves;
import forge.gamemodes.tournament.system.TournamentPairing;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.player.GamePlayerUtil;

/** A list of opponents' decks in a folder of its own, and the player's run against them if they started one. */
public final class Gauntlet implements GauntletRun.Kept {
    private File folder;
    private final List<Deck> decks;
    private TournamentField run;
    private long lastPlayed;

    Gauntlet(final File folder, final List<Deck> decks, final TournamentField run) {
        this.folder = folder;
        this.decks = decks;
        this.run = run;
        lastPlayed = savedAt();
    }

    public String getName() {
        return folder.getName();
    }

    public File getFolder() {
        return folder;
    }

    void setFolder(final File folder0) {
        folder = folder0;
    }

    /** The opponents' decks, in the order they are played. */
    public List<Deck> getDecks() {
        return decks;
    }

    public boolean isCommander() {
        return decks.stream().anyMatch(d -> d.has(DeckSection.Commander));
    }

    /** Null if the player has not started it. */
    @Override
    public TournamentField getRun() {
        return run;
    }

    /** Null if the player has not started it. */
    public Deck getUserDeck() {
        return run == null ? null : run.deck(0);
    }

    public int getWins() {
        return run == null ? 0 : run.tournament().wins(0);
    }

    /** When the run was last saved, or empty if the player has not started it. */
    public String getLastPlayed() {
        return run == null ? "" : new SimpleDateFormat("MM-dd-yy, H:m").format(new Date(lastPlayed));
    }

    private long savedAt() {
        return run == null ? 0 : TournamentSaves.poolSave(folder).lastModified();
    }

    /** Starts the gauntlet from its first opponent. wins is how many opponents count as already beaten. */
    public void newRun(final Deck userDeck, final int wins) {
        if (run == null) {
            GauntletIO.setRunAside(folder);
        }
        final int games = FModel.getPreferences().getPrefInt(FPref.UI_MATCHES_PER_GAME);
        final List<PlayerIdentity> players = new ArrayList<>();
        players.add(GamePlayerUtil.getGuiPlayer().getIdentity());
        players.addAll(GamePlayerUtil.poolOpponents(TournamentSaves.newId(), decks.size()));
        final List<Deck> entered = new ArrayList<>();
        entered.add(userDeck);
        entered.addAll(decks);
        final boolean commander = isCommander();
        run = TournamentField.enter(getName(),
                new Settings(Structure.GAUNTLET, 0, games, AiMatches.WEIGHTED, BetweenRounds.LOCKED, MatchShape.ONE_V_ONE, GauntletLoss.ENDS),
                players, commander ? GameType.CommanderGauntlet : GameType.Gauntlet, commander ? Set.of(GameType.Commander) : Set.of(), null, entered);
        final Tournament tournament = run.tournament();
        for (int i = 0; i < wins; i++) {
            final TournamentPairing pairing = tournament.pairingOf(0);
            final int place = Tournament.entrants(pairing).indexOf(0);
            final int needed = games / 2 + 1;
            tournament.report(pairing, place, place == 0 ? List.of(needed, 0) : List.of(0, needed), Decided.PLAYED);
        }
        save();
    }

    /** Whether it was generated for one run, so it is deleted when that ends. */
    public boolean isQuick() {
        return getName().matches(GauntletIO.PREFIX_QUICK + "\\d+");
    }

    /** If the run is over, deletes a quick gauntlet and returns true, and puts any other back to its first opponent. */
    @Override
    public boolean settle() {
        if (run == null || !run.tournament().isOver()) {
            return false;
        }
        if (isQuick()) {
            GauntletIO.delete(this);
            return true;
        }
        newRun(getUserDeck(), 0);
        return false;
    }

    @Override
    public void save() {
        TournamentSaves.write(TournamentSaves.poolSave(folder), run);
        lastPlayed = savedAt();
    }

    @Override
    public String toString() {
        return getName() + " (" + decks.size() + " opponents)";
    }
}
