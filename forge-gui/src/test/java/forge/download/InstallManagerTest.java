package forge.download;

import org.testng.annotations.Test;

import java.io.StringReader;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNull;

public class InstallManagerTest {
    private static StringReader manifest(String version, String cardsHash) {
        return new StringReader("{\"version\":\"" + version + "\",\"packs\":["
                + "{\"id\":\"res-cards\",\"sha256\":\"" + cardsHash + "\"},"
                + "{\"id\":\"forge-gui-desktop\",\"sha256\":\"d\"}]}");
    }

    @Test
    public void aReleaseIsNewerWhenAnInstalledPackChanged() {
        // every daily snapshot has the same version, so only the pack hashes tell a new one apart
        assertEquals(InstallManager.newerRelease(manifest("2.0.17-SNAPSHOT", "a"), manifest("2.0.17-SNAPSHOT", "b")), "2.0.17-SNAPSHOT");
        assertNull(InstallManager.newerRelease(manifest("2.0.17-SNAPSHOT", "a"), manifest("2.0.17-SNAPSHOT", "a")));
    }
}
