package forge.gamemodes.tournament;

import java.io.File;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import com.google.gson.Gson;

import forge.localinstance.properties.ForgeConstants;
import forge.util.FileUtil;
import forge.util.IHasForgeLog;

/**
 * The tournaments kept between sessions, one file each in the tournament folder. The files are JSON, because the tournament's
 * saved form is made of records, which XStream cannot read back.
 */
public final class TournamentSaves implements IHasForgeLog {
    private static final Gson GSON = new Gson();
    private static final String SUFFIX = ".json";

    private TournamentSaves() {
    }

    /** A kept tournament. source finds the player's deck again: a pool's name, or the key of a constructed deck. savedOn is the day it was last saved. */
    public record SaveFile(Tournament.Saved tournament, TournamentDecks.Saved decks, String source, String savedOn) {
        public SaveFile(final Tournament.Saved tournament, final TournamentDecks.Saved decks, final String source) {
            this(tournament, decks, source, LocalDate.now().toString());
        }

        public SaveFile named(final String name) {
            return new SaveFile(tournament.named(name), decks, source, savedOn);
        }
    }

    public record Listed(String id, SaveFile file) { }

    public static String newId() {
        return Long.toString(System.currentTimeMillis(), Character.MAX_RADIX);
    }

    /** Every save that can be read. One that cannot is logged and left out. */
    public static List<Listed> list() {
        final File[] files = dir().listFiles((d, n) -> n.endsWith(SUFFIX));
        final List<Listed> out = new ArrayList<>();
        if (files != null) {
            for (final File f : files) {
                final String id = f.getName().substring(0, f.getName().length() - SUFFIX.length());
                if (isId(id)) {
                    final SaveFile file = read(id);
                    if (file != null) {
                        out.add(new Listed(id, file));
                    }
                }
            }
        }
        return out;
    }

    public static synchronized SaveFile read(final String id) {
        final File f = file(id);
        if (!f.isFile()) {
            return null;
        }
        try {
            final SaveFile file = GSON.fromJson(FileUtil.readFileToString(f), SaveFile.class);
            // Gson leaves out what a file lacks instead of refusing it
            if (file != null && file.tournament() != null && file.decks() != null) {
                return file;
            }
            guiLog.warn("Saved tournament {} is incomplete", id);
        } catch (final RuntimeException ex) {
            guiLog.warn(ex, "Saved tournament {} could not be read", id);
        }
        return null;
    }

    public static synchronized void write(final String id, final SaveFile file) {
        FileUtil.replaceFile(file(id), GSON.toJson(file));
    }

    public static synchronized void delete(final String id) {
        file(id).delete();
    }

    private static boolean isId(final String id) {
        return id.matches("[0-9a-z]+");
    }

    /** An id a client sends goes into a file name, so only the letters and digits ids are made of are allowed. */
    private static File file(final String id) {
        if (!isId(id)) {
            throw new IllegalArgumentException("Not a tournament id: " + id);
        }
        return new File(dir(), id + SUFFIX);
    }

    private static File dir() {
        final File dir = new File(ForgeConstants.TOURNAMENT_DIR.userPrefLoc);
        FileUtil.ensureDirectoryExists(dir);
        return dir;
    }
}
