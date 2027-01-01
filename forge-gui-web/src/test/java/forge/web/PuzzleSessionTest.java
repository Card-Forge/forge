package forge.web;

import com.google.gson.JsonElement;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import forge.gamemodes.puzzle.PuzzleIO;
import forge.localinstance.properties.ForgeConstants;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.nio.file.Files;
import java.nio.file.Path;

/** Puzzles played from the web client's list. */
public class PuzzleSessionTest extends WebHubTest {
    private static JsonObject puzzle(final TestBrowser host, final String id) throws InterruptedException {
        for (final JsonElement p : host.awaitMatching("puzzles", l -> true, "the puzzles were not sent").getAsJsonArray("puzzles")) {
            if (id.equals(p.getAsJsonObject().get("id").getAsString())) {
                return p.getAsJsonObject();
            }
        }
        throw new AssertionError("no puzzle " + id);
    }

    // Fails if a puzzle is listed without its set, its goal or its board does not reach the browser, it starts before the player has read the goal, or a win is not recorded as a solve
    @Test(timeOut = 120_000)
    public void aPuzzleIsPlayedAndItsSolveIsKept() throws Exception {
        final boolean devMode = FModel.getPreferences().getPrefBoolean(FPref.DEV_MODE_ENABLED);
        FModel.getPreferences().setPref(FPref.DEV_MODE_ENABLED, true);
        try {
            // The test home keeps a solve from an earlier run
            Files.deleteIfExists(Path.of(ForgeConstants.USER_PUZZLE_DIR, "PS_TRK3" + PuzzleIO.SUFFIX_COMPLETE));
            final TestBrowser host = connect("host");
            sessions.onMessage(host, TestBrowser.action("claimHost"));
            sessions.onMessage(host, message("setName", "name", "Host"));
            send(host, TestBrowser.action("puzzlesOpen"));
            final JsonObject listed = puzzle(host, "PS_TRK3");
            Assert.assertFalse(listed.get("solved").getAsBoolean());
            Assert.assertEquals(listed.get("set").getAsString(), "Star Trek");
            Assert.assertTrue(listed.get("art").getAsString().contains("|TRK"), listed.get("art").getAsString());

            send(host, message("puzzleStart", "id", "PS_TRK3"));
            host.awaitMatching("state", s -> s.toString().contains("Lieutenant Commander Data"), "the puzzle's board was not sent");
            final JsonObject played = host.awaitMatching("puzzle", p -> true, "the page was not told which puzzle is played");
            Assert.assertEquals(played.getAsJsonObject("puzzle").get("goal").getAsString(), "Win");
            Assert.assertEquals(played.get("lastTurn").getAsInt(), 2);
            final JsonObject briefing = host.awaitMatching("request", r -> "briefing".equals(r.get("kind").getAsString()), "the briefing was not shown");
            Assert.assertTrue(host.all("prompt").stream().noneMatch(p -> p.get("priority").getAsBoolean()), "the game did not wait for the player");
            send(host, TestBrowser.reply(briefing.get("id").getAsInt(), new JsonArray()));
            computerLoses(host);
            host.awaitMatching("gameOver", g -> true, "the puzzle was not won");

            send(host, TestBrowser.action("leave"));
            Assert.assertTrue(puzzle(host, "PS_TRK3").get("solved").getAsBoolean());
        } finally {
            FModel.getPreferences().setPref(FPref.DEV_MODE_ENABLED, devMode);
        }
    }
}
