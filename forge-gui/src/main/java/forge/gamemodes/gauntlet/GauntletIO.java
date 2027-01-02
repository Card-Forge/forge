package forge.gamemodes.gauntlet;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.commons.lang3.StringUtils;

import forge.deck.CardPool;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.deck.io.DeckFileHeader;
import forge.deck.io.DeckSerializer;
import forge.gamemodes.gauntlet.Gauntlet.Details;
import forge.gamemodes.quest.QuestUtil;
import forge.gamemodes.tournament.TournamentField;
import forge.gamemodes.tournament.TournamentSaves;
import forge.localinstance.properties.ForgeConstants;
import forge.player.GamePlayerUtil;
import forge.util.FileSection;
import forge.util.FileUtil;
import forge.util.IHasForgeLog;

/**
 * The folders gauntlets are kept in, one each. A folder holds the opponents' decks, numbered in the order they are played, and the
 * player's run once they start one.
 */
public class GauntletIO implements IHasForgeLog {
    /** Prompt in text field for new (unsaved) built gauntlets. */
    public static final String TXF_PROMPT = "[New Gauntlet]";
    public static final String PREFIX_QUICK = "Quick_";
    public static final String PREFIX_CUSTOM = "Custom_";
    public static final String PREFIX_COMMANDER = "Commander_";

    private static final String SUFFIX_DECK = ".dck";
    private static final String SUFFIX_COMPLETE = ".complete";
    private static final String DETAILS = "gauntlet.txt";
    private static final Pattern DECK_NUMBER = Pattern.compile("^(\\d{1,9})(?!\\d)");
    private static final int MAX_DECK_FILE_NAME = 100;
    /** What a name read from a file can have but a file's or folder's name cannot, including dots that would hide a folder. */
    private static final Pattern UNUSABLE = Pattern.compile("^\\.+|[\\\\/:*?\"<>|\\p{Cntrl}]");

    /** The player's gauntlets. A run found already over is settled first. */
    public static List<Gauntlet> list() {
        final List<Gauntlet> out = new ArrayList<>();
        for (final Gauntlet g : readAll(userDir())) {
            if (!g.settle()) {
                out.add(g);
            }
        }
        return out;
    }

    /** The contests shipped with Forge and the player's own, by title. One of the player's replaces a shipped one with the same folder name. */
    public static List<Gauntlet> contests() {
        final Map<String, Gauntlet> contests = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (final String dir : List.of(ForgeConstants.GAUNTLET_DIR, ForgeConstants.USER_CUSTOM_GAUNTLET_DIR)) {
            readAll(new File(dir)).forEach(g -> contests.put(g.getName(), g));
        }
        final List<Gauntlet> out = new ArrayList<>(contests.values());
        out.sort(Comparator.comparing(Gauntlet::getTitle, String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    private static List<Gauntlet> readAll(final File dir) {
        final File[] folders = dir.listFiles(f -> f.isDirectory() && !f.getName().startsWith("."));
        final List<Gauntlet> out = new ArrayList<>();
        if (folders != null) {
            for (final File folder : folders) {
                final Gauntlet g = read(folder);
                if (g != null) {
                    out.add(g);
                }
            }
        }
        return out;
    }

    /** Null if the folder holds no gauntlet. A file that cannot be read is logged and left out. */
    public static Gauntlet read(final File folder) {
        final File[] files = folder.listFiles((dir, name) -> name.endsWith(SUFFIX_DECK));
        if (files == null) {
            return null;
        }
        Arrays.sort(files, Comparator.comparingInt(GauntletIO::deckNumber).thenComparing(File::getName));
        final List<Deck> decks = new ArrayList<>();
        for (final File f : files) {
            try {
                final Map<String, List<String>> sections = FileSection.parseSections(FileUtil.readFile(f));
                final List<String> header = sections.computeIfAbsent("metadata", s -> new ArrayList<>());
                // The deck's own name comes later in the section, so it replaces this one
                header.add(0, DeckFileHeader.NAME + "=" + StringUtils.removeEnd(f.getName(), SUFFIX_DECK));
                final Deck deck = DeckSerializer.fromSections(sections);
                if (deck.isEmpty()) {
                    guiLog.warn("Gauntlet deck {} has no cards", f);
                } else {
                    decks.add(deck);
                }
            } catch (final RuntimeException ex) {
                guiLog.warn(ex, "Gauntlet deck {} could not be read", f);
            }
        }
        final TournamentField run = TournamentSaves.load(TournamentSaves.poolSave(folder));
        if (decks.isEmpty() && run != null) {
            // The run has its own copies
            decks.addAll(Gauntlet.opponents(run));
        }
        return decks.isEmpty() ? null : new Gauntlet(folder, details(folder), decks, run);
    }

    private static Details details(final File folder) {
        final File file = new File(folder, DETAILS);
        try {
            return file.isFile() ? Details.parse(FileUtil.readFile(file)) : Details.NONE;
        } catch (final RuntimeException ex) {
            guiLog.warn(ex, "Gauntlet details {} could not be read", file);
            return Details.NONE;
        }
    }

    private static int deckNumber(final File f) {
        final Matcher number = DECK_NUMBER.matcher(f.getName());
        return number.find() ? Integer.parseInt(number.group(1)) : Integer.MAX_VALUE;
    }

    /** Makes one of the player's gauntlets, in place of any with the same name. userDeck is null if they have still to choose it. */
    public static Gauntlet create(final String name, final List<Deck> decks, final boolean commander, final Deck userDeck) {
        final File old = find(userDir(), name);
        // Its decks can have changed, so it is no longer a run of its contest
        return create(name, old == null ? Details.NONE : details(old).started(null), decks, commander, userDeck);
    }

    /** Copies a contest into the player's gauntlets, to be played with userDeck, or null if they have still to choose it. */
    public static Gauntlet startContest(final Gauntlet contest, final Deck userDeck) {
        final String name = UNUSABLE.matcher(contest.getTitle()).replaceAll("").trim();
        return create(freeName(name.isEmpty() ? contest.getName() : name), contest.getDetails().started(contest.getName()), contest.getDecks(),
                contest.isCommander(), userDeck);
    }

    private static Gauntlet create(final String name, final Details details, final List<Deck> decks, final boolean commander, final Deck userDeck) {
        try {
            return write(userDir(), name, details, decks, commander, userDeck, 0, 0);
        } catch (final IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /** lastPlayed dates the run, or is 0 for now. */
    static Gauntlet write(final File dir, final String name, final Details details, final List<Deck> decks, final boolean commander, final Deck userDeck,
            final int wins, final long lastPlayed) throws IOException {
        // A crash part-way through must not leave half a gauntlet under its real name
        final File temp = new File(dir, "." + name + ".tmp");
        FileUtil.deleteDirectory(temp);
        FileUtil.ensureDirectoryExists(temp);
        final List<Deck> written = new ArrayList<>();
        for (final Deck d : decks) {
            // The copy fills in fields that a deck from an old file lacks
            final Deck deck = new Deck(d);
            if (!commander) {
                deck.putSection(DeckSection.Commander, new CardPool());
            }
            written.add(deck);
            FileUtil.replaceFile(new File(temp, deckFileName(written.size(), deck)), String.join("\n", DeckSerializer.serializeDeck(deck)));
        }
        if (!details.equals(Details.NONE)) {
            FileUtil.replaceFile(new File(temp, DETAILS), String.join("\n", details.lines()));
        }
        final Gauntlet gauntlet = new Gauntlet(temp, details, written, null);
        if (userDeck != null) {
            gauntlet.newRun(userDeck, GamePlayerUtil.getGuiPlayer().getIdentity(), wins);
            if (lastPlayed > 0) {
                TournamentSaves.poolSave(temp).setLastModified(lastPlayed);
            }
        }
        final File old = find(dir, name);
        final File aside = new File(dir, "." + name + ".old");
        if (old != null) {
            // Moved whole, as deleting it can stop half-way at a file that is open
            FileUtil.deleteDirectory(aside);
            FileUtil.moveOver(old.toPath(), aside.toPath());
        }
        final File folder = new File(dir, name);
        FileUtil.moveOver(temp.toPath(), folder.toPath());
        FileUtil.deleteDirectory(aside);
        gauntlet.setFolder(folder);
        return gauntlet;
    }

    private static String deckFileName(final int number, final Deck deck) {
        final String name = UNUSABLE.matcher(deck.getName()).replaceAll("").trim();
        return String.format(Locale.ROOT, "%02d %s", number, StringUtils.left(name, MAX_DECK_FILE_NAME)).trim() + SUFFIX_DECK;
    }

    /** Keeps a save that is damaged or belongs to another pool as a .bak file, out of the way of a new run. */
    public static void setRunAside(final File folder) {
        final File save = TournamentSaves.poolSave(folder);
        if (!save.isFile()) {
            return;
        }
        try {
            FileUtil.moveOver(save.toPath(), new File(folder, freeName(folder, save.getName() + ".bak")).toPath());
        } catch (final IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /** Does nothing if the gauntlet is gone, as a quick one can be before a list shows it. */
    public static void rename(final Gauntlet gauntlet, final String name) {
        if (!gauntlet.getFolder().isDirectory()) {
            return;
        }
        final File folder = new File(gauntlet.getFolder().getParentFile(), name);
        try {
            FileUtil.moveOver(gauntlet.getFolder().toPath(), folder.toPath());
        } catch (final IOException ex) {
            throw new UncheckedIOException(ex);
        }
        gauntlet.setFolder(folder);
    }

    /** Whether the player has won a run of this contest. */
    public static boolean isCompleted(final Gauntlet contest) {
        return completion(contest.getName()).isFile();
    }

    static void complete(final String contestFolder) {
        try {
            FileUtil.writeFile(completion(contestFolder), "");
        } catch (final RuntimeException ex) {
            guiLog.warn(ex, "Gauntlet contest {} could not be recorded as completed", contestFolder);
        }
    }

    private static File completion(final String contestFolder) {
        return new File(userDir(), contestFolder + SUFFIX_COMPLETE);
    }

    public static void delete(final Gauntlet gauntlet) {
        FileUtil.deleteDirectory(gauntlet.getFolder());
    }

    /** The part of a typed name that can name a folder. It can be empty. */
    public static String cleanName(final String typed) {
        return QuestUtil.cleanString(typed).trim();
    }

    public static boolean isTaken(final String name) {
        return find(userDir(), name) != null;
    }

    private static File find(final File dir, final String name) {
        final File[] found = dir.listFiles((d, n) -> n.equalsIgnoreCase(name));
        return found == null || found.length == 0 ? null : found[0];
    }

    /** The name, with a number added if it is taken. */
    public static String freeName(final String name) {
        return freeName(userDir(), name);
    }

    /** The name, with a number added if dir already has it. */
    public static String freeName(final File dir, final String name) {
        String free = name;
        for (int i = 2; find(dir, free) != null; i++) {
            free = name + " " + i;
        }
        return free;
    }

    /** The prefix with the first number that is not taken. */
    public static String nextName(final String prefix) {
        final File dir = userDir();
        int i = 1;
        while (find(dir, prefix + i) != null) {
            i++;
        }
        return prefix + i;
    }

    private static File userDir() {
        final File dir = new File(ForgeConstants.USER_GAUNTLET_DIR);
        FileUtil.ensureDirectoryExists(dir);
        GauntletData.convertOld(dir);
        return dir;
    }
}
