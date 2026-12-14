package forge.launcher;

import forge.update.AssetManifest;
import forge.update.IncrementalUpdater;

import javax.swing.filechooser.FileSystemView;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/** Shortcuts and the Windows Settings > Apps entry for an install folder. Windows and Linux only. */
public final class Integration {
    static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
    private static final String LAUNCHER_JAR = "forge-launcher.jar";

    /** The shortcuts the launcher created in a folder and the choices behind them. */
    record Settings(List<String> shortcuts, boolean startMenu, boolean desktop) {
        private static Path file(Path installDir) {
            return installDir.resolve(IncrementalUpdater.STATE_DIR).resolve("shortcuts.properties");
        }

        static Settings read(Path installDir) {
            Properties p = new Properties();
            try (Reader in = Files.newBufferedReader(file(installDir), StandardCharsets.UTF_8)) {
                p.load(in);
            } catch (IOException e) {
                return new Settings(List.of(), true, true);
            }
            List<String> shortcuts = new ArrayList<>();
            for (int i = 0; p.getProperty("shortcut." + i) != null; i++) {
                shortcuts.add(p.getProperty("shortcut." + i));
            }
            return new Settings(shortcuts, !"false".equals(p.getProperty("startMenu")), !"false".equals(p.getProperty("desktop")));
        }

        void write(Path installDir) throws IOException {
            Properties p = new Properties();
            p.setProperty("startMenu", String.valueOf(startMenu));
            p.setProperty("desktop", String.valueOf(desktop));
            for (int i = 0; i < shortcuts.size(); i++) {
                p.setProperty("shortcut." + i, shortcuts.get(i));
            }
            Files.createDirectories(file(installDir).getParent());
            try (Writer out = Files.newBufferedWriter(file(installDir), StandardCharsets.UTF_8)) {
                p.store(out, null);
            }
        }
    }

    private Integration() {
    }

    public static boolean isSupported() {
        return WINDOWS || System.getProperty("os.name").startsWith("Linux");
    }

    /** Creates the launcher's shortcut in the chosen places and records it, replacing those the record lists. */
    public static void apply(Path installDir, boolean startMenu, boolean desktop) throws IOException {
        AssetManifest record = IncrementalUpdater.installed(installDir.toFile());
        if (record == null) {
            return;
        }
        List<String> shortcuts = syncShortcuts(installDir, startMenu, desktop, Settings.read(installDir).shortcuts(),
                WINDOWS, menuDir(), desktopDir());
        new Settings(shortcuts, startMenu, desktop).write(installDir);
        if (WINDOWS) {
            registerApp(installDir, record.version() == null ? "" : record.version());
        }
    }

    /** Removes the given shortcuts and the Apps entry. */
    public static void remove(Path installDir, List<String> shortcuts) throws IOException {
        if (shortcuts != null) {
            deleteAll(shortcuts);
        }
        if (WINDOWS) {
            powerShell("Remove-Item -Path " + quote(appKey(installDir)) + " -Recurse -Force -ErrorAction SilentlyContinue\n");
        }
    }

    /** One shortcut per place, opening the launcher, whose Play tab starts whichever client is installed. */
    static List<String> syncShortcuts(Path installDir, boolean startMenu, boolean desktop,
                                      List<String> existing, boolean windows, Path menuDir, Path desktopDir) throws IOException {
        deleteAll(existing);
        String fileName = windows ? "Forge Launcher.lnk" : "forge-launcher.desktop";
        List<Path> wanted = new ArrayList<>();
        if (startMenu) {
            wanted.add(menuDir.resolve(fileName));
        }
        if (desktop) {
            wanted.add(desktopDir.resolve(fileName));
        }
        // ours were deleted above, so anything still there belongs to another install and is left alone
        wanted.removeIf(Files::exists);
        if (windows) {
            writeWindowsShortcuts(installDir, wanted);
        } else {
            for (Path path : wanted) {
                writeDesktopEntry(installDir, path);
            }
        }
        return wanted.stream().map(Path::toString).toList();
    }

    private static void writeDesktopEntry(Path installDir, Path path) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, "[Desktop Entry]\nType=Application\nName=Forge Launcher\nExec=\"" + java() + "\" " + launcherArguments(installDir)
                + "\nPath=" + installDir + "\nIcon=" + installDir.resolve("res/skins/default/hd_logo.png") + "\nTerminal=false\nCategories=Game;\n");
        path.toFile().setExecutable(true, false);
    }

    private static void writeWindowsShortcuts(Path installDir, List<Path> shortcuts) throws IOException {
        if (shortcuts.isEmpty()) {
            return;
        }
        StringBuilder script = new StringBuilder("$w = New-Object -ComObject WScript.Shell\n");
        for (Path shortcut : shortcuts) {
            Files.createDirectories(shortcut.getParent());
            script.append("$s = $w.CreateShortcut(").append(quote(shortcut.toString())).append(")\n")
                    .append("$s.TargetPath = ").append(quote(java())).append('\n')
                    .append("$s.Arguments = ").append(quote(launcherArguments(installDir))).append('\n')
                    .append("$s.WorkingDirectory = ").append(quote(installDir.toString())).append('\n')
                    .append("$s.IconLocation = ").append(quote(launcherIcon(installDir))).append('\n')
                    .append("$s.Save()\n");
        }
        powerShell(script.toString());
    }

    private static String launcherArguments(Path installDir) {
        return "-jar \"" + installDir.resolve(LAUNCHER_JAR) + "\" run --dir \"" + installDir + "\"";
    }

    /** Settings > Apps shows Forge, and its Uninstall and Modify buttons open the launcher. */
    private static void registerApp(Path installDir, String version) throws IOException {
        String manager = "\"" + java() + "\" " + launcherArguments(installDir);
        String key = quote(appKey(installDir));
        StringBuilder script = new StringBuilder("New-Item -Path " + key + " -Force | Out-Null\n");
        String[][] values = {
                {"DisplayName", "Forge"},
                {"DisplayVersion", version},
                {"Publisher", "Forge"},
                {"InstallLocation", installDir.toString()},
                {"DisplayIcon", launcherIcon(installDir)},
                {"UninstallString", manager + " --uninstall"},
                {"ModifyPath", manager}};
        for (String[] v : values) {
            script.append("New-ItemProperty -Path ").append(key).append(" -Name ").append(quote(v[0]))
                    .append(" -Value ").append(quote(v[1])).append(" -PropertyType String -Force | Out-Null\n");
        }
        script.append("New-ItemProperty -Path ").append(key).append(" -Name 'NoRepair' -Value 1 -PropertyType DWord -Force | Out-Null\n");
        powerShell(script.toString());
    }

    /** The icon of whichever client is installed, since either may be the only one. */
    private static String launcherIcon(Path installDir) {
        Path desktop = installDir.resolve("forge.exe");
        return (Files.isRegularFile(desktop) ? desktop : installDir.resolve("forge-adventure.exe")).toString();
    }

    /** One entry per install folder, so two installs don't overwrite each other's entry. */
    private static String appKey(Path installDir) {
        String id = Integer.toHexString(installDir.toAbsolutePath().normalize().toString().toLowerCase().hashCode());
        return "HKCU:\\Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\Forge-" + id;
    }

    /** On Windows javaw, which opens no console window. */
    private static String java() {
        return Path.of(System.getProperty("java.home"), "bin", WINDOWS ? "javaw.exe" : "java").toString();
    }

    private static Path menuDir() {
        if (WINDOWS) {
            return Path.of(System.getenv("APPDATA"), "Microsoft", "Windows", "Start Menu", "Programs", "Forge");
        }
        return Path.of(System.getProperty("user.home"), ".local", "share", "applications");
    }

    private static Path desktopDir() {
        if (WINDOWS) {
            // the shell's Desktop folder, which may be moved, for example into OneDrive
            return FileSystemView.getFileSystemView().getHomeDirectory().toPath();
        }
        return Path.of(System.getProperty("user.home"), "Desktop");
    }

    private static void deleteAll(List<String> paths) throws IOException {
        for (String path : paths) {
            Files.deleteIfExists(Path.of(path));
        }
    }

    private static String quote(String s) {
        return "'" + s.replace("'", "''") + "'";
    }

    /** Windows PowerShell reads a script without a byte order mark in the ANSI code page, which garbles accented paths. */
    private static void powerShell(String script) throws IOException {
        Path file = Files.createTempFile("forge-launcher", ".ps1");
        try {
            Files.writeString(file, "﻿$ErrorActionPreference = 'Stop'\n" + script, StandardCharsets.UTF_8);
            Process p = new ProcessBuilder("powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", file.toString())
                    .redirectErrorStream(true).start();
            String output = new String(p.getInputStream().readAllBytes());
            if (p.waitFor() != 0) {
                throw new IOException("PowerShell failed: " + output.trim());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
