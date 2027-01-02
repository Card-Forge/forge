package forge.gamemodes.gauntlet;

import java.io.File;
import java.text.SimpleDateFormat;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.apache.commons.lang3.StringUtils;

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
import forge.util.FileSection;

/** A list of opponents' decks in a folder of its own, and the player's run against them if they started one. */
public final class Gauntlet implements GauntletRun.Kept {
    /**
     * What a gauntlet's details file says about it. Each field is null if the file leaves it out. name is a contest's name, if that is not
     * its folder's. date is a year, a month or a day, such as 2021-10. contest is the folder of the contest that a started gauntlet copies.
     */
    public record Details(String name, String description, String format, String date, String contest) {
        static final Details NONE = new Details(null, null, null, null, null);

        static Details parse(final List<String> lines) {
            final FileSection section = FileSection.parse(FileSection.parseSections(lines).getOrDefault("metadata", List.of()), FileSection.EQUALS_KV_SEPARATOR);
            return new Details(StringUtils.trimToNull(section.get("Name")), StringUtils.trimToNull(section.get("Description")),
                    StringUtils.trimToNull(section.get("Format")), StringUtils.trimToNull(section.get("Date")), StringUtils.trimToNull(section.get("Contest")));
        }

        /** For a run of the contest, whose name is that of its own folder. */
        Details started(final String contestFolder) {
            return new Details(null, description, format, date, contestFolder);
        }

        List<String> lines() {
            final List<String> out = new ArrayList<>(List.of("[metadata]"));
            add(out, "Name", name);
            add(out, "Description", description);
            add(out, "Format", format);
            add(out, "Date", date);
            add(out, "Contest", contest);
            return out;
        }

        private static void add(final List<String> out, final String field, final String value) {
            if (value != null) {
                out.add(field + "=" + value);
            }
        }
    }

    private File folder;
    private final Details details;
    private final List<Deck> decks;
    private TournamentField run;
    private long lastPlayed;

    Gauntlet(final File folder, final Details details, final List<Deck> decks, final TournamentField run) {
        this.folder = folder;
        this.details = details;
        this.decks = decks;
        this.run = run;
        lastPlayed = savedAt();
    }

    /** The folder's name, which names one of the player's gauntlets. A contest is shown by its title. */
    public String getName() {
        return folder.getName();
    }

    public String getTitle() {
        return details.name() == null ? getName() : details.name();
    }

    /** The title followed by its date, such as "Modern Metagame (October 2021)", or the title alone if it has no date. */
    public String getDatedTitle() {
        return details.date() == null ? getTitle() : getTitle() + " (" + longDate(details.date()) + ")";
    }

    private static String longDate(final String date) {
        final String[] language = FModel.getPreferences().getPref(FPref.UI_LANGUAGE).split("-");
        final Locale locale = new Locale(language[0], language[1]);
        try {
            return switch (date.length()) {
                case 7 -> YearMonth.parse(date).format(DateTimeFormatter.ofPattern("LLLL yyyy", locale));
                case 10 -> LocalDate.parse(date).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale));
                default -> date;
            };
        } catch (final DateTimeException ex) {
            return date;
        }
    }

    public Details getDetails() {
        return details;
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

    /** The opponents' decks as the run has them. The folder's can have changed since it started. */
    public static List<Deck> opponents(final TournamentField run) {
        final List<Deck> out = new ArrayList<>();
        for (int seat = 1; seat < run.tournament().view().entrants().size(); seat++) {
            out.add(run.deck(seat));
        }
        return out;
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
    public void newRun(final Deck userDeck, final PlayerIdentity player, final int wins) {
        if (run == null) {
            GauntletIO.setRunAside(folder);
        }
        final int games = FModel.getPreferences().getPrefInt(FPref.UI_MATCHES_PER_GAME);
        final List<PlayerIdentity> players = new ArrayList<>();
        players.add(player);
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

    /** If the run is over, records a contest that was won. Then deletes a quick gauntlet and returns true, and puts any other back to its first opponent. */
    @Override
    public boolean settle() {
        if (run == null || !run.tournament().isOver()) {
            return false;
        }
        if (details.contest() != null && run.tournament().view().champion() == 0) {
            GauntletIO.complete(details.contest());
        }
        if (isQuick()) {
            GauntletIO.delete(this);
            return true;
        }
        newRun(getUserDeck(), run.player(0), 0);
        return false;
    }

    @Override
    public void save() {
        TournamentSaves.write(TournamentSaves.poolSave(folder), run);
        lastPlayed = savedAt();
    }

    @Override
    public String toString() {
        return getDatedTitle() + " (" + decks.size() + " opponents)";
    }
}
