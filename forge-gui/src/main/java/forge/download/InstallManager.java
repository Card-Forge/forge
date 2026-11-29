package forge.download;

import forge.localinstance.properties.ForgeConstants;
import forge.util.OperatingSystem;

import com.google.gson.Gson;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static forge.localinstance.properties.ForgeConstants.GITHUB_FORGE_URL;
import static forge.localinstance.properties.ForgeConstants.GITHUB_SNAPSHOT_URL;

/**
 * Hands an update to forge-install-manager.jar, which downloads only the modules that changed. Used by the desktop
 * client and by the mobile client running on a desktop. Desktop only: ProcessHandle and Redirect.DISCARD are missing
 * on Android.
 */
public final class InstallManager {
    private static final String JAR = "forge-install-manager.jar";
    private static final String RECORD = "install-manifest.json";

    private InstallManager() {
    }

    /** True when the install manager can update this install, so no whole installer needs downloading. */
    public static boolean isAvailable(String versionString) {
        if (versionString.contains("GIT")) {
            return false;
        }
        File installDir = getInstallDir();
        if (!new File(installDir, JAR).isFile() || !Files.isWritable(installDir.toPath())) {
            return false;
        }
        try {
            HttpURLConnection connection = connect(getBaseUrl(versionString) + "manifest.json");
            connection.setRequestMethod("HEAD");
            return connection.getResponseCode() == HttpURLConnection.HTTP_OK;
        } catch (IOException e) {
            return false;
        }
    }

    /** Whether the install manager installed this folder, so it can tell what an update would change. */
    public static boolean isManaged() {
        return new File(getInstallDir(), RECORD).isFile();
    }

    /**
     * The version of the release on this install's channel when any of its packs differs from what is installed, or
     * null when nothing does or it cannot tell. Compares packs because every daily snapshot has the same version.
     */
    public static String newerRelease(String versionString) {
        if (versionString.contains("GIT") || !isManaged()) {
            return null;
        }
        try (Reader record = Files.newBufferedReader(new File(getInstallDir(), RECORD).toPath(), StandardCharsets.UTF_8);
             Reader latest = new InputStreamReader(connect(getBaseUrl(versionString) + "manifest.json").getInputStream(), StandardCharsets.UTF_8)) {
            return newerRelease(record, latest);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static String newerRelease(Reader installedRecord, Reader latestManifest) {
        Gson gson = new Gson();
        Release installed = gson.fromJson(installedRecord, Release.class);
        Release latest = gson.fromJson(latestManifest, Release.class);
        Map<String, String> hashes = new HashMap<>();
        latest.packs.forEach(p -> hashes.put(p.id, p.sha256));
        for (Release.Pack p : installed.packs) {
            if (!p.sha256.equals(hashes.get(p.id))) {
                return latest.version;
            }
        }
        return null;
    }

    /** The parts of the install manager's manifest that tell whether a pack changed. */
    private static final class Release {
        String version;
        List<Pack> packs;

        private static final class Pack {
            String id;
            String sha256;
        }
    }

    private static HttpURLConnection connect(String url) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(5000);
        return connection;
    }

    /**
     * Starts the install manager on this install. It waits for this process to exit, so the caller exits next; it then
     * starts Forge again through the launcher named {@code launcher} (without extension). Returns false if it could not start.
     */
    public static boolean launch(String versionString, String launcher) {
        File installDir = getInstallDir();
        List<String> command = new ArrayList<>();
        boolean windows = OperatingSystem.isWindows();
        if (!windows) {
            // Forge started from a terminal shares its session; without nohup the install manager dies when that terminal closes
            command.add("nohup");
        }
        command.add(ProcessHandle.current().info().command().orElse("java"));
        command.addAll(List.of("-jar", new File(installDir, JAR).getPath(), "run",
                "--dir", installDir.getPath(),
                "--channel", versionString.contains("SNAPSHOT") ? "snapshot" : "release",
                "--wait-pid", String.valueOf(ProcessHandle.current().pid())));
        // ProcessHandle gives no arguments on Windows, so Forge is restarted through its launcher instead
        File exe = new File(installDir, launcher + ".exe");
        File sh = new File(installDir, launcher + ".sh");
        if (windows && exe.isFile()) {
            command.addAll(List.of("--restart", exe.getPath()));
        } else if (!windows && sh.isFile()) {
            command.addAll(List.of("--restart", "sh", sh.getPath()));
        }
        try {
            new ProcessBuilder(command).directory(installDir)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            return true;
        } catch (IOException e) {
            e.printStackTrace();
            return false;
        }
    }

    private static File getInstallDir() {
        return new File(ForgeConstants.ASSETS_DIR).getAbsoluteFile();
    }

    private static String getBaseUrl(String versionString) {
        return versionString.contains("SNAPSHOT") ? GITHUB_SNAPSHOT_URL : GITHUB_FORGE_URL + "releases/latest/download/";
    }
}
