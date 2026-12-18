package forge.util;

import java.io.File;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Finds Forge's logs in a user folder and zips them. Needs only the JDK, so the launcher bundles it too; the launcher
 * cannot load ForgeConstants, so the folder name here repeats its NETWORK_LOGS_DIR.
 */
public final class LogFiles {
    private LogFiles() { }

    public static List<File> collect(File userDir) {
        List<File> files = new ArrayList<>();
        File[] forgeLogs = userDir.listFiles((d, n) -> n.startsWith("forge") && n.endsWith(".log"));
        if (forgeLogs != null) {
            Collections.addAll(files, forgeLogs);
        }
        File[] netLogs = new File(userDir, "networklogs").listFiles((d, n) -> n.startsWith("network-debug-") && n.endsWith(".log"));
        if (netLogs != null) {
            Collections.addAll(files, netLogs);
        }
        return files;
    }

    /** @return the timestamped zip created in destDir */
    public static File zip(List<File> files, File destDir) throws IOException {
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        File zipFile = new File(destDir, "forge-logs-" + stamp + ".zip");
        ZipUtil.zipFiles(files, zipFile);
        return zipFile;
    }
}
