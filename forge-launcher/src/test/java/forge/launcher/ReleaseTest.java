package forge.launcher;

import forge.update.AssetManifest;
import forge.update.IncrementalUpdater;
import forge.update.ManifestGenerator;
import org.testng.SkipException;
import org.testng.annotations.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;

public class ReleaseTest {
    /** A check stopped between its renames must not leave Forge without its jar, or count as running ever after. */
    @Test
    public void restoresAJarLeftRenamedByACheck() throws IOException {
        Path install = Files.createTempDirectory("inst");
        Path desktop = install.resolve("forge-gui-desktop-2.0-jar-with-dependencies.jar");
        Path mobile = install.resolve("forge-gui-mobile-dev-2.0-jar-with-dependencies.jar");
        Files.writeString(install.resolve(desktop.getFileName() + ".check"), "desktop");
        Files.writeString(mobile, "mobile");
        Files.writeString(install.resolve(mobile.getFileName() + ".check"), "stale");

        Release.restoreProbes(install);

        assertEquals(Files.readString(desktop), "desktop");
        assertEquals(Files.readString(mobile), "mobile");
        try (Stream<Path> files = Files.list(install)) {
            assertEquals(files.count(), 2);
        }
    }

    @Test
    public void adoptionDeletesStrayForgeFilesButKeepsUserFiles() throws IOException {
        Predicate<String> owned = Release.owned(release("1.0", "res/adventure/common/world.json"));

        assertTrue(owned.test("res/adventure/common/old.json"));
        assertTrue(owned.test("forge-gui-desktop-2.0.16-jar-with-dependencies.jar"));
        assertFalse(owned.test("res/skins/"));
        assertFalse(owned.test("res/adventure/my-plane/"));
        assertFalse(owned.test("forge.profile.properties"));
        assertFalse(owned.test("forge.l4j.ini"));
        assertFalse(owned.test("notes.txt"));
        assertFalse(owned.test("docs/"));
        assertFalse(owned.test("userdata/"));
    }

    @Test
    public void uninstallRemovesInstalledFilesAndKeepsUserFiles() throws IOException {
        Path inst = Files.createTempDirectory("inst");
        record(inst, release("1.0", "forge.sh", "res/a.txt"));
        write(inst, "forge.sh");
        write(inst, "res/a.txt");
        write(inst, "res/skins/mine/x.png");
        write(inst, "forge.profile.properties");

        Release.uninstall(inst);

        try (Stream<Path> files = Files.walk(inst)) {
            assertEquals(files.filter(Files::isRegularFile).map(p -> inst.relativize(p).toString().replace('\\', '/')).sorted().toList(),
                    List.of("forge.profile.properties", "res/skins/mine/x.png"));
        }
        assertFalse(Files.exists(inst.resolve(IncrementalUpdater.STATE_DIR)));
    }

    @Test
    public void uninstallRefusesAFolderWithoutAnInstallRecord() throws IOException {
        Path inst = Files.createTempDirectory("inst");
        write(inst, "forge.sh");

        assertThrows(IOException.class, () -> Release.uninstall(inst));
        assertTrue(Files.exists(inst.resolve("forge.sh")));
    }

    @Test
    public void installsOnlyIntoAnEmptyOrForgeFolder() throws IOException {
        assertTrue(Release.looksLikeForge(Files.createTempDirectory("empty")));
        Path downloads = Files.createTempDirectory("downloads");
        write(downloads, "notes.txt");
        write(downloads, "res/editions/a.txt");
        assertFalse(Release.looksLikeForge(downloads));
        assertEquals(Release.safeFolder(downloads), downloads.resolve("Forge"));

        write(downloads, "res/languages/en-US.properties");
        write(downloads, "forge.exe");
        assertTrue(Release.looksLikeForge(downloads));
    }

    @Test
    public void channelFollowsTheInstalledBuild() throws IOException {
        Path snapshot = Files.createTempDirectory("snapshot");
        write(snapshot, "forge-gui-desktop-2.0.17-SNAPSHOT-jar-with-dependencies.jar");
        assertEquals(Release.channelOf(snapshot), "snapshot");

        Path release = Files.createTempDirectory("release");
        write(release, "forge-gui-desktop-2.0.17-jar-with-dependencies.jar");
        assertEquals(Release.channelOf(release), "release");
        record(release, release("2.0.17-SNAPSHOT-11.29", "res/a.txt"));
        assertEquals(Release.channelOf(release), "snapshot");
    }

    @Test
    public void deleteTreeLeavesLinkedFoldersAlone() throws IOException, InterruptedException {
        Path root = Files.createTempDirectory("tree");
        Path outside = Files.createDirectories(root.resolve("outside"));
        Files.writeString(outside.resolve("keep.txt"), "keep me");
        Path dir = Files.createDirectories(root.resolve("dir"));
        Path link = dir.resolve("link");
        if (System.getProperty("os.name").startsWith("Windows")) {
            // a junction needs no admin rights, unlike a symbolic link
            new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), outside.toString()).start().waitFor();
        } else {
            Files.createSymbolicLink(link, outside);
        }
        if (!Files.exists(link)) {
            throw new SkipException("cannot create a link here");
        }

        Release.deleteTree(dir);

        assertFalse(Files.exists(dir));
        assertEquals(Files.readString(outside.resolve("keep.txt")), "keep me");
    }

    /** A published manifest over one archive holding the given paths. */
    private static AssetManifest release(String version, String... paths) throws IOException {
        Path dir = Files.createTempDirectory("server");
        Path archive = dir.resolve(AssetManifest.MAIN_ARCHIVE);
        try (OutputStream out = Files.newOutputStream(archive); ZipOutputStream zip = new ZipOutputStream(out)) {
            for (String path : paths) {
                zip.putNextEntry(new ZipEntry(path));
                zip.closeEntry();
            }
        }
        Path manifest = dir.resolve(AssetManifest.FILE_NAME);
        ManifestGenerator.main(new String[] {manifest.toString(), version, archive.toString()});
        return AssetManifest.read(manifest.toFile());
    }

    private static void record(Path inst, AssetManifest manifest) throws IOException {
        Path file = IncrementalUpdater.recordFile(inst.toFile()).toPath();
        Files.createDirectories(file.getParent());
        manifest.write(file.toFile());
    }

    private static void write(Path dir, String path) throws IOException {
        Path file = dir.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "x");
    }
}
