package forge.download;

import forge.localinstance.properties.ForgeConstants;

import java.io.File;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static forge.localinstance.properties.ForgeConstants.GITHUB_FORGE_URL;
import static forge.localinstance.properties.ForgeConstants.GITHUB_SNAPSHOT_URL;

/**
 * Hands an update to forge-install-manager.jar, which downloads only the modules that changed. Used by the desktop
 * client and by the mobile client running on a desktop.
 */
public final class InstallManager {
    private static final String JAR = "forge-install-manager.jar";
    private static final String URL_PROPERTY = "forge.installmanager.url";

    private InstallManager() {
    }

    /** Whether this install can be updated through the install manager, instead of by downloading a whole installer. */
    public static boolean isAvailable(String versionString) {
        if (versionString.contains("GIT")) {
            return false;
        }
        File installDir = getInstallDir();
        if (!new File(installDir, JAR).isFile() || !Files.isWritable(installDir.toPath())) {
            return false;
        }
        try {
            HttpURLConnection connection = (HttpURLConnection) new URL(getBaseUrl(versionString) + "manifest.json").openConnection();
            connection.setRequestMethod("HEAD");
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            return connection.getResponseCode() == HttpURLConnection.HTTP_OK;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Starts the install manager on this install. It waits for this process to exit, so the caller exits next; it then
     * starts Forge again through the launcher named {@code launcher} (without extension). Returns false if it could not start.
     */
    public static boolean launch(String versionString, String launcher) {
        File installDir = getInstallDir();
        List<String> command = new ArrayList<>();
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        if (!windows) {
            // Forge started from a terminal shares its session; without nohup the install manager dies when that terminal closes
            command.add("nohup");
        }
        command.add(ProcessHandle.current().info().command().orElse("java"));
        String urlOverride = System.getProperty(URL_PROPERTY);
        if (urlOverride != null) {
            command.add("-D" + URL_PROPERTY + "=" + urlOverride);
        }
        command.addAll(List.of("-jar", new File(installDir, JAR).getPath(), "run",
                "--dir", installDir.getPath(),
                "--channel", versionString.contains("SNAPSHOT") ? "snapshot" : "release",
                "--wait-pid", String.valueOf(ProcessHandle.current().pid())));
        // ProcessHandle gives no arguments on Windows, so Forge is restarted through its launcher instead
        File exe = new File(installDir, launcher + ".exe");
        File sh = new File(installDir, launcher + ".sh");
        if (windows && exe.isFile()) {
            command.addAll(List.of("--restart", exe.getPath()));
        } else if (sh.isFile()) {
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
        String override = System.getProperty(URL_PROPERTY);
        if (override != null) {
            return override;
        }
        return versionString.contains("SNAPSHOT") ? GITHUB_SNAPSHOT_URL : GITHUB_FORGE_URL + "releases/latest/download/";
    }
}
