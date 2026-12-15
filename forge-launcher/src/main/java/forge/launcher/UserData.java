package forge.launcher;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

/** Where Forge keeps the user's data and its cache, found the way ForgeProfileProperties finds them. */
record UserData(Path userDir, Path contentDir, boolean userDirIsDefault, boolean contentDirIsDefault) {
    static final String USER_MARKER = "preferences";
    static final String CONTENT_MARKER = "pics";
    static final String PROFILE = "forge.profile.properties";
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
        Path userDir = dir(profile, "userDir", user, installDir);
        Path contentDir = dir(profile, "cacheDir", content, installDir);
        return new UserData(userDir, contentDir, userDir.equals(user), contentDir.equals(content));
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
            profile.setProperty("userDir", userDir);
        }
        if (contentDir != null) {
            profile.setProperty("cacheDir", contentDir);
        }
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

    /**
     * True only for Forge's default folder holding its data, and never one the install folder sits in. A folder the
     * user chose, such as Documents, may hold their own files beside Forge's, so it is never offered for deletion.
     */
    static boolean canDelete(Path dir, boolean isDefault, String marker, Path installDir) {
        Path d = dir.toAbsolutePath().normalize();
        return isDefault
                && Files.isDirectory(d.resolve(marker))
                && !installDir.toAbsolutePath().normalize().startsWith(d);
    }
}
