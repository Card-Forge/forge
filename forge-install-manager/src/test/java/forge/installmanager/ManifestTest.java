package forge.installmanager;

import org.testng.annotations.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertThrows;

public class ManifestTest {
    private static Manifest parse(String json) throws IOException {
        return Manifest.read(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
    }

    private static String module(String archive, String file) {
        return "{\"version\":\"v\",\"modules\":[],\"packs\":[{\"id\":\"res-cards\",\"module\":\"res\",\"archive\":\"" + archive
                + "\",\"sha256\":\"ab\",\"size\":1,\"files\":[\"" + file + "\"]}]}";
    }

    @Test
    public void rejectsFilePathsOutsideTheInstallFolder() {
        assertThrows(IOException.class, () -> parse(module("forge-pack-res-cards.zip", "../evil.txt")));
        assertThrows(IOException.class, () -> parse(module("forge-pack-res-cards.zip", "/etc/passwd")));
        assertThrows(IOException.class, () -> parse(module("forge-pack-res-cards.zip", "C:/Windows/x")));
        assertThrows(IOException.class, () -> parse(module("forge-pack-res-cards.zip", "res\\\\..\\\\..\\\\x")));
    }

    @Test
    public void rejectsArchiveNamesWithFolders() {
        assertThrows(IOException.class, () -> parse(module("../../forge.exe", "res/a.txt")));
    }

    @Test
    public void rejectsModulesWithMissingFields() {
        assertThrows(IOException.class, () -> parse("{\"version\":\"v\",\"modules\":[],\"packs\":[{\"id\":\"res-cards\",\"archive\":\"a.zip\"}]}"));
    }

    @Test
    public void rejectsUserModulesWithMissingFields() {
        assertThrows(IOException.class, () -> parse("{\"version\":\"v\",\"modules\":[{\"name\":\"x\"}],\"packs\":[]}"));
    }

    @Test
    public void unreadableInstallRecordCountsAsNone() throws IOException {
        Path dir = Files.createTempDirectory("inst");
        assertNull(Manifest.readInstalled(dir));
        Files.writeString(dir.resolve(Manifest.INSTALLED_FILE_NAME), "{\"version\":\"v\",\"mod");
        assertNull(Manifest.readInstalled(dir));
    }
}
