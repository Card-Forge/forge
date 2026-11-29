package forge.installmanager;

import org.testng.SkipException;
import org.testng.annotations.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;

public class ApplierTest {
    private static final Applier.Progress SILENT = new Applier.Progress() {
        @Override
        public void status(String text) {
        }

        @Override
        public void bytes(Manifest.Pack pack, long done) {
        }
    };

    private static Applier applier(Path inst, Path server) {
        return new Applier(inst, server.toUri().toString(), SILENT);
    }

    private static void apply(Path inst, Path server, Manifest remote, Set<String> wanted) throws IOException {
        applier(inst, server).apply(UpdatePlan.create(inst, null, remote, wanted), remote);
    }

    @Test
    public void installsIntoEmptyFolder() throws IOException {
        Path server = Files.createTempDirectory("srv");
        Manifest remote = Packer.pack(PackerTest.createRelease(), server, "v1");
        Path inst = Files.createTempDirectory("inst");
        apply(inst, server, remote, Set.of("forge-gui-desktop", "forge-gui-mobile-dev"));

        for (String file : PackerTest.RELEASE_FILES) {
            assertEquals(Files.readString(inst.resolve(file)), "content of " + file);
        }
        Manifest record = Manifest.read(inst.resolve(Manifest.INSTALLED_FILE_NAME));
        Set<String> recorded = new HashSet<>();
        record.packs.forEach(m -> recorded.add(m.id));
        assertEquals(recorded, Set.of("forge-gui-desktop", "forge-gui-mobile-dev", "res-cards", "res-assets", "res-core"));
        assertFalse(Files.exists(inst.resolve(Applier.STAGING_DIR)));
    }

    @Test
    public void removingAModuleLeavesNoEmptyFolders() throws IOException {
        Path server = Files.createTempDirectory("srv");
        Manifest remote = Packer.pack(PackerTest.createRelease(), server, "v1");
        Path inst = Files.createTempDirectory("inst");
        apply(inst, server, remote, Set.of("forge-gui-desktop", "forge-gui-mobile-dev"));
        Manifest record = Manifest.read(inst.resolve(Manifest.INSTALLED_FILE_NAME));

        applier(inst, server).apply(UpdatePlan.create(inst, record, remote, Set.of("forge-gui-desktop")), remote);

        assertFalse(Files.exists(inst.resolve("res/adventure")));
        assertTrue(Files.exists(inst.resolve("res/languages")));
    }

    @Test
    public void updateKeepsTheRecordedShortcuts() throws IOException {
        Path server = Files.createTempDirectory("srv");
        Manifest remote = Packer.pack(PackerTest.createRelease(), server, "v1");
        Path inst = Files.createTempDirectory("inst");
        apply(inst, server, remote, Set.of("forge-gui-desktop"));
        Path recordFile = inst.resolve(Manifest.INSTALLED_FILE_NAME);
        Manifest record = Manifest.read(recordFile);
        record.shortcuts = List.of("menu/forge.desktop");
        record.desktopShortcut = false;
        record.write(recordFile);

        applier(inst, server).apply(UpdatePlan.create(inst, record, remote, Set.of("forge-gui-desktop", "forge-gui-mobile-dev")), remote);

        Manifest updated = Manifest.read(recordFile);
        assertEquals(updated.shortcuts, List.of("menu/forge.desktop"));
        assertEquals(updated.desktopShortcut, Boolean.FALSE);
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

        Applier.deleteTree(dir);

        assertFalse(Files.exists(dir));
        assertEquals(Files.readString(outside.resolve("keep.txt")), "keep me");
    }

    @Test
    public void uninstallRemovesInstalledFilesAndKeepsUserFiles() throws IOException {
        Path server = Files.createTempDirectory("srv");
        Manifest remote = Packer.pack(PackerTest.createRelease(), server, "v1");
        Path inst = Files.createTempDirectory("inst");
        apply(inst, server, remote, Set.of("forge-gui-desktop", "forge-gui-mobile-dev"));
        PackerTest.write(inst, "res/skins/mine/x.png", "mine");
        PackerTest.write(inst, "forge.profile.properties", "mine");

        Applier.uninstall(inst);

        assertEquals(Packer.listFiles(inst), List.of("forge.profile.properties", "res/skins/mine/x.png"));
    }

    @Test
    public void uninstallRefusesAFolderWithoutAnInstallRecord() throws IOException {
        Path inst = Files.createTempDirectory("inst");
        PackerTest.write(inst, "forge.sh", "x");

        assertThrows(IOException.class, () -> Applier.uninstall(inst));

        assertTrue(Files.exists(inst.resolve("forge.sh")));
    }

    @Test
    public void removesFilesLeftByAnInterruptedRun() throws IOException {
        Path server = Files.createTempDirectory("srv");
        Manifest remote = Packer.pack(PackerTest.createRelease(), server, "v1");
        Path inst = Files.createTempDirectory("inst");
        PackerTest.write(inst, "forge-gui-desktop-1.0-jar-with-dependencies.jar.part", "half");
        Files.createDirectories(inst.resolve(Applier.STAGING_DIR));

        apply(inst, server, remote, Set.of("forge-gui-desktop"));

        assertFalse(Files.exists(inst.resolve("forge-gui-desktop-1.0-jar-with-dependencies.jar.part")));
    }

    @Test
    public void hashMismatchChangesNothing() throws IOException {
        Path server = Files.createTempDirectory("srv");
        Manifest remote = Packer.pack(PackerTest.createRelease(), server, "v1");
        remote.pack("res-cards").sha256 = "0000";
        Path inst = Files.createTempDirectory("inst");
        PackerTest.write(inst, "res/adventure/old.txt", "keep me");
        PackerTest.write(inst, "res/languages/en-US.properties", "x");
        PackerTest.write(inst, "forge.exe", "x");

        assertThrows(IOException.class, () -> apply(inst, server, remote, Set.of("forge-gui-desktop")));

        assertEquals(Packer.listFiles(inst), List.of("forge.exe", "res/adventure/old.txt", "res/languages/en-US.properties"));
    }

    @Test
    public void rejectsEntriesOutsideTheFolder() throws IOException {
        Path server = Files.createTempDirectory("srv");
        Manifest remote = Packer.pack(PackerTest.createRelease(), server, "v1");
        Manifest.Pack evil = remote.pack("res-core");
        Path archive = server.resolve(evil.archive);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            zip.putNextEntry(new ZipEntry("../evil.txt"));
            zip.write(1);
            zip.closeEntry();
        }
        evil.sha256 = Packer.sha256(archive);
        evil.size = Files.size(archive);
        Path parent = Files.createTempDirectory("parent");
        Path inst = Files.createDirectory(parent.resolve("inst"));

        assertThrows(IOException.class, () -> apply(inst, server, remote, Set.of("forge-gui-desktop")));

        assertFalse(Files.exists(parent.resolve("evil.txt")));
    }

    @Test
    public void refusesReadOnlyFolderBeforeDownloading() throws IOException {
        Path server = Files.createTempDirectory("srv");
        Manifest remote = Packer.pack(PackerTest.createRelease(), server, "v1");
        Path inst = Files.createTempDirectory("inst");
        if (!inst.toFile().setWritable(false) || Files.isWritable(inst)) {
            throw new SkipException("Cannot make a folder read-only here");
        }
        try {
            assertThrows(IOException.class, () -> apply(inst, server, remote, Set.of("forge-gui-desktop")));
        } finally {
            inst.toFile().setWritable(true);
        }
        assertTrue(Packer.listFiles(inst).isEmpty());
    }
}
