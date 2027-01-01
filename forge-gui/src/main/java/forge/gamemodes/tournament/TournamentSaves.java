package forge.gamemodes.tournament;

import java.io.File;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import com.google.gson.Gson;

import forge.gamemodes.tournament.Tournament.Settings;
import forge.localinstance.properties.ForgeConstants;
import forge.util.FileUtil;
import forge.util.IHasForgeLog;

/**
 * The tournaments kept between sessions, one file each. A constructed one is in the tournament folder. A draft or sealed pool's is in
 * the pool's own folder, so it is deleted with the pool. The files are JSON, because the tournament's saved form is made of records,
 * which XStream cannot read back.
 */
public final class TournamentSaves implements IHasForgeLog {
    private static final Gson GSON = new Gson();
    private static final String SUFFIX = ".json";
    private static final String POOL_SETTINGS = "tournament.json";
    private static final String POOL_SAVE = "tournament-save.json";

    private TournamentSaves() {
    }

    /** A kept tournament. savedOn is the day it was last saved. */
    public record SaveFile(Tournament.Saved tournament, TournamentField.Saved field, String savedOn) {
        public SaveFile named(final String name) {
            return new SaveFile(tournament.named(name), field, savedOn);
        }
    }

    public record Listed(String id, SaveFile file) { }

    public static String newId() {
        return Long.toString(System.currentTimeMillis(), Character.MAX_RADIX);
    }

    /** Every constructed save that can be read. One that cannot is logged and left out. */
    public static List<Listed> list() {
        final File[] files = dir().listFiles((d, n) -> n.endsWith(SUFFIX));
        final List<Listed> out = new ArrayList<>();
        if (files != null) {
            for (final File f : files) {
                final String id = f.getName().substring(0, f.getName().length() - SUFFIX.length());
                if (isId(id)) {
                    final SaveFile file = read(f);
                    if (file != null) {
                        out.add(new Listed(id, file));
                    }
                }
            }
        }
        return out;
    }

    /** Null if there is no save, or it cannot be read. */
    public static synchronized SaveFile read(final File f) {
        if (!f.isFile()) {
            return null;
        }
        try {
            final SaveFile file = GSON.fromJson(FileUtil.readFileToString(f), SaveFile.class);
            // Gson leaves out what a file lacks instead of refusing it
            if (file != null && file.tournament() != null && file.field() != null && file.field().isComplete()) {
                return file;
            }
            guiLog.warn("Saved tournament {} is incomplete", f);
        } catch (final RuntimeException ex) {
            guiLog.warn(ex, "Saved tournament {} could not be read", f);
        }
        return null;
    }

    /** A saved tournament ready to go on with, or null if there is none or it cannot be read. */
    public static TournamentField load(final File f) {
        final SaveFile file = read(f);
        try {
            return file == null ? null : TournamentField.fromSaved(Tournament.fromSaved(file.tournament()), file.field());
        } catch (final RuntimeException ex) {
            guiLog.error(ex, "Saved tournament {} could not be loaded", f);
            return null;
        }
    }

    public static void write(final File f, final TournamentField field) {
        write(f, new SaveFile(field.tournament().save(), field.save(), LocalDate.now().toString()));
    }

    public static synchronized void write(final File f, final SaveFile file) {
        FileUtil.replaceFile(f, GSON.toJson(file));
    }

    public static synchronized void delete(final File f) {
        f.delete();
    }

    /** Where the tournament being played with a pool is saved. */
    public static File poolSave(final File poolFolder) {
        return new File(poolFolder, POOL_SAVE);
    }

    /** Copies the tournament being played with a pool, if there is one, to the folder of the pool's new name. */
    public static void copyPoolSave(final File from, final File to, final String newName) {
        final SaveFile file = read(poolSave(from));
        if (file != null) {
            write(poolSave(to), file.named(newName));
        }
    }

    /** The tournament chosen for a pool, or null. */
    public static Settings poolSettings(final File poolFolder) {
        final File f = new File(poolFolder, POOL_SETTINGS);
        if (!f.isFile()) {
            return null;
        }
        try {
            final Settings settings = GSON.fromJson(FileUtil.readFileToString(f), Settings.class);
            return settings != null && settings.isComplete() ? settings : null;
        } catch (final RuntimeException ex) {
            guiLog.warn(ex, "The tournament chosen for {} could not be read", poolFolder.getName());
            return null;
        }
    }

    /** settings is null for no tournament. */
    public static void setPoolSettings(final File poolFolder, final Settings settings) {
        final File f = new File(poolFolder, POOL_SETTINGS);
        if (settings == null) {
            f.delete();
        } else {
            FileUtil.replaceFile(f, GSON.toJson(settings));
        }
    }

    private static boolean isId(final String id) {
        return id.matches("[0-9a-z]+");
    }

    /** Where a constructed tournament is saved. A client sends the id, so only the letters and digits ids are made of are allowed. */
    public static File save(final String id) {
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
