package forge.launcher;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/** Where Forge keeps the user's data and its cache, found the way ForgeProfileProperties finds them. */
record UserData(Path userDir, Path contentDir, boolean userDirIsForges, boolean contentDirIsForges) {
    static final String USER_MARKER = "preferences";
    static final String CONTENT_MARKER = "pics";
    static final String PROFILE = "forge.profile.properties";
    static final String USER_KEY = "userDir";
    static final String CONTENT_KEY = "cacheDir";
    /** A portable install's data folders, relative so they move with the install folder. */
    static final String PORTABLE_USER = "user";
    static final String PORTABLE_CONTENT = "cache";

    static UserData locate(Path installDir) {
        return locate(installDir, System.getProperty("os.name"), System.getenv(), Path.of(System.getProperty("user.home")));
    }

    static UserData locate(Path installDir, String os, Map<String, String> env, Path home) {
        Path user;
        Path content;
        if (os.startsWith("Windows")) {
            String app = env.get("APPDATA");
            if (app == null || app.isBlank()) {
                app = home.resolve(".forge").toString();
            }
            String local = env.get("LOCALAPPDATA");
            if (local == null || local.isBlank()) {
                local = app;
            }
            user = Path.of(app, "Forge");
            content = Path.of(local, "Forge", "Cache");
        } else if (os.startsWith("Mac")) {
            user = home.resolve("Library/Application Support/Forge");
            content = home.resolve("Library/Caches/Forge");
        } else {
            user = home.resolve(".forge");
            content = home.resolve(".cache/forge");
        }
        Properties profile = new Properties();
        Path file = installDir.resolve(PROFILE);
        if (Files.isRegularFile(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                profile.load(in);
            } catch (IOException e) {
                // Forge ignores an unreadable profile too
            }
        }
        Path userDir = dir(profile, USER_KEY, user, installDir);
        Path contentDir = dir(profile, CONTENT_KEY, content, installDir);
        return new UserData(userDir, contentDir,
                userDir.equals(user) || userDir.equals(installDir.resolve(PORTABLE_USER).normalize()),
                contentDir.equals(content) || contentDir.equals(installDir.resolve(PORTABLE_CONTENT).normalize()));
    }

    private static Path dir(Properties profile, String key, Path fallback, Path installDir) {
        String value = profile.getProperty(key, "").trim();
        return value.isEmpty() ? fallback : installDir.resolve(value).normalize();
    }

    /** Points Forge at the chosen data folders; null keeps a default. Writes nothing over a profile already there. */
    static void writeProfile(Path installDir, String userDir, String contentDir) throws IOException {
        Path file = installDir.resolve(PROFILE);
        if (Files.exists(file)) {
            return;
        }
        Properties profile = new Properties();
        if (userDir != null) {
            profile.setProperty(USER_KEY, userDir);
        }
        if (contentDir != null) {
            profile.setProperty(CONTENT_KEY, contentDir);
        }
        store(profile, file);
    }

    /**
     * Points Forge at another data folder, keeping the profile's other settings. A folder inside the install folder is
     * stored relative to it, as the portable choice is, so the install folder can still be moved.
     */
    static void setFolder(Path installDir, String key, Path folder) throws IOException {
        Path file = installDir.resolve(PROFILE);
        Properties profile = load(file);
        Path install = installDir.toAbsolutePath().normalize();
        Path target = folder.toAbsolutePath().normalize();
        profile.setProperty(key, target.startsWith(install)
                ? install.relativize(target).toString().replace('\\', '/') : target.toString());
        store(profile, file);
    }

    /**
     * Drops the profile's data folders that no longer exist, so the next install can choose its own, and deletes the
     * profile once nothing is left in it. Other settings, such as a decks folder, stay.
     */
    static void forgetMissingFolders(Path installDir) throws IOException {
        Path file = installDir.resolve(PROFILE);
        if (!Files.isRegularFile(file)) {
            return;
        }
        Properties profile = load(file);
        for (String key : List.of(USER_KEY, CONTENT_KEY)) {
            String value = profile.getProperty(key, "").trim();
            if (value.isEmpty() || !Files.isDirectory(installDir.resolve(value))) {
                profile.remove(key);
            }
        }
        if (profile.isEmpty()) {
            Files.delete(file);
        } else {
            store(profile, file);
        }
    }

    private static Properties load(Path file) throws IOException {
        Properties profile = new Properties();
        if (Files.isRegularFile(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                profile.load(in);
            }
        }
        return profile;
    }

    private static void store(Properties profile, Path file) throws IOException {
        // Properties.load reads Latin-1 with escapes, so store writes it the same way
        try (OutputStream out = Files.newOutputStream(file)) {
            profile.store(out, null);
        }
    }

    /** The folder itself when it is empty or already holds Forge's data, else a Forge folder inside it. */
    static Path safeFolder(Path folder, String marker) {
        try {
            return !Release.hasFiles(folder) || Files.isDirectory(folder.resolve(marker)) ? folder : folder.resolve("Forge");
        } catch (IOException e) {
            return folder.resolve("Forge");
        }
    }

    boolean canDeleteUserDir(Path installDir) {
        return canDelete(userDir, userDirIsForges, USER_MARKER, installDir);
    }

    boolean canDeleteContentDir(Path installDir) {
        return canDelete(contentDir, contentDirIsForges, CONTENT_MARKER, installDir);
    }

    /**
     * True only for Forge's default or portable folder holding its data, and never one the install folder sits in. A
     * folder the user chose, such as Documents, may hold their own files beside Forge's, so it is never offered for deletion.
     */
    static boolean canDelete(Path dir, boolean isForges, String marker, Path installDir) {
        Path d = dir.toAbsolutePath().normalize();
        return isForges
                && Files.isDirectory(d.resolve(marker))
                && !installDir.toAbsolutePath().normalize().startsWith(d);
    }
}
