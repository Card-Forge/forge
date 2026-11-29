package forge.installmanager;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** Which pack archives to download and which files to delete to bring an install folder to a release. */
public final class UpdatePlan {
    private final List<Manifest.Pack> download;
    private final List<String> delete;
    private final Set<String> wantedPacks;

    private UpdatePlan(List<Manifest.Pack> download, List<String> delete, Set<String> wantedPacks) {
        this.download = download;
        this.delete = delete;
        this.wantedPacks = wantedPacks;
    }

    /**
     * @param installed the install record, or null for a folder installed some other way, whose files are then
     *                  matched against the pack layout instead
     * @param wanted    modules the user ticked; required modules and dependencies are added
     * @throws IllegalArgumentException when no module with a GUI would be installed
     */
    public static UpdatePlan create(Path installDir, Manifest installed, Manifest remote, Set<String> wanted) throws IOException {
        Set<String> modules = withDependencies(remote, wanted);
        if (!hasGui(remote, modules)) {
            throw new IllegalArgumentException("Choose at least one GUI");
        }
        // adopting a folder deletes files the layout claims, so a folder of unrelated files must never be adopted
        if (installed == null && !looksLikeForge(installDir)) {
            throw new IllegalArgumentException("Choose an empty folder or a Forge folder");
        }
        Set<String> packs = new HashSet<>();
        for (Manifest.Pack p : remote.packs) {
            if (modules.contains(p.module)) {
                packs.add(p.id);
            }
        }
        return installed == null
                ? adopt(installDir, remote, packs)
                : update(installed, remote, packs);
    }

    /** The ticked modules plus required ones and those a ticked module needs. */
    public static Set<String> withDependencies(Manifest remote, Set<String> wanted) {
        Set<String> result = new HashSet<>(wanted);
        for (Manifest.Module m : remote.modules) {
            if (m.required()) {
                result.add(m.id());
            }
        }
        for (Manifest.Module m : remote.modules) {
            if (result.contains(m.id()) && m.requires() != null) {
                result.add(m.requires());
            }
        }
        return result;
    }

    public static boolean hasGui(Manifest remote, Set<String> modules) {
        for (Manifest.Module m : remote.modules) {
            if (m.gui() && modules.contains(m.id())) {
                return true;
            }
        }
        return false;
    }

    private static UpdatePlan update(Manifest installed, Manifest remote, Set<String> wanted) {
        List<Manifest.Pack> download = new ArrayList<>();
        Set<String> delete = new TreeSet<>();
        for (Manifest.Pack p : remote.packs) {
            if (wanted.contains(p.id) && changed(installed, p)) {
                download.add(p);
            }
        }
        for (Manifest.Pack old : installed.packs) {
            Manifest.Pack p = wanted.contains(old.id) ? remote.pack(old.id) : null;
            Set<String> keep = p == null ? Set.of() : new HashSet<>(p.files);
            for (String file : old.files) {
                if (!keep.contains(file)) {
                    delete.add(file);
                }
            }
        }
        return new UpdatePlan(download, new ArrayList<>(delete), wanted);
    }

    /** Whether a release pack differs from the installed one; every pack differs when nothing is recorded. */
    public static boolean changed(Manifest installed, Manifest.Pack p) {
        Manifest.Pack old = installed == null ? null : installed.pack(p.id);
        return old == null || !old.sha256.equals(p.sha256);
    }

    private static UpdatePlan adopt(Path installDir, Manifest remote, Set<String> wanted) throws IOException {
        List<Manifest.Pack> download = new ArrayList<>();
        Set<String> listed = new HashSet<>();
        Set<String> releasePlanes = new HashSet<>();
        for (Manifest.Pack p : remote.packs) {
            for (String file : p.files) {
                String plane = ModuleLayout.adventurePlane(file);
                if (plane != null) {
                    releasePlanes.add(plane);
                }
            }
            if (wanted.contains(p.id)) {
                download.add(p);
                listed.addAll(p.files);
            }
        }
        List<String> delete = new ArrayList<>();
        for (String file : Packer.listFiles(installDir)) {
            String plane = ModuleLayout.adventurePlane(file);
            boolean userPlane = plane != null && !releasePlanes.contains(plane);
            if (!listed.contains(file) && !userPlane && ModuleLayout.ownsForAdoption(ModuleLayout.packFor(file), file)) {
                delete.add(file);
            }
        }
        return new UpdatePlan(download, delete, wanted);
    }

    /** The channel the installed build came from, so an update stays on it; release when it cannot tell. */
    public static String channelOf(Path installDir) throws IOException {
        Manifest installed = Manifest.readInstalled(installDir);
        if (installed != null) {
            return installed.version.contains("SNAPSHOT") ? "snapshot" : "release";
        }
        if (!Files.isDirectory(installDir)) {
            return "release";
        }
        try (var entries = Files.list(installDir)) {
            return entries.map(p -> p.getFileName().toString())
                    .anyMatch(n -> n.startsWith("forge-gui-") && n.endsWith(".jar") && n.contains("SNAPSHOT")) ? "snapshot" : "release";
        }
    }

    /**
     * Whether the folder holds Forge: an install record, the staging folder an interrupted run leaves, or Forge's
     * English strings next to a Forge launcher or jar.
     */
    public static boolean isForgeInstall(Path folder) throws IOException {
        if (Files.isRegularFile(folder.resolve(Manifest.INSTALLED_FILE_NAME)) || Files.isDirectory(folder.resolve(Applier.STAGING_DIR))) {
            return true;
        }
        if (!Files.isRegularFile(folder.resolve("res/languages/en-US.properties"))) {
            return false;
        }
        if (Files.isRegularFile(folder.resolve("forge.exe")) || Files.isRegularFile(folder.resolve("forge.sh"))) {
            return true;
        }
        try (var entries = Files.list(folder)) {
            return entries.map(p -> p.getFileName().toString())
                    .anyMatch(n -> n.startsWith("forge-gui-") && n.endsWith("-jar-with-dependencies.jar"));
        }
    }

    /** Whether the folder is empty, missing, or holds a Forge install, so it is safe to install into. */
    public static boolean looksLikeForge(Path folder) throws IOException {
        return !hasFiles(folder) || isForgeInstall(folder);
    }

    public static boolean hasFiles(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) {
            return false;
        }
        try (var entries = Files.list(folder)) {
            return entries.findAny().isPresent();
        }
    }

    /** The folder itself when it is empty or holds Forge, else a Forge folder inside it, so other files are never touched. */
    public static Path safeFolder(Path folder) {
        try {
            return looksLikeForge(folder) ? folder : folder.resolve("Forge");
        } catch (IOException e) {
            return folder.resolve("Forge");
        }
    }

    /** Modules with at least one of their files present in the folder. */
    public static Set<String> detectInstalled(Path installDir, Manifest remote) {
        Set<String> result = new HashSet<>();
        for (Manifest.Pack p : remote.packs) {
            for (String file : p.files) {
                if (Files.isRegularFile(installDir.resolve(file))) {
                    result.add(p.module);
                    break;
                }
            }
        }
        return result;
    }

    public static Set<String> installedModules(Manifest installed) {
        Set<String> result = new HashSet<>();
        installed.packs.forEach(p -> result.add(p.module));
        return result;
    }

    public List<Manifest.Pack> download() {
        return download;
    }

    /** Relative paths, sorted. */
    public List<String> delete() {
        return delete;
    }

    /** The packs the folder holds once the plan is applied. */
    public Set<String> wantedPacks() {
        return wantedPacks;
    }

    public boolean isEmpty() {
        return download.isEmpty() && delete.isEmpty();
    }
}
