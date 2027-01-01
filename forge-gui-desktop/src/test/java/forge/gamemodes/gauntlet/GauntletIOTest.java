package forge.gamemodes.gauntlet;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;

import forge.card.CardMockTestCase;
import forge.deck.Deck;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import org.testng.annotations.Test;

public class GauntletIOTest extends CardMockTestCase {

    @Test
    public void unloadableFileIsKept() throws IOException {
        Path save = Files.createTempFile("gauntlet-", GauntletIO.SUFFIX_DATA);
        try {
            try (GZIPOutputStream output = new GZIPOutputStream(Files.newOutputStream(save))) {
                output.write("<forge.renamed.GauntletData/>".getBytes(StandardCharsets.UTF_8));
            }
            byte[] original = Files.readAllBytes(save);

            assertNull(GauntletIO.loadGauntlet(save.toFile()));
            assertTrue(Files.exists(save));
            assertEquals(Files.readAllBytes(save), original);
        } finally {
            Files.deleteIfExists(save);
        }
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    public void failedSaveKeepsPreviousFile() throws IOException {
        GauntletData gauntlet = new GauntletData();
        gauntlet.setName("GauntletIOTest_failedSave");
        gauntlet.setDecks(new ArrayList<>());
        Path save = GauntletIO.getGauntletFile(gauntlet).toPath();
        Files.createDirectories(save.getParent());
        try {
            GauntletIO.saveGauntlet(gauntlet);
            byte[] original = Files.readAllBytes(save);

            List selfContaining = new ArrayList();
            selfContaining.add(selfContaining);
            gauntlet.setEventNames(selfContaining);
            assertThrows(RuntimeException.class, () -> GauntletIO.saveGauntlet(gauntlet));

            assertEquals(Files.readAllBytes(save), original);
        } finally {
            Files.deleteIfExists(save);
        }
    }

    /** The shipped contests still have the class names from before the package was renamed. */
    @Test
    public void oldFormatContestLoads() {
        File contest = null;
        for (File file : GauntletIO.getGauntletFilesLocked()) {
            if (file.getName().equals("LOCKED_Swimming With Sharks.dat")) {
                contest = file;
            }
        }
        assertNotNull(contest);

        GauntletData loaded = GauntletIO.loadGauntlet(contest);
        assertNotNull(loaded);
        assertEquals(loaded.getDisplayName(), "Swimming With Sharks");
        assertEquals(loaded.getEventNames().size(), 52);
        assertEquals(loaded.getDeckNames(), loaded.getEventNames());
        Deck first = loaded.getDecks().get(0);
        assertEquals(first.getName(), "Ben Scoones - Elves");
        assertEquals(first.getMain().countAll(), 60);
        assertEquals(first.getMain().countByName("Llanowar Elves"), 4);
    }
}
