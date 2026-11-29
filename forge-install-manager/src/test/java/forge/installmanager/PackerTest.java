package forge.installmanager;

import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotEquals;
import static org.testng.Assert.assertTrue;

public class PackerTest {
    static final List<String> RELEASE_FILES = List.of("forge.sh", "res/editions/a.txt",
            "res/adventure/a.txt", "res/languages/en-US.properties", "res/languages/de-DE.properties", "res/defaults/d.txt");

    private Path release;

    static Path createRelease() throws IOException {
        Path dir = Files.createTempDirectory("release");
        for (String file : RELEASE_FILES) {
            write(dir, file, "content of " + file);
        }
        return dir;
    }

    static void write(Path dir, String file, String content) throws IOException {
        Path p = dir.resolve(file);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content);
    }

    @BeforeMethod
    public void setUp() throws IOException {
        release = createRelease();
    }

    @Test
    public void identicalInputGivesIdenticalArchives() throws Exception {
        Manifest first = Packer.pack(release, Files.createTempDirectory("out"), "v1");
        Files.setLastModifiedTime(release.resolve("forge.sh"), FileTime.fromMillis(0));
        Manifest second = Packer.pack(release, Files.createTempDirectory("out"), "v1");
        for (Manifest.Pack m : first.packs) {
            assertEquals(second.pack(m.id).sha256, m.sha256, m.id);
        }
    }

    @Test
    public void nestedZipsDoNotDependOnEntryTimesOrOrder() throws Exception {
        Files.createDirectories(release.resolve("res/cardsfolder"));
        writeZip(release.resolve("res/cardsfolder/cardsfolder.zip"), 1_000_000_000_000L, "a/a.txt", "b/b.txt");
        Manifest first = Packer.pack(release, Files.createTempDirectory("out"), "v1");
        writeZip(release.resolve("res/cardsfolder/cardsfolder.zip"), 1_700_000_000_000L, "b/b.txt", "a/a.txt");
        Manifest second = Packer.pack(release, Files.createTempDirectory("out"), "v1");
        assertEquals(second.pack("res-cards").sha256, first.pack("res-cards").sha256);
    }

    private static void writeZip(Path zip, long time, String... entries) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            for (String name : entries) {
                ZipEntry e = new ZipEntry(name);
                e.setTime(time);
                out.putNextEntry(e);
                out.write(("content of " + name).getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
    }

    @Test
    public void everyFileBelongsToExactlyOneModule() throws Exception {
        Manifest manifest = Packer.pack(release, Files.createTempDirectory("out"), "v1");
        List<String> listed = new ArrayList<>();
        manifest.packs.forEach(m -> listed.addAll(m.files));
        assertEquals(listed.size(), RELEASE_FILES.size());
        assertEquals(new HashSet<>(listed), new HashSet<>(RELEASE_FILES));
    }

    @Test
    public void manifestRoundTrips() throws Exception {
        Path out = Files.createTempDirectory("out");
        Manifest written = Packer.pack(release, out, "v1");
        Manifest read = Manifest.read(out.resolve("manifest.json"));
        assertEquals(read.version, "v1");
        assertEquals(read.packs.size(), written.packs.size());
        assertEquals(read.modules.size(), ModuleLayout.MODULES.size());
        assertEquals(read.module("adventure-editor").requires, "forge-gui-mobile-dev");
        for (Manifest.Pack m : written.packs) {
            Manifest.Pack r = read.pack(m.id);
            assertEquals(r.sha256, m.sha256);
            assertEquals(r.files, m.files);
            assertEquals(r.module, m.module);
            assertTrue(Files.size(out.resolve(r.archive)) == r.size);
        }
    }

    @Test
    public void changingOneFileChangesOnlyItsModule() throws Exception {
        Manifest before = Packer.pack(release, Files.createTempDirectory("out"), "v1");
        write(release, "res/adventure/a.txt", "changed");
        Manifest after = Packer.pack(release, Files.createTempDirectory("out"), "v2");
        Set<String> changed = new HashSet<>();
        for (Manifest.Pack m : after.packs) {
            if (!m.sha256.equals(before.pack(m.id).sha256)) {
                changed.add(m.id);
            }
        }
        assertEquals(changed, Set.of("forge-gui-mobile-dev"));
        assertNotEquals(after.pack("forge-gui-mobile-dev").sha256, before.pack("forge-gui-mobile-dev").sha256);
    }
}
