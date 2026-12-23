package forge.util;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

public class ZipUtilBackupTest {
    private static File tempDir() throws IOException {
        return Files.createTempDirectory("zip-backup").toFile();
    }

    private static File zipWith(String... entries) throws IOException {
        final File zip = new File(tempDir(), "test.zip");
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zip))) {
            for (String entry : entries) {
                out.putNextEntry(new ZipEntry(entry));
                out.closeEntry();
            }
        }
        return zip;
    }

    @Test
    public void acceptsOnlyEntriesUnderRoot() throws IOException {
        Assert.assertTrue(ZipUtil.isBackupOf(zipWith("data/", "data/a.txt"), "data"));
        Assert.assertFalse(ZipUtil.isBackupOf(zipWith("data/a.txt", "other/b.txt"), "data"));
        Assert.assertFalse(ZipUtil.isBackupOf(zipWith("data/../b.txt"), "data"));
    }

    @Test
    public void rejectsFileThatIsNotZip() throws IOException {
        final File file = new File(tempDir(), "note.txt");
        Files.write(file.toPath(), "hello".getBytes());
        Assert.assertFalse(ZipUtil.isBackupOf(file, "data"));
    }

    @Test
    public void renamedClassicBackupKeepsExclusions() throws IOException {
        final File source = new File(tempDir(), "Forge");
        Assert.assertTrue(new File(source, "adventure").mkdirs());
        Assert.assertTrue(new File(source, "decks").mkdirs());
        final File target = tempDir();
        final String name = ZipUtil.newClsBackupName();

        ZipUtil.zip(source, target, name, true);

        try (ZipFile zip = new ZipFile(new File(target, name))) {
            Assert.assertNotNull(zip.getEntry("Forge/decks/"));
            Assert.assertNull(zip.getEntry("Forge/adventure/"));
        }
    }
}
