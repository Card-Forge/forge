package forge.installmanager;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import javax.swing.UIDefaults;
import javax.swing.UIManager;
import javax.swing.plaf.FontUIResource;
import java.awt.GraphicsEnvironment;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * {@code pack <releaseDir> <outDir> <version>} builds the module archives for a release.
 * {@code run --dir <installDir> --channel snapshot|release [--wait-pid <pid>] [--restart <command...>]} installs,
 * updates or changes the modules of an install folder. {@code --uninstall} opens it on the Settings tab, from where
 * Forge is uninstalled.
 */
public final class Main {
    public static final String URL_PROPERTY = "forge.installmanager.url";
    private static final String SNAPSHOT_URL = "https://github.com/Card-Forge/forge/releases/download/daily-snapshots/";
    private static final String RELEASE_URL = "https://github.com/Card-Forge/forge/releases/latest/download/";
    private static final String RELAUNCHED = "--relaunched";

    private Main() {
    }

    public static void main(String[] args) {
        try {
            start(args);
        } catch (Exception e) {
            e.printStackTrace();
            if (!GraphicsEnvironment.isHeadless()) {
                JOptionPane.showMessageDialog(null, "Forge Install Manager could not start: " + e.getMessage(),
                        "Forge Install Manager", JOptionPane.ERROR_MESSAGE);
            }
            System.exit(1);
        }
    }

    private static void start(String[] args) throws Exception {
        File self = ownJar();
        if (args.length == 0 && self != null) {
            // double-clicked: update the install it sits in (finishing any interrupted run), else install beside it
            Path folder = self.toPath().getParent();
            run(UpdatePlan.isForgeInstall(folder) ? List.of("--dir", folder.toString())
                    : List.of("--choose-folder", "--dir", folder.resolve("Forge").toString()));
            return;
        }
        if (args.length == 4 && args[0].equals("pack")) {
            Manifest m = Packer.pack(Path.of(args[1]), Path.of(args[2]), args[3]);
            m.packs.forEach(p -> System.out.println(p.archive + " " + p.size + " " + p.sha256));
            return;
        }
        if (args.length > 0 && args[0].equals("run")) {
            run(Arrays.asList(args).subList(1, args.length));
            return;
        }
        System.err.println("Usage: pack <releaseDir> <outDir> <version> | run (--dir <installDir> | --choose-folder)"
                + " [--channel snapshot|release] [--uninstall] [--wait-pid <pid>] [--restart <command...>]");
        System.exit(2);
    }

    private static void run(List<String> args) throws Exception {
        Path installDir = null;
        String channel = null;
        long waitPid = -1;
        List<String> restart = List.of();
        boolean relaunched = false;
        boolean chooseFolder = false;
        boolean uninstall = false;
        for (int i = 0; i < args.size(); i++) {
            switch (args.get(i)) {
                case "--dir" -> installDir = Path.of(args.get(++i));
                case "--channel" -> channel = args.get(++i);
                case "--wait-pid" -> waitPid = Long.parseLong(args.get(++i));
                case RELAUNCHED -> relaunched = true;
                case "--choose-folder" -> chooseFolder = true;
                case "--uninstall" -> uninstall = true;
                case "--restart" -> {
                    restart = args.subList(i + 1, args.size());
                    i = args.size();
                }
                default -> throw new IllegalArgumentException("Unknown option " + args.get(i));
            }
        }
        if (installDir == null && !chooseFolder) {
            throw new IllegalArgumentException("--dir or --choose-folder is required");
        }
        if (installDir == null) {
            installDir = Path.of(System.getProperty("user.home"), "Forge");
        }
        if (chooseFolder) {
            installDir = InstallManagerFrame.safeFolder(installDir);
        }
        if (channel == null) {
            channel = UpdatePlan.channelOf(installDir);
        }
        if (!relaunched && relaunchFromTemp(args)) {
            return;
        }
        Path dir = installDir.toAbsolutePath().normalize();
        List<String> restartCommand = restart;
        String initialChannel = channel;
        boolean editableFolder = chooseFolder;
        long forgePid = waitPid;
        UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        enlargeFonts();
        boolean openSettings = uninstall;
        SwingUtilities.invokeLater(() -> new InstallManagerFrame(dir, editableFolder, initialChannel, forgePid, restartCommand, openSettings).setVisible(true));
    }

    /** The system dialog font reads small beside current apps, so every font is one point larger. */
    private static void enlargeFonts() {
        UIDefaults defaults = UIManager.getDefaults();
        for (Object key : Collections.list(defaults.keys())) {
            if (defaults.get(key) instanceof FontUIResource font) {
                defaults.put(key, new FontUIResource(font.deriveFont(font.getSize2D() + 1)));
            }
        }
    }

    static String baseUrl(String channel) {
        return System.getProperty(URL_PROPERTY, channel.equalsIgnoreCase("release") ? RELEASE_URL : SNAPSHOT_URL);
    }

    private static File ownJar() throws Exception {
        File self = new File(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        return self.isFile() ? self : null;
    }

    /** The update replaces this jar, which Windows keeps locked while it runs, so run from a copy instead. */
    private static boolean relaunchFromTemp(List<String> args) throws Exception {
        File self = ownJar();
        if (self == null) {
            return false;
        }
        Path copy = Files.createTempFile("forge-install-manager", ".jar");
        Files.copy(self.toPath(), copy, StandardCopyOption.REPLACE_EXISTING);

        List<String> command = new ArrayList<>();
        command.add(ProcessHandle.current().info().command().orElse("java"));
        String url = System.getProperty(URL_PROPERTY);
        if (url != null) {
            command.add("-D" + URL_PROPERTY + "=" + url);
        }
        command.add("-jar");
        command.add(copy.toString());
        command.add("run");
        command.add(RELAUNCHED);
        command.addAll(args);
        new ProcessBuilder(command).inheritIO().start();
        return true;
    }
}
