package forge.web.campaign;

import forge.gamemodes.quest.QuestUtil;

import java.io.File;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/** What every campaign mode checks and shows of its save files. */
public final class CampaignSaves {
    private CampaignSaves() {
    }

    /** Whether file is a direct child of the saves folder with exactly that name, however its path was written. Save names come from the browser, so a name with a path in it must not reach a file outside the saves to open, rename or delete. */
    public static boolean isSaveNamed(final String savesDir, final File file, final String child) {
        try {
            final File canonical = file.getCanonicalFile();
            return new File(savesDir).getCanonicalFile().equals(canonical.getParentFile()) && canonical.getName().equals(child);
        } catch (final IOException e) {
            return false;
        }
    }

    /** A typed name without the characters a save's file cannot have, and without spaces at its edges. */
    public static String cleanName(final String typed) {
        return typed == null ? "" : QuestUtil.cleanString(typed).trim();
    }

    /** The day a save was last written, as the browser shows it (yyyy-mm-dd). */
    public static String savedOn(final File file) {
        return LocalDate.ofInstant(Instant.ofEpochMilli(file.lastModified()), ZoneId.systemDefault()).toString();
    }
}
