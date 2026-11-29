package forge.installmanager;

import java.util.List;
import java.util.function.Predicate;

/**
 * How a release is split. A module is what the user picks, named after the Maven module that builds it. A pack is
 * one archive; res is split into several packs so a change to card data downloads only that part.
 */
public final class ModuleLayout {
    public static final String RES = "res";
    public static final String DESKTOP = "forge-gui-desktop";
    public static final String MOBILE = "forge-gui-mobile-dev";
    public static final String EDITOR = "adventure-editor";

    public record ModuleInfo(String id, String name, boolean required, boolean gui, String requires) { }

    public static final List<ModuleInfo> MODULES = List.of(
            new ModuleInfo(RES, "Resources", true, false, null),
            new ModuleInfo(DESKTOP, "Desktop client", false, true, null),
            new ModuleInfo(MOBILE, "Mobile client / Adventure mode", false, true, null),
            new ModuleInfo(EDITOR, "Adventure editor", false, false, MOBILE));

    private record Pack(String id, String module, Predicate<String> matches) { }

    // First match wins; anything unmatched goes to res-core
    private static final List<Pack> PACKS = List.of(
            new Pack(MOBILE, MOBILE, p -> p.startsWith("res/adventure/")
                    || isTopLevel(p) && (p.startsWith("forge-adventure.") || p.startsWith("forge-gui-mobile-dev-"))),
            new Pack(EDITOR, EDITOR, p -> isTopLevel(p) && (p.startsWith("adventure-editor") || p.equals("gdx-particle-editor.jar"))),
            new Pack(DESKTOP, DESKTOP, p -> isTopLevel(p) && (p.startsWith("forge-gui-desktop-")
                    || p.equals("forge.exe") || p.equals("forge.sh") || p.equals("forge.cmd") || p.equals("forge.command"))),
            new Pack("res-cards", RES, inFolders("cardsfolder", "editions", "formats", "blockdata", "tokenscripts", "setlookup")),
            new Pack("res-assets", RES, inFolders("languages", "music", "sound", "skins", "quest", "conquest", "fonts"))
    );
    private static final String CORE_PACK = "res-core";

    public static final List<String> PACK_IDS = List.of(MOBILE, EDITOR, DESKTOP, "res-cards", "res-assets", CORE_PACK);

    private ModuleLayout() {
    }

    public static String packFor(String path) {
        for (Pack pack : PACKS) {
            if (pack.matches().test(path)) {
                return pack.id();
            }
        }
        return CORE_PACK;
    }

    public static String moduleOfPack(String packId) {
        for (Pack pack : PACKS) {
            if (pack.id().equals(packId)) {
                return pack.module();
            }
        }
        return RES;
    }

    /**
     * Whether a file found in a folder without an install record is treated as part of the pack, so it is deleted
     * when the new release does not list it. Core files count only under res/ and docs/, or as Forge jars at the top
     * level, so unrelated files the user keeps in the folder are left alone.
     */
    public static boolean ownsForAdoption(String pack, String path) {
        if (isKept(path) || !pack.equals(packFor(path))) {
            return false;
        }
        if (!CORE_PACK.equals(pack)) {
            return true;
        }
        if (path.startsWith("res/") || path.startsWith("docs/")) {
            return true;
        }
        return isTopLevel(path) && path.startsWith("forge") && path.endsWith(".jar");
    }

    /** User files an update never deletes, even when no manifest lists them. */
    public static boolean isKept(String path) {
        return path.equals("forge.profile.properties") || path.startsWith("res/skins/") || path.endsWith(".l4j.ini");
    }

    /** The plane folder under res/adventure a path is in, or null. Planes are what Forge Adventure lists to play. */
    public static String adventurePlane(String path) {
        if (!path.startsWith("res/adventure/")) {
            return null;
        }
        int end = path.indexOf('/', "res/adventure/".length());
        return end < 0 ? null : path.substring(0, end);
    }

    private static boolean isTopLevel(String path) {
        return path.indexOf('/') < 0;
    }

    private static Predicate<String> inFolders(String... folders) {
        return p -> {
            for (String folder : folders) {
                if (p.startsWith("res/" + folder + "/")) {
                    return true;
                }
            }
            return false;
        };
    }
}
