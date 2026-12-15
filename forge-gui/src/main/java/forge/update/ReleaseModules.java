package forge.update;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// The parts of a desktop install a user can choose, named after the Maven modules that build them.
public final class ReleaseModules {
    public static final String RES = "res";
    public static final String DESKTOP = "forge-gui-desktop";
    public static final String MOBILE = "forge-gui-mobile-dev";
    public static final String EDITOR = "adventure-editor";
    public static final String WEB = "forge-gui-web";

    public static final List<AssetManifest.Module> ALL = List.of(
            new AssetManifest.Module(RES, "Resources", true, false, null),
            new AssetManifest.Module(DESKTOP, "Desktop client", false, true, null),
            new AssetManifest.Module(MOBILE, "Mobile client / Adventure mode", false, true, null),
            new AssetManifest.Module(EDITOR, "Adventure editor", false, false, MOBILE),
            new AssetManifest.Module(WEB, "Web client", false, true, null));

    // The jars, launchers and docs a desktop install adds to the resources in assets.zip; Android skips it.
    public static final String CLIENTS_ARCHIVE = "forge-clients.zip";

    private ReleaseModules() {
    }

    // Matches on folders and name prefixes, so new content needs no change here; anything unmatched is a resource.
    public static String of(String path) {
        boolean topLevel = path.indexOf('/') < 0;
        if (path.startsWith("res/adventure/")
                || topLevel && (path.startsWith("forge-adventure.") || path.startsWith("forge-gui-mobile-dev-"))) {
            return MOBILE;
        }
        if (topLevel && (path.startsWith("adventure-editor") || path.equals("gdx-particle-editor.jar"))) {
            return EDITOR;
        }
        if (topLevel && (path.startsWith("forge-gui-desktop-") || path.equals("forge.exe") || path.equals("forge.sh")
                || path.equals("forge.cmd") || path.equals("forge.command"))) {
            return DESKTOP;
        }
        if (topLevel && (path.startsWith("forge-gui-web-") || path.startsWith("forge-web."))) {
            return WEB;
        }
        return RES;
    }

    public static Set<String> modulesOf(AssetManifest manifest) {
        Set<String> result = new HashSet<>();
        manifest.entries().forEach(e -> result.add(e.module()));
        return result;
    }

    // Compressed bytes of the release's files in these modules that the install lacks or holds in another version.
    public static long changedBytes(AssetManifest release, AssetManifest installed, Set<String> modules) {
        Map<String, String> hashes = new HashMap<>();
        if (installed != null) {
            installed.entries().forEach(e -> hashes.put(key(e), e.sha256()));
        }
        long total = 0;
        for (AssetManifest.Entry e : release.entries()) {
            if (modules.contains(e.module()) && !e.sha256().equals(hashes.get(key(e)))) {
                total += e.length();
            }
        }
        return total;
    }

    // Whether updating to the release would change any installed module, including dropping a file.
    public static boolean differs(AssetManifest release, AssetManifest installed) {
        Set<String> modules = modulesOf(installed);
        if (changedBytes(release, installed, modules) > 0) {
            return true;
        }
        Set<String> listed = new HashSet<>();
        for (AssetManifest.Entry e : release.entries()) {
            if (modules.contains(e.module())) {
                listed.add(key(e));
            }
        }
        return installed.entries().stream().anyMatch(e -> !listed.contains(key(e)));
    }

    private static String key(AssetManifest.Entry e) {
        return e.pack() == null ? e.path() : e.pack() + "!" + e.path();
    }
}
