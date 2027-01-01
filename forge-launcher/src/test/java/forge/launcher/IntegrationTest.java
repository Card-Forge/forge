package forge.launcher;

import org.testng.annotations.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

public class IntegrationTest {
    @Test
    public void linuxShortcutOpensTheLauncher() throws IOException {
        Path install = Files.createTempDirectory("inst");
        Path menu = Files.createTempDirectory("menu");
        Path desktop = Files.createTempDirectory("desktop");

        List<String> created = Integration.syncShortcuts(install, true, true, List.of(), false, menu, desktop);

        assertTrue(Files.readString(menu.resolve("forge-launcher.desktop"))
                .contains("-jar \"" + install.resolve("forge-launcher.jar") + "\" run --dir \"" + install + "\""));
        assertTrue(Files.exists(desktop.resolve("forge-launcher.desktop")));
        assertEquals(created.size(), 2);

        List<String> after = Integration.syncShortcuts(install, true, false, created, false, menu, desktop);

        assertFalse(Files.exists(desktop.resolve("forge-launcher.desktop")));
        assertTrue(Files.exists(menu.resolve("forge-launcher.desktop")));
        assertEquals(after.size(), 1);
    }

    @Test
    public void leavesShortcutsItDidNotCreate() throws IOException {
        Path install = Files.createTempDirectory("inst");
        Path menu = Files.createTempDirectory("menu");
        Path desktop = Files.createTempDirectory("desktop");
        Files.writeString(desktop.resolve("forge-launcher.desktop"), "another Forge install");

        List<String> created = Integration.syncShortcuts(install, false, true, List.of(), false, menu, desktop);

        assertEquals(Files.readString(desktop.resolve("forge-launcher.desktop")), "another Forge install");
        assertTrue(created.isEmpty());
    }
}
