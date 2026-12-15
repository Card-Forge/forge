package forge.launcher;

import forge.update.AssetManifest;
import forge.update.IncrementalUpdater;
import forge.update.ReleaseModules;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

/** What a release offers and what an install folder holds of it. */
final class Release {
    private Release() {
    }

    static boolean hasRecord(Path installDir) {
        return IncrementalUpdater.recordFile(installDir.toFile()).isFile();
    }

    /** The ticked modules plus required ones and those a ticked module needs. */
    static Set<String> withDependencies(AssetManifest release, Set<String> wanted) {
        Set<String> result = new HashSet<>(wanted);
        for (AssetManifest.Module m : release.modules().values()) {
            if (m.required()) {
                result.add(m.id());
            }
        }
        for (AssetManifest.Module m : release.modules().values()) {
            if (result.contains(m.id()) && m.requires() != null) {
                result.add(m.requires());
            }
        }
        return result;
    }

    static boolean hasGui(AssetManifest release, Set<String> modules) {
        return release.modules().values().stream().anyMatch(m -> m.gui() && modules.contains(m.id()));
    }

    /** Modules with at least one of their files in a folder the launcher did not install. */
    static Set<String> detectInstalled(Path installDir, AssetManifest release) {
        Set<String> result = new HashSet<>();
        release.files().values().forEach(e -> {
            if (Files.isRegularFile(installDir.resolve(e.path()))) {
                result.add(e.module());
            }
        });
        return result;
    }

    /**
     * Which files of a folder without an install record count as Forge's, so an update deletes them when the release
     * does not list them. User files are never Forge's: custom skins, Adventure planes the release lacks, the profile
     * and launcher settings, and anything outside res/ and the top-level Forge files. docs/ is left alone because a
     * release unpacked straight into a home folder would otherwise claim the user's own docs folder.
     */
    static Predicate<String> owned(AssetManifest release) {
        Set<String> planes = new HashSet<>();
        release.entries().forEach(e -> {
            String plane = adventurePlane(e.path());
            if (plane != null) {
                planes.add(plane);
            }
        });
        return path -> {
            if (isKept(path)) {
                return false;
            }
            String plane = adventurePlane(path);
            if (plane != null) {
                return planes.contains(plane);
            }
            if (path.startsWith("res/")) {
                return true;
            }
            boolean topLevel = path.indexOf('/') < 0;
            return topLevel && (!ReleaseModules.of(path).equals(ReleaseModules.RES)
                    || path.startsWith("forge") && path.endsWith(".jar"));
        };
    }

    private static boolean isKept(String path) {
        return path.equals("forge.profile.properties") || path.startsWith("res/skins/") || path.endsWith(".l4j.ini");
    }

    /** The plane folder under res/adventure a path is in, with a trailing slash, or null. */
    private static String adventurePlane(String path) {
        if (!path.startsWith("res/adventure/")) {
            return null;
        }
        int end = path.indexOf('/', "res/adventure/".length());
        return end < 0 ? null : path.substring(0, end + 1);
    }

    /** The channel the installed build came from, so an update stays on it; release when it cannot tell. */
    static String channelOf(Path installDir) throws IOException {
        AssetManifest record = IncrementalUpdater.installed(installDir.toFile());
        if (record != null && record.version() != null) {
            return record.version().contains("SNAPSHOT") ? "snapshot" : "release";
        }
        if (!Files.isDirectory(installDir)) {
            return "release";
        }
        try (Stream<Path> entries = Files.list(installDir)) {
            return entries.map(p -> p.getFileName().toString())
                    .anyMatch(n -> n.startsWith("forge-gui-") && n.endsWith(".jar") && n.contains("SNAPSHOT")) ? "snapshot" : "release";
        }
    }

    /** Whether the folder holds Forge: update state, or Forge's English strings next to a Forge launcher or jar. */
    static boolean isForgeInstall(Path folder) throws IOException {
        if (Files.isDirectory(folder.resolve(IncrementalUpdater.STATE_DIR))) {
            return true;
        }
        if (!Files.isRegularFile(folder.resolve("res/languages/en-US.properties"))) {
            return false;
        }
        if (Files.isRegularFile(folder.resolve("forge.exe")) || Files.isRegularFile(folder.resolve("forge.sh"))) {
            return true;
        }
        try (Stream<Path> entries = Files.list(folder)) {
            return entries.map(p -> p.getFileName().toString())
                    .anyMatch(n -> n.startsWith("forge-gui-") && n.endsWith("-jar-with-dependencies.jar"));
        }
    }

    /** Whether the folder is empty, missing, or holds a Forge install, so it is safe to install into. */
    static boolean looksLikeForge(Path folder) throws IOException {
        return !hasFiles(folder) || isForgeInstall(folder);
    }

    static boolean hasFiles(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) {
            return false;
        }
        try (Stream<Path> entries = Files.list(folder)) {
            return entries.findAny().isPresent();
        }
    }

    /** The folder itself when it is empty or holds Forge, else a Forge folder inside it, so other files are never touched. */
    static Path safeFolder(Path folder) {
        try {
            return looksLikeForge(folder) ? folder : folder.resolve("Forge");
        } catch (IOException e) {
            return folder.resolve("Forge");
        }
    }

    /**
     * Whether a client runs from this folder. Windows locks a running client's jar, so it cannot be renamed; other
     * systems lock nothing, but show the jar in the process's command line.
     */
    private static final String PROBE = ".check";

    /** Puts back a jar that a check stopped between its two renames left renamed. */
    static void restoreProbes(Path installDir) throws IOException {
        List<Path> probes;
        try (Stream<Path> entries = Files.list(installDir)) {
            probes = entries.filter(p -> p.getFileName().toString().endsWith("-jar-with-dependencies.jar" + PROBE)).toList();
        } catch (NoSuchFileException e) {
            return;
        }
        for (Path probe : probes) {
            String name = probe.getFileName().toString();
            Path jar = probe.resolveSibling(name.substring(0, name.length() - PROBE.length()));
            if (Files.exists(jar)) {
                Files.delete(probe);
            } else {
                Files.move(probe, jar);
            }
        }
    }

    static boolean clientRunning(Path installDir) throws IOException {
        if (Integration.WINDOWS) {
            restoreProbes(installDir);
        }
        List<Path> jars;
        try (Stream<Path> entries = Files.list(installDir)) {
            jars = entries.filter(p -> p.getFileName().toString().endsWith("-jar-with-dependencies.jar")).toList();
        } catch (NoSuchFileException e) {
            return false;
        }
        if (Integration.WINDOWS) {
            for (Path jar : jars) {
                Path probe = jar.resolveSibling(jar.getFileName() + PROBE);
                try {
                    Files.move(jar, probe);
                } catch (IOException e) {
                    return true;
                }
                try {
                    Files.move(probe, jar);
                } catch (IOException e) {
                    // the next check puts the jar back; until then the client cannot start, so it counts as running
                    return true;
                }
            }
            return false;
        }
        List<String> names = jars.stream().map(p -> p.getFileName().toString()).toList();
        return ProcessHandle.allProcesses().anyMatch(p -> p.info().commandLine()
                .map(line -> names.stream().anyMatch(line::contains)).orElse(false));
    }

    /** Deletes every file the install record lists, then the update state. Files the user added stay. */
    static void uninstall(Path installDir) throws IOException {
        AssetManifest record = IncrementalUpdater.installed(installDir.toFile());
        if (record == null) {
            throw new IOException("Forge was not installed by the launcher in " + installDir);
        }
        Set<String> paths = new HashSet<>(record.files().keySet());
        paths.addAll(record.packs().keySet());
        for (String path : paths) {
            deleteFile(installDir, installDir.resolve(path));
        }
        deleteTree(installDir.resolve(IncrementalUpdater.STATE_DIR));
    }

    /** Deletes a file and then each parent folder it leaves empty, up to the install folder. */
    private static void deleteFile(Path installDir, Path path) throws IOException {
        Files.deleteIfExists(path);
        Path dir = path.getParent();
        while (dir != null && !dir.equals(installDir) && dir.startsWith(installDir)) {
            try (Stream<Path> children = Files.list(dir)) {
                if (children.findAny().isPresent()) {
                    return;
                }
            }
            Files.delete(dir);
            dir = dir.getParent();
        }
    }

    /** Copies a folder's files into another folder, replacing any of the same name there. */
    static void copyTree(Path from, Path to) throws IOException {
        Files.walkFileTree(from, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(to.resolve(from.relativize(d)));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.copy(file, to.resolve(from.relativize(file)), StandardCopyOption.REPLACE_EXISTING);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** Deletes a folder and what is in it. A linked folder inside, such as a Windows junction, loses only the link. */
    static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Files.walkFileTree(dir, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) throws IOException {
                // Java sees a junction as a directory that is also "other", and would otherwise walk into its target
                if (attrs.isOther() && !d.equals(dir)) {
                    Files.delete(d);
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path d, IOException e) throws IOException {
                if (e != null) {
                    throw e;
                }
                Files.delete(d);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
