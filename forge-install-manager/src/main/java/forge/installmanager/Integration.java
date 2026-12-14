package forge.installmanager;

import forge.update.AssetManifest;
import forge.update.IncrementalUpdater;
import forge.update.ReleaseModules;

import javax.swing.filechooser.FileSystemView;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/** Shortcuts and the Windows Settings > Apps entry for an install folder. Windows and Linux only. */
public final class Integration {
    static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
    private static final String MANAGER_JAR = "forge-install-manager.jar";

    /** @param launcher the launcher's base name, without extension */
    private record Shortcut(String launcher, String name, String icon) { }

    /** The shortcuts the install manager created in a folder and the choices behind them. */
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

    /** Creates shortcuts for the chosen places and records them, replacing those the record lists. */
    public static void apply(Path installDir, Set<String> modules, boolean startMenu, boolean desktop) throws IOException {
        AssetManifest record = IncrementalUpdater.installed(installDir.toFile());
        if (record == null) {
            return;
        }
        List<String> shortcuts = syncShortcuts(installDir, modules, startMenu, desktop, Settings.read(installDir).shortcuts(),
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

    static List<String> syncShortcuts(Path installDir, Set<String> modules, boolean startMenu, boolean desktop,
                                      List<String> existing, boolean windows, Path menuDir, Path desktopDir) throws IOException {
        deleteAll(existing);
        List<Shortcut> guis = new ArrayList<>();
        if (modules.contains(ReleaseModules.DESKTOP)) {
            guis.add(new Shortcut("forge", "Forge", "res/skins/default/hd_logo.png"));
        }
        if (modules.contains(ReleaseModules.MOBILE)) {
            guis.add(new Shortcut("forge-adventure", "Forge Adventure", "res/skins/default/adv_logo.png"));
        }
        Map<Path, Shortcut> wanted = new LinkedHashMap<>();
        if (startMenu) {
            guis.forEach(s -> wanted.put(menuDir.resolve(fileName(s, windows)), s));
        }
        if (desktop) {
            guis.forEach(s -> wanted.put(desktopDir.resolve(fileName(s, windows)), s));
        }
        // ours were deleted above, so anything still there belongs to another install and is left alone
        wanted.keySet().removeIf(Files::exists);
        if (windows) {
            writeWindowsShortcuts(installDir, wanted);
        } else {
            for (Map.Entry<Path, Shortcut> e : wanted.entrySet()) {
                writeDesktopEntry(installDir, e.getValue(), e.getKey());
            }
        }
        return wanted.keySet().stream().map(Path::toString).toList();
    }

    /** Windows shows a shortcut's file name, Linux the Name inside the .desktop file. */
    private static String fileName(Shortcut s, boolean windows) {
        return windows ? s.name() + ".lnk" : s.launcher() + ".desktop";
    }

    private static void writeDesktopEntry(Path installDir, Shortcut s, Path path) throws IOException {
        String exec = "sh \"" + installDir.resolve(s.launcher() + ".sh") + "\"";
        Files.createDirectories(path.getParent());
        Files.writeString(path, "[Desktop Entry]\nType=Application\nName=" + s.name() + "\nExec=" + exec
                + "\nPath=" + installDir + "\nIcon=" + installDir.resolve(s.icon()) + "\nTerminal=false\nCategories=Game;\n");
        path.toFile().setExecutable(true, false);
    }

    private static void writeWindowsShortcuts(Path installDir, Map<Path, Shortcut> shortcuts) throws IOException {
        if (shortcuts.isEmpty()) {
            return;
        }
        StringBuilder script = new StringBuilder("$w = New-Object -ComObject WScript.Shell\n");
        for (Map.Entry<Path, Shortcut> e : shortcuts.entrySet()) {
            Shortcut s = e.getValue();
            Files.createDirectories(e.getKey().getParent());
            String target = installDir.resolve(s.launcher() + ".exe").toString();
            script.append("$s = $w.CreateShortcut(").append(quote(e.getKey().toString())).append(")\n")
                    .append("$s.TargetPath = ").append(quote(target)).append('\n')
                    .append("$s.WorkingDirectory = ").append(quote(installDir.toString())).append('\n')
                    .append("$s.IconLocation = ").append(quote(target)).append('\n')
                    .append("$s.Save()\n");
        }
        powerShell(script.toString());
    }

    /** Settings > Apps shows Forge, and its Uninstall and Modify buttons open the install manager. */
    private static void registerApp(Path installDir, String version) throws IOException {
        String manager = "\"" + javaw() + "\" -jar \"" + installDir.resolve(MANAGER_JAR) + "\" run --dir \"" + installDir + "\"";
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

    private static String javaw() {
        return Path.of(System.getProperty("java.home"), "bin", "javaw.exe").toString();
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
        Path file = Files.createTempFile("forge-install-manager", ".ps1");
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
