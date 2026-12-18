package forge.util;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;

import forge.error.ExceptionHandler;
import forge.localinstance.properties.ForgeProfileProperties;

public final class LogExporter {
    private LogExporter() { }

    /**
     * Bundle the forge and network debug logs into a timestamped zip in destDir.
     * @return the created zip file, or null if no log files were found
     */
    public static File exportLogs(File destDir) throws IOException {
        List<File> files = LogFiles.collect(new File(ForgeProfileProperties.getUserDir()));
        if (files.isEmpty()) {
            return null;
        }
        // The active log is locked for the process lifetime; on Windows it can't be read directly,
        // so substitute an in-process snapshot read through the owning channel.
        File snapshotDir = null;
        File activeLog = ExceptionHandler.getActiveLogFile();
        try {
            if (activeLog != null) {
                snapshotDir = Files.createTempDirectory("forge-logs").toFile();
                File snapshot = new File(snapshotDir, activeLog.getName());
                if (ExceptionHandler.snapshotActiveLog(snapshot)) {
                    String activeName = activeLog.getName();
                    files.replaceAll(f -> f.getName().equals(activeName) ? snapshot : f);
                }
            }
            return LogFiles.zip(files, destDir);
        } finally {
            if (snapshotDir != null) {
                File[] contents = snapshotDir.listFiles();
                if (contents != null) {
                    for (File f : contents) {
                        f.delete();
                    }
                }
                snapshotDir.delete();
            }
        }
    }
}
