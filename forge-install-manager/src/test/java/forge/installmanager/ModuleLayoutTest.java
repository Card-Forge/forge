package forge.installmanager;

import org.testng.annotations.Test;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNull;

public class ModuleLayoutTest {
    @Test
    public void assignsReleaseFilesToPacks() {
        assertEquals(ModuleLayout.packFor("res/adventure/common/x.png"), "forge-gui-mobile-dev");
        assertEquals(ModuleLayout.packFor("forge-gui-mobile-dev-2.0.08-SNAPSHOT-jar-with-dependencies.jar"), "forge-gui-mobile-dev");
        assertEquals(ModuleLayout.packFor("forge-adventure.exe"), "forge-gui-mobile-dev");
        assertEquals(ModuleLayout.packFor("adventure-editor-jar-with-dependencies.jar"), "adventure-editor");
        assertEquals(ModuleLayout.packFor("forge-gui-desktop-2.0.08-jar-with-dependencies.jar"), "forge-gui-desktop");
        assertEquals(ModuleLayout.packFor("forge.sh"), "forge-gui-desktop");
        assertEquals(ModuleLayout.packFor("res/cardsfolder/cardsfolder.zip"), "res-cards");
        assertEquals(ModuleLayout.packFor("res/languages/de-DE.properties"), "res-assets");
        assertEquals(ModuleLayout.packFor("forge-install-manager.jar"), "res-core");
        assertEquals(ModuleLayout.packFor("res/defaults/x.txt"), "res-core");
    }

    @Test
    public void resPacksBelongToTheResModule() {
        assertEquals(ModuleLayout.moduleOfPack("res-cards"), "res");
        assertEquals(ModuleLayout.moduleOfPack("res-core"), "res");
        assertEquals(ModuleLayout.moduleOfPack("forge-gui-desktop"), "forge-gui-desktop");
    }

    @Test
    public void findsTheAdventurePlaneOfAPath() {
        assertEquals(ModuleLayout.adventurePlane("res/adventure/Shandalar/world.json"), "res/adventure/Shandalar");
        assertNull(ModuleLayout.adventurePlane("res/adventure/readme.txt"));
        assertNull(ModuleLayout.adventurePlane("res/editions/a.txt"));
    }
}
