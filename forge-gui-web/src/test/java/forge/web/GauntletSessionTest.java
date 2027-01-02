package forge.web;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import forge.deck.DeckSection;
import forge.gamemodes.gauntlet.Gauntlet;
import forge.gamemodes.gauntlet.GauntletIO;
import forge.localinstance.properties.ForgeConstants;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import java.io.File;

/** Gauntlets played from the web client's list. */
public class GauntletSessionTest extends WebHubTest {
    private static final String CONTEST = "Starting Magic - Core Set 2020 Welcome Decks";
    private static final String NAME = "Core Set 2020 Welcome Decks";

    private String matchLength;

    @BeforeMethod
    public void playOneGame() {
        matchLength = FModel.getPreferences().getPref(FPref.UI_MATCHES_PER_GAME);
        FModel.getPreferences().setPref(FPref.UI_MATCHES_PER_GAME, "1");
    }

    @AfterMethod(alwaysRun = true)
    public void restoreMatchLength() {
        FModel.getPreferences().setPref(FPref.UI_MATCHES_PER_GAME, matchLength);
    }

    private TestBrowser atGauntlets() throws InterruptedException {
        final TestBrowser host = connect("host");
        sessions.onMessage(host, TestBrowser.action("claimHost"));
        sessions.onMessage(host, message("setName", "name", "Host"));
        send(host, TestBrowser.action("gauntletsOpen"));
        // An earlier test can have left the page open, and only closing sends its list again
        send(host, TestBrowser.action("gauntletClose"));
        // The test home keeps the gauntlets of an earlier run
        for (JsonObject list = list(host); row(list, "saved", NAME) != null; list = list(host)) {
            send(host, message("gauntletDelete", "name", NAME));
        }
        return host;
    }

    private static JsonObject list(final TestBrowser host) throws InterruptedException {
        return host.awaitMatching("gauntlets", l -> true, "the gauntlets were not sent");
    }

    private static JsonObject row(final JsonObject list, final String part, final String id) {
        final JsonArray rows = list.getAsJsonArray(part);
        for (final JsonElement r : rows) {
            if (id.equals(r.getAsJsonObject().get("id").getAsString())) {
                return r.getAsJsonObject();
            }
        }
        return null;
    }

    private String deck(final TestBrowser host) throws InterruptedException {
        send(host, TestBrowser.action("decks"));
        return TestDecks.firstLegal(host.awaitMatching("decks", d -> true, "no deck list arrived"));
    }

    private static JsonObject run(final TestBrowser host, final boolean over) throws InterruptedException {
        return host.awaitMatching("tourney", t -> t.has("tourney") && t.getAsJsonObject("tourney").getAsJsonObject("view").get("over").getAsBoolean() == over,
                "the gauntlet's run was not sent").getAsJsonObject("tourney");
    }

    // Fails if a contest is listed without its details, its run is not opened, a beaten opponent is lost when the player leaves, a run loses an opponent whose deck file is gone, or a lost run starts again before the player has left its result
    @Test(timeOut = 180_000)
    public void aContestIsContinuedAndItsLossStaysUntilLeft() throws Exception {
        final TestBrowser host = atGauntlets();
        send(host, TestBrowser.action("gauntletClose"));
        final JsonObject contest = row(list(host), "contests", CONTEST);
        Assert.assertEquals(contest.get("name").getAsString(), NAME);
        Assert.assertEquals(contest.get("date").getAsString(), "2019-07");
        final String deck = deck(host);

        send(host, message("gauntletStart", "contest", CONTEST, "deck", deck));
        final JsonObject gauntlet = run(host, false).getAsJsonObject("gauntlet");
        Assert.assertEquals(gauntlet.get("name").getAsString(), NAME);
        Assert.assertEquals(gauntlet.getAsJsonArray("opponents").size(), 5);
        send(host, TestBrowser.action("tourneyReady"));
        computerLoses(host);
        host.awaitMatching("gameOver", g -> true, "the match was not won");
        send(host, TestBrowser.action("leave"));
        run(host, false);
        final File[] decks = new File(ForgeConstants.USER_GAUNTLET_DIR, NAME).listFiles((dir, name) -> name.startsWith("05"));
        Assert.assertTrue(decks[0].delete());
        send(host, TestBrowser.action("gauntletClose"));
        Assert.assertEquals(row(list(host), "saved", NAME).get("wins").getAsInt(), 1);

        send(host, message("gauntletPlay", "name", NAME));
        Assert.assertEquals(run(host, false).getAsJsonObject("gauntlet").getAsJsonArray("opponents").size(), 5);
        send(host, TestBrowser.action("tourneyReady"));
        awaitPriority(host);
        // Leaving a match before it is over loses it
        send(host, TestBrowser.action("leave"));
        run(host, true);

        sessions.disconnected(host);
        final TestBrowser again = connect("host");
        final JsonObject lost = run(again, true);
        Assert.assertEquals(lost.getAsJsonObject("gauntlet").get("name").getAsString(), NAME);
        send(again, TestBrowser.action("gauntletClose"));
        final JsonObject reset = row(list(again), "saved", NAME);
        Assert.assertEquals(reset.get("wins").getAsInt(), 0);
        Assert.assertTrue(reset.has("deck"), "the run lost the player's deck");
    }

    // Fails if a Commander quick gauntlet takes Constructed decks as opponents, loses one, or is not saved as a Commander gauntlet
    @Test(timeOut = 120_000)
    public void aQuickGauntletCanBeForCommander() throws Exception {
        final TestBrowser host = atGauntlets();
        send(host, message("browseFormat", "format", "Commander"));
        final String deck = deck(host);
        final JsonObject quick = message("gauntletQuick", "commander", true, "opponents", 3, "games", 1, "deck", deck);
        final JsonArray types = new JsonArray();
        types.add("THEME_DECK");
        types.add("PRECON_COMMANDER_DECK");
        quick.add("types", types);
        send(host, quick);
        final JsonObject gauntlet = run(host, false).getAsJsonObject("gauntlet");
        final String name = gauntlet.get("name").getAsString();
        final Gauntlet saved = GauntletIO.read(new File(ForgeConstants.USER_GAUNTLET_DIR, name));
        Assert.assertTrue(saved.isCommander());
        Assert.assertEquals(saved.getDecks().size(), 3);
        Assert.assertTrue(saved.getDecks().stream().allMatch(d -> d.has(DeckSection.Commander)));
        send(host, TestBrowser.action("gauntletClose"));
        send(host, message("gauntletDelete", "name", name));
    }

    // Fails if a name that is taken or has no usable letters is accepted, or a gauntlet is made for a deck that does not exist
    @Test(timeOut = 120_000)
    public void aRefusedCommandChangesNoGauntlet() throws Exception {
        final TestBrowser host = atGauntlets();
        send(host, TestBrowser.action("gauntletClose"));
        final int before = list(host).getAsJsonArray("saved").size();
        send(host, message("gauntletStart", "contest", CONTEST, "deck", "no such deck"));
        host.awaitMatching("error", e -> true, "the missing deck was not refused");

        send(host, message("gauntletStart", "contest", CONTEST, "deck", deck(host)));
        run(host, false);
        send(host, TestBrowser.action("gauntletClose"));
        Assert.assertEquals(list(host).getAsJsonArray("saved").size(), before + 1);
        for (final String name : new String[] {NAME.toLowerCase(), "..."}) {
            send(host, message("gauntletRename", "name", NAME, "to", name));
            host.awaitMatching("error", e -> true, "the name " + name + " was not refused");
        }
        send(host, TestBrowser.action("gauntletClose"));
        Assert.assertNotNull(row(list(host), "saved", NAME));
    }
}
