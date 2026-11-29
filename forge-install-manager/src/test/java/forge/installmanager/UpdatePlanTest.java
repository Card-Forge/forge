package forge.installmanager;

import org.testng.annotations.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;

public class UpdatePlanTest {
    private static final Set<String> DESKTOP = Set.of("forge-gui-desktop");

    private static Manifest.Pack pack(String id, String sha, String... files) {
        Manifest.Pack p = new Manifest.Pack();
        p.id = id;
        p.module = ModuleLayout.moduleOfPack(id);
        p.archive = "forge-pack-" + id + ".zip";
        p.sha256 = sha;
        p.files = List.of(files);
        return p;
    }

    private static Manifest manifest(Manifest.Pack... packs) {
        Manifest m = new Manifest();
        m.version = "v";
        m.modules = new ArrayList<>();
        for (ModuleLayout.ModuleInfo info : ModuleLayout.MODULES) {
            m.modules.add(Manifest.Module.of(info));
        }
        m.packs = List.of(packs);
        return m;
    }

    private static Manifest base(String coreSha, String cardsSha) {
        return manifest(pack("res-core", coreSha, "forge-install-manager.jar"),
                pack("res-cards", cardsSha, "res/editions/a.txt"),
                pack("res-assets", "a", "res/languages/en-US.properties"),
                pack("forge-gui-desktop", "d", "forge-gui-desktop-1.0-jar-with-dependencies.jar"),
                pack("forge-gui-mobile-dev", "m", "res/adventure/Shandalar/x.png"),
                pack("adventure-editor", "e", "adventure-editor-jar-with-dependencies.jar"));
    }

    private static Manifest installed(Manifest remote, String... packs) {
        return remote.only(Set.of(packs));
    }

    private static List<String> ids(UpdatePlan plan) {
        return plan.download().stream().map(p -> p.id).sorted().toList();
    }

    private static Path emptyDir() throws IOException {
        return Files.createTempDirectory("inst");
    }

    @Test
    public void identicalManifestsNeedNothing() throws IOException {
        Manifest remote = base("c", "k");
        UpdatePlan plan = UpdatePlan.create(emptyDir(), installed(remote, "res-core", "res-cards", "res-assets", "forge-gui-desktop"), remote, DESKTOP);
        assertTrue(plan.isEmpty());
    }

    @Test
    public void downloadsOnlyChangedPacks() throws IOException {
        UpdatePlan plan = UpdatePlan.create(emptyDir(), installed(base("c", "k"), "res-core", "res-cards", "res-assets", "forge-gui-desktop"), base("c", "k2"), DESKTOP);
        assertEquals(ids(plan), List.of("res-cards"));
        assertTrue(plan.delete().isEmpty());
    }

    @Test
    public void deletesFilesTheNewReleaseDropped() throws IOException {
        Manifest remote = manifest(pack("res-core", "c", "forge-install-manager.jar"), pack("res-cards", "k", "res/editions/a.txt"),
                pack("res-assets", "a", "res/languages/en-US.properties"),
                pack("forge-gui-desktop", "d2", "forge-gui-desktop-1.1-jar-with-dependencies.jar"));
        UpdatePlan plan = UpdatePlan.create(emptyDir(), installed(base("c", "k"), "res-core", "res-cards", "res-assets", "forge-gui-desktop"), remote, DESKTOP);
        assertEquals(ids(plan), List.of("forge-gui-desktop"));
        assertEquals(plan.delete(), List.of("forge-gui-desktop-1.0-jar-with-dependencies.jar"));
    }

    @Test
    public void untickingAModuleDeletesItsFiles() throws IOException {
        Manifest remote = base("c", "k");
        UpdatePlan plan = UpdatePlan.create(emptyDir(), installed(remote, "res-core", "res-cards", "res-assets", "forge-gui-desktop", "forge-gui-mobile-dev"), remote, DESKTOP);
        assertTrue(plan.download().isEmpty());
        assertEquals(plan.delete(), List.of("res/adventure/Shandalar/x.png"));
    }

    @Test
    public void resIsAlwaysInstalled() throws IOException {
        UpdatePlan plan = UpdatePlan.create(emptyDir(), null, base("c", "k"), DESKTOP);
        assertEquals(ids(plan), List.of("forge-gui-desktop", "res-assets", "res-cards", "res-core"));
    }

    @Test
    public void needsAtLeastOneGui() throws IOException {
        Path dir = emptyDir();
        assertThrows(IllegalArgumentException.class, () -> UpdatePlan.create(dir, null, base("c", "k"), Set.of()));
    }

    @Test
    public void editorBringsForgeAdventure() throws IOException {
        UpdatePlan plan = UpdatePlan.create(emptyDir(), null, base("c", "k"), Set.of("forge-gui-desktop", "adventure-editor"));
        assertTrue(ids(plan).contains("forge-gui-mobile-dev"));
        assertEquals(UpdatePlan.withDependencies(base("c", "k"), Set.of("adventure-editor")),
                Set.of("res", "adventure-editor", "forge-gui-mobile-dev"));
    }

    @Test
    public void adoptionDeletesStrayFilesButKeepsUserFiles() throws IOException {
        Path inst = emptyDir();
        for (String f : List.of("res/adventure/Shandalar/x.png", "res/adventure/Shandalar/old.txt", "res/adventure/MyPlane/world.json",
                "res/skins/mine/x.png", "forge.profile.properties", "notes.txt",
                "forge-gui-desktop-0.9-jar-with-dependencies.jar", "res/editions/a.txt", "res/languages/en-US.properties")) {
            PackerTest.write(inst, f, f);
        }
        UpdatePlan plan = UpdatePlan.create(inst, null, base("c", "k"), Set.of("forge-gui-desktop", "forge-gui-mobile-dev"));
        assertTrue(plan.adopting());
        assertEquals(plan.delete(), List.of("forge-gui-desktop-0.9-jar-with-dependencies.jar", "res/adventure/Shandalar/old.txt"));
    }

    @Test
    public void refusesAFolderWithOtherFilesThatIsNotForge() throws IOException {
        Path downloads = emptyDir();
        PackerTest.write(downloads, "notes.txt", "x");
        PackerTest.write(downloads, "some-tool.jar", "x");
        PackerTest.write(downloads, "res/icon.png", "x");
        assertFalse(UpdatePlan.looksLikeForge(downloads));
        assertThrows(IllegalArgumentException.class, () -> UpdatePlan.create(downloads, null, base("c", "k"), DESKTOP));
        assertTrue(Files.exists(downloads.resolve("some-tool.jar")));
    }

    @Test
    public void recognisesAForgeFolder() throws IOException {
        Path forge = emptyDir();
        PackerTest.write(forge, "res/editions/a.txt", "x");
        assertFalse(UpdatePlan.looksLikeForge(forge));
        makeForge(forge);
        assertTrue(UpdatePlan.looksLikeForge(forge));
        assertTrue(UpdatePlan.looksLikeForge(emptyDir()));
    }

    private static void makeForge(Path dir) throws IOException {
        PackerTest.write(dir, "res/languages/en-US.properties", "x");
        PackerTest.write(dir, "forge.exe", "x");
    }

    @Test
    public void adoptionKeepsLauncherSettingsAndOtherJars() throws IOException {
        Path inst = emptyDir();
        makeForge(inst);
        for (String f : List.of("forge.l4j.ini", "forge-adventure.l4j.ini", "some-tool.jar", "forge-gui-desktop-0.9-jar-with-dependencies.jar")) {
            PackerTest.write(inst, f, f);
        }
        UpdatePlan plan = UpdatePlan.create(inst, null, base("c", "k"), DESKTOP);
        assertEquals(plan.delete(), List.of("forge-gui-desktop-0.9-jar-with-dependencies.jar", "forge.exe"));
    }

    @Test
    public void channelFollowsTheInstalledBuild() throws IOException {
        Path snapshot = emptyDir();
        PackerTest.write(snapshot, "forge-gui-desktop-2.0.17-SNAPSHOT-jar-with-dependencies.jar", "x");
        assertEquals(UpdatePlan.channelOf(snapshot), "snapshot");
        Path release = emptyDir();
        PackerTest.write(release, "forge-gui-desktop-2.0.17-jar-with-dependencies.jar", "x");
        assertEquals(UpdatePlan.channelOf(release), "release");
        Manifest record = base("c", "k");
        record.version = "forge-installer-2.0.17-SNAPSHOT-11.29";
        record.write(release.resolve(Manifest.INSTALLED_FILE_NAME));
        assertEquals(UpdatePlan.channelOf(release), "snapshot");
    }

    @Test
    public void adoptionKeepsUserPlanesWhenForgeAdventureIsUnticked() throws IOException {
        Path inst = emptyDir();
        PackerTest.write(inst, "res/adventure/Shandalar/x.png", "x");
        PackerTest.write(inst, "res/adventure/MyPlane/world.json", "x");
        makeForge(inst);
        UpdatePlan plan = UpdatePlan.create(inst, null, base("c", "k"), DESKTOP);
        assertEquals(plan.delete(), List.of("forge.exe", "res/adventure/Shandalar/x.png"));
    }

    @Test
    public void detectsModulesByTheirFiles() throws IOException {
        Path inst = emptyDir();
        PackerTest.write(inst, "res/editions/a.txt", "x");
        assertFalse(UpdatePlan.detectInstalled(inst, base("c", "k")).contains("forge-gui-mobile-dev"));
        PackerTest.write(inst, "res/adventure/Shandalar/x.png", "x");
        assertTrue(UpdatePlan.detectInstalled(inst, base("c", "k")).contains("forge-gui-mobile-dev"));
    }

    @Test
    public void reportsInstalledModulesFromTheRecord() {
        Manifest remote = base("c", "k");
        assertEquals(UpdatePlan.installedModules(installed(remote, "res-core", "res-cards", "res-assets", "forge-gui-desktop")),
                Set.of("res", "forge-gui-desktop"));
    }
}
