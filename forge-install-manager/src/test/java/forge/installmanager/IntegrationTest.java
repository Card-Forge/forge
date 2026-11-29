package forge.installmanager;

import org.testng.annotations.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

public class IntegrationTest {
    @Test
    public void linuxShortcutsFollowInstalledGuis() throws IOException {
        Path install = Files.createTempDirectory("inst");
        Path menu = Files.createTempDirectory("menu");
        Path desktop = Files.createTempDirectory("desktop");

        List<String> created = Integration.syncShortcuts(install, Set.of("res", "forge-gui-desktop", "forge-gui-mobile-dev"),
                true, true, List.of(), false, menu, desktop);

        assertTrue(Files.readString(menu.resolve("forge.desktop")).contains("Exec=sh \"" + install.resolve("forge.sh") + "\""));
        assertTrue(Files.exists(menu.resolve("forge-adventure.desktop")));
        assertFalse(Files.exists(menu.resolve("forge-install-manager.desktop")));
        assertTrue(Files.exists(desktop.resolve("forge.desktop")));
        assertTrue(Files.exists(desktop.resolve("forge-adventure.desktop")));
        assertFalse(Files.exists(desktop.resolve("forge-install-manager.desktop")));
        assertEquals(created.size(), 4);

        List<String> after = Integration.syncShortcuts(install, Set.of("res", "forge-gui-desktop"), true, false, created, false, menu, desktop);

        assertFalse(Files.exists(menu.resolve("forge-adventure.desktop")));
        assertFalse(Files.exists(desktop.resolve("forge.desktop")));
        assertTrue(Files.exists(menu.resolve("forge.desktop")));
        assertEquals(after.size(), 1);
    }

    @Test
    public void leavesShortcutsItDidNotCreate() throws IOException {
        Path install = Files.createTempDirectory("inst");
        Path menu = Files.createTempDirectory("menu");
        Path desktop = Files.createTempDirectory("desktop");
        Files.writeString(desktop.resolve("forge.desktop"), "another Forge install");

        List<String> created = Integration.syncShortcuts(install, Set.of("res", "forge-gui-desktop"), false, true,
                List.of(), false, menu, desktop);

        assertEquals(Files.readString(desktop.resolve("forge.desktop")), "another Forge install");
        assertTrue(created.isEmpty());
    }
}
