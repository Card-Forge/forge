package forge.launcher;

import org.testng.annotations.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

public class UserDataTest {
    @Test
    public void defaultsFollowForgeProfileProperties() throws IOException {
        Path install = Files.createTempDirectory("inst");
        Path home = Path.of("/home/me");

        UserData windows = UserData.locate(install, "Windows 11", Map.of("APPDATA", "C:\\Roaming", "LOCALAPPDATA", "C:\\Local"), home);
        assertEquals(windows.userDir(), Path.of("C:\\Roaming", "Forge"));
        assertEquals(windows.contentDir(), Path.of("C:\\Local", "Forge", "Cache"));

        UserData blank = UserData.locate(install, "Windows 11", Map.of("APPDATA", "", "LOCALAPPDATA", ""), home);
        assertEquals(blank.userDir(), home.resolve(".forge").resolve("Forge"));
        assertEquals(blank.contentDir(), home.resolve(".forge").resolve("Forge").resolve("Cache"));

        UserData linux = UserData.locate(install, "Linux", Map.of(), home);
        assertEquals(linux.userDir(), home.resolve(".forge"));
        assertEquals(linux.contentDir(), home.resolve(".cache/forge"));

        UserData mac = UserData.locate(install, "Mac OS X", Map.of(), home);
        assertEquals(mac.userDir(), home.resolve("Library/Application Support/Forge"));
        assertEquals(mac.contentDir(), home.resolve("Library/Caches/Forge"));
    }

    @Test
    public void profilePropertiesOverrideTheDefaults() throws IOException {
        Path install = Files.createTempDirectory("inst");
        Path custom = Files.createTempDirectory("custom");
        Files.writeString(install.resolve("forge.profile.properties"), "userDir=" + custom.toString().replace("\\", "/") + "\ncacheDir=\n");

        UserData dirs = UserData.locate(install, "Linux", Map.of(), Path.of("/home/me"));

        assertEquals(dirs.userDir(), custom);
        assertFalse(dirs.userDirIsForges());
        assertEquals(dirs.contentDir(), Path.of("/home/me/.cache/forge"));
        assertTrue(dirs.contentDirIsForges());
    }

    @Test
    public void portableFoldersCountAsForges() throws IOException {
        Path install = Files.createTempDirectory("inst");
        Files.writeString(install.resolve("forge.profile.properties"), "userDir=user\ncacheDir=cache\n");

        UserData dirs = UserData.locate(install, "Linux", Map.of(), Path.of("/home/me"));

        assertEquals(dirs.userDir(), install.resolve("user"));
        assertTrue(dirs.userDirIsForges());
        assertTrue(dirs.contentDirIsForges());
    }

    @Test
    public void setFolderKeepsOtherSettingsAndStaysPortable() throws IOException {
        Path install = Files.createTempDirectory("inst");
        Path elsewhere = Files.createTempDirectory("elsewhere");
        Files.writeString(install.resolve("forge.profile.properties"), "cacheDir=cache\ndecksDir=/decks\n");

        UserData.setFolder(install, UserData.USER_KEY, install.resolve("data/user"));
        UserData.setFolder(install, UserData.CONTENT_KEY, elsewhere);
        UserData dirs = UserData.locate(install, "Linux", Map.of(), Path.of("/home/me"));

        assertEquals(dirs.userDir(), install.resolve("data/user"));
        assertEquals(dirs.contentDir(), elsewhere);
        assertTrue(Files.readString(install.resolve("forge.profile.properties")).contains("userDir=data/user"));
        assertTrue(Files.readString(install.resolve("forge.profile.properties")).contains("decksDir=/decks"));
    }

    @Test
    public void forgetsOnlyMissingFoldersAndThenTheProfile() throws IOException {
        Path install = Files.createTempDirectory("inst");
        Path profile = install.resolve("forge.profile.properties");
        Files.createDirectories(install.resolve("cache"));
        Files.writeString(profile, "userDir=user\ncacheDir=cache\ndecksDir=/decks\n");

        UserData.forgetMissingFolders(install);
        String kept = Files.readString(profile);
        assertFalse(kept.contains("userDir"));
        assertTrue(kept.contains("cacheDir=cache"));
        assertTrue(kept.contains("decksDir=/decks"));

        Files.writeString(profile, "userDir=user\ncacheDir=\n");
        UserData.forgetMissingFolders(install);
        assertFalse(Files.exists(profile));
    }

    @Test
    public void deletesOnlyForgesDefaultFolderWithItsData() throws IOException {
        Path home = Files.createTempDirectory("home");
        Path install = Files.createDirectories(home.resolve("Forge"));
        Path data = Files.createDirectories(home.resolve(".forge"));

        assertFalse(UserData.canDelete(data, true, UserData.USER_MARKER, install));
        Files.createDirectories(data.resolve("preferences"));
        assertTrue(UserData.canDelete(data, true, UserData.USER_MARKER, install));
        // a folder the user chose, such as Documents, holds their own files beside Forge's
        assertFalse(UserData.canDelete(data, false, UserData.USER_MARKER, install));
        Files.createDirectories(install.resolve("preferences"));
        assertFalse(UserData.canDelete(home, true, UserData.USER_MARKER, install));
    }
}
