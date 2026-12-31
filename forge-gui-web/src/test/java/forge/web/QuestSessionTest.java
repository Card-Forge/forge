package forge.web;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import forge.card.CardDb;
import forge.game.GameFormat;
import forge.gamemodes.quest.QuestController;
import forge.gamemodes.quest.QuestEventDraft;
import forge.gamemodes.quest.data.QuestData;
import forge.gamemodes.quest.data.QuestPreferences;
import forge.gamemodes.quest.data.QuestPreferences.QPref;
import forge.gamemodes.quest.io.QuestDataIO;
import forge.gui.GuiBase;
import forge.item.PaperCard;
import forge.localinstance.properties.ForgeConstants;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.util.ImageUtil;
import forge.util.Localizer;
import forge.web.campaign.quest.QuestGame;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/** Tests a quest driven from a browser, with its duels played over netplay. */
public class QuestSessionTest extends WebHubTest {
    @Override
    WebGuiBase gui() {
        return (WebGuiBase) GuiBase.getInterface();
    }

    @Override
    void afterDisconnecting() {
        try {
            QuestFixture.cleanUp();
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private TestBrowser onTheShelf() throws InterruptedException {
        return onTheShelf("quest", "questSaves");
    }

    private TestBrowser hostInQuest(final QuestData data) throws InterruptedException {
        final TestBrowser host = onTheShelf();
        send(host, message("campaignLoad", "name", data.getName()));
        host.awaitMatching("hello", h -> data.getName().equals(str(h, "campaignSave")), "the quest did not open");
        return host;
    }

    // The session lives longer than a test. Without this, the next test's browser would see an open draft or a removed quest
    @AfterMethod(alwaysRun = true)
    public void leaveTheQuest() throws InterruptedException {
        leaveCampaign("quest", "questSaves");
    }

    /** The save on disk, read the same way desktop reads it. */
    private static QuestData saved(final QuestData data) throws IOException {
        return QuestDataIO.loadData(new File(ForgeConstants.QUEST_SAVE_DIR, data.getName() + ".dat"));
    }

    private boolean devModeBefore;

    @BeforeClass
    public void allowTheGameToBeWon() {
        WebTestSupport.initModel();
        devModeBefore = FModel.getPreferences().getPrefBoolean(FPref.DEV_MODE_ENABLED);
        FModel.getPreferences().setPref(FPref.DEV_MODE_ENABLED, true);
    }

    @AfterClass(alwaysRun = true)
    public void restoreDevMode() {
        FModel.getPreferences().setPref(FPref.DEV_MODE_ENABLED, devModeBefore);
    }

    private static List<String> buttons(final JsonObject result) {
        final List<String> actions = new ArrayList<>();
        result.getAsJsonArray("buttons").forEach(b -> actions.add(b.getAsJsonObject().get("action").getAsString()));
        return actions;
    }

    /** Starts the quest's first duel for the host and waits for the host's first priority. */
    private TestBrowser inDuel(final QuestData data) throws InterruptedException {
        final TestBrowser host = hostInQuest(data);
        host.awaitNewest("questDuels", "the duels were not sent");
        send(host, message("questDuel", "index", 0));
        host.awaitMatching("hello", h -> "playing".equals(h.get("screen").getAsString()), "the duel did not start");
        awaitPriority(host);
        return host;
    }

    private void answer(final TestBrowser host, final JsonObject question, final int option) {
        final JsonObject reply = message("hostChoice", "id", question.get("id").getAsInt());
        final JsonArray value = new JsonArray();
        value.add(option);
        reply.add("value", value);
        sessions.onMessage(host, reply);
    }

    /** Answers each question asked with the option choose picks, until the reward arrives. */
    private JsonObject untilRewarded(final TestBrowser host, final ToIntFunction<JsonObject> choose) throws InterruptedException {
        final Set<Integer> asked = new HashSet<>();
        final long end = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < end) {
            for (final JsonObject m : host.got) {
                final String type = m.get("t").getAsString();
                if ("reward".equals(type)) {
                    return m;
                }
                if ("hostChoice".equals(type) && asked.add(m.get("id").getAsInt())) {
                    answer(host, m, choose.applyAsInt(m));
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("the reward was not sent: " + host.got.stream().map(m -> m.get("t").getAsString()).distinct().toList());
    }

    private static JsonObject step(final JsonObject reward, final String kind, final String title) {
        for (final JsonElement e : reward.getAsJsonArray("steps")) {
            final JsonObject s = e.getAsJsonObject();
            if (kind.equals(s.get("kind").getAsString()) && str(s, "title") != null && str(s, "title").contains(title)) {
                return s;
            }
        }
        throw new AssertionError("no " + kind + " step titled " + title + " in " + reward);
    }

    // Fails if a won duel is not recorded exactly once, or its credits are not in the save when the reward is shown
    @Test(timeOut = 240_000)
    public void aWonDuelIsRecordedOnce() throws Exception {
        WebTestSupport.skipUnlessStress();
        final QuestData data = QuestFixture.install();
        data.setMatchLength(1);
        data.saveData();
        final TestBrowser host = inDuel(data);
        computerLoses(host);
        final JsonObject result = host.awaitMatching("campaignResult", r -> true, "no result was sent");
        Assert.assertTrue(result.get("won").getAsBoolean());
        Assert.assertEquals(buttons(result), List.of("leave"));

        // A reload on the result screen shows the same result and records nothing
        final TestBrowser reloaded = connect("host");
        Assert.assertEquals(reloaded.awaitMatching("campaignResult", r -> true, "a reload lost the result"), result);
        sessions.onMessage(reloaded, TestBrowser.action("leave"));
        final JsonObject reward = untilRewarded(reloaded, question -> 0);
        step(reward, "MESSAGE", Localizer.getInstance().getMessage("lblGameplayResults"));
        final QuestData after = saved(data);
        Assert.assertEquals(after.getAchievements().getWin(), 1);
        Assert.assertEquals(after.getAchievements().getLost(), 0);
        Assert.assertTrue(after.getAssets().getCredits() > 250, "no credits were won: " + after.getAssets().getCredits());

        final TestBrowser again = connect("host");
        Assert.assertEquals(again.awaitMatching("reward", r -> true, "a reload lost the reward"), reward);
        Assert.assertEquals(saved(data).getAchievements().getWin(), 1);

        send(again, TestBrowser.action("rewardClaim"));
        final TestBrowser third = connect("host");
        third.awaitMatching("questDuels", s -> true, "the page was not sent");
        Assert.assertFalse(third.got.stream().anyMatch(m -> "reward".equals(m.get("t").getAsString())), "a claimed reward was sent again");
    }

    // Fails if a duel quit before its match is over is not recorded as a loss with the penalty
    @Test(timeOut = 240_000)
    public void quittingADuelEarlyIsALossWithThePenalty() throws Exception {
        WebTestSupport.skipUnlessStress();
        final QuestData data = QuestFixture.install();
        final TestBrowser host = inDuel(data);
        sessions.onMessage(host, TestBrowser.action("concede"));
        Assert.assertEquals(buttons(host.awaitMatching("campaignResult", r -> true, "no result was sent")), List.of("nextGame", "quit"));
        sessions.onMessage(host, message("nextGame", "decision", "QUIT"));
        send(host, TestBrowser.action("leave"));
        host.awaitMatching("questDuels", s -> true, "leaving did not return to the duels");
        final QuestData after = saved(data);
        Assert.assertEquals(after.getAchievements().getLost(), 1);
        Assert.assertEquals(after.getAchievements().getWin(), 0);
        Assert.assertEquals(after.getAssets().getCredits(), 250 - FModel.getQuestPreferences().getPrefInt(QPref.PENALTY_LOSS));
    }

    // Fails if a world on the travel list has no picture or keeps the mark of a generated world in its name, or the chosen world is not the one travelled to
    @Test(timeOut = 60_000)
    public void travelGoesToTheWorldChosen() throws Exception {
        final QuestData data = QuestFixture.install();
        final TestBrowser host = hostInQuest(data);
        send(host, TestBrowser.action("questTravel"));
        final JsonObject question = host.awaitMatching("hostChoice", q -> "world".equals(str(q, "look")), "no worlds were offered");
        final List<String> names = new ArrayList<>();
        for (final JsonElement e : question.getAsJsonArray("options")) {
            final JsonObject world = e.getAsJsonObject();
            Assert.assertEquals(world.getAsJsonArray("images").size(), 1, "a world without its picture: " + world);
            Assert.assertFalse(str(world, "name").contains("(*)"), "a world's name keeps its mark: " + world);
            names.add(str(world, "name"));
        }
        answer(host, question, names.indexOf("Bloomburrow"));
        final JsonObject duels = host.awaitMatching("questDuels", d -> !"Main world".equals(str(d, "world")), "the quest did not travel");
        Assert.assertEquals(str(duels, "world"), "Bloomburrow (*)");
    }

    // Fails if a format is offered without its packs, or a bonus booster left unanswered is not in the format chosen last time
    @Test(timeOut = 60_000)
    public void anUnansweredBoosterFormatIsTheOneChosenLastTime() throws Exception {
        final QuestData data = QuestFixture.install();
        final TestBrowser host = hostInQuest(data);
        final List<GameFormat> formats = new ArrayList<>();
        FModel.getFormats().getSanctionedList().forEach(formats::add);
        final GameFormat last = formats.get(formats.size() - 1);
        final CompletableFuture<List<GameFormat>> chosen = CompletableFuture.supplyAsync(() -> gui().getChoices("Format", 1, 1, formats, List.of(last), null));
        final JsonObject question = host.awaitMatching("hostChoice", q -> "format".equals(str(q, "look")), "no formats were offered");
        question.getAsJsonArray("options").forEach(o -> Assert.assertEquals(o.getAsJsonObject().getAsJsonArray("images").size(), 3, "a format without its packs: " + o));
        final JsonObject declined = message("hostChoice", "id", question.get("id").getAsInt());
        declined.add("value", new JsonArray());
        sessions.onMessage(host, declined);
        Assert.assertEquals(chosen.get(5, TimeUnit.SECONDS), List.of(last));
    }

    /** Requests a page of one of the quest's lists, as the trade page does. */
    private JsonObject listed(final TestBrowser host, final String source) throws InterruptedException {
        send(host, message("catalogue", "request", 1, "text", "", "colours", "", "type", "any", "filters", "", "sort", "name",
                "offset", 0, "showAll", true, "source", source));
        return host.awaitMatching("catalogue", c -> source.equals(str(c, "source")), "the " + source + " list was not sent");
    }

    private static JsonObject row(final JsonObject page, final Predicate<JsonObject> wanted) {
        for (final JsonElement e : page.getAsJsonArray("rows")) {
            if (wanted.test(e.getAsJsonObject())) {
                return e.getAsJsonObject();
            }
        }
        throw new AssertionError("no such row in " + page);
    }

    private void trade(final TestBrowser host, final String source, final String key, final int... counts) {
        final JsonArray picks = new JsonArray();
        for (final int count : counts) {
            final JsonObject pick = new JsonObject();
            pick.addProperty("key", key);
            pick.addProperty("count", count);
            picks.add(pick);
        }
        final JsonObject msg = message("trade", "source", source);
        msg.add("picks", picks);
        send(host, msg);
    }

    private static PaperCard printing(final JsonObject row) {
        return ImageUtil.getPaperCardFromImageKey(row.get("image").getAsString());
    }

    // Fails if selling one of two copies leaves the lists' sizes unchanged. A size change is what makes the page reload its lists
    @Test(timeOut = 120_000)
    public void aPartialSaleChangesTheListsSizes() throws Exception {
        final QuestData data = QuestFixture.install();
        final TestBrowser host = hostInQuest(data);
        final JsonObject card = row(listed(host, "inventory"), r -> !"Forest".equals(r.get("name").getAsString()));
        FModel.getQuest().getCards().getCardpool().add(printing(card), 1);
        send(host, TestBrowser.action("trading"));
        final JsonObject before = host.awaitMatching("trading", t -> true, "the lists were not sent");
        trade(host, "inventory", card.get("image").getAsString(), 1);
        final JsonObject after = host.awaitMatching("trading", t -> true, "the lists were not sent again");
        Assert.assertNotEquals(after.get("lists"), before.get("lists"));
        Assert.assertEquals(FModel.getQuest().getCards().getCardpool().count(printing(card)), 1);
    }

    // Fails if a foil and a plain copy of one printing share a key, so that selling one sells the other or pays the other's price, or if naming the one copy twice pays for two
    @Test(timeOut = 120_000)
    public void aFoilTradesApartFromItsPlainCopy() throws Exception {
        final QuestData data = QuestFixture.install();
        final TestBrowser host = hostInQuest(data);
        final PaperCard plain = printing(row(listed(host, "inventory"), r -> !"Forest".equals(r.get("name").getAsString())));
        final PaperCard foil = plain.getFoiled();
        FModel.getQuest().getCards().getCardpool().add(foil, 1);
        final JsonObject page = listed(host, "inventory");
        final JsonObject foilRow = row(page, r -> r.get("name").getAsString().equals(plain.getName()) && r.get("image").getAsString().contains(CardDb.foilSuffix));
        Assert.assertNotEquals(foilRow.get("image"), row(page, r -> r.get("name").getAsString().equals(plain.getName())
                && !r.get("image").getAsString().contains(CardDb.foilSuffix)).get("image"));
        final long credits = FModel.getQuest().getAssets().getCredits();
        trade(host, "inventory", foilRow.get("image").getAsString(), 1, 1);
        host.awaitMatching("trading", t -> true, "the lists were not sent again");
        Assert.assertEquals(FModel.getQuest().getCards().getCardpool().count(foil), 0);
        Assert.assertEquals(FModel.getQuest().getCards().getCardpool().count(plain), 1);
        Assert.assertEquals(FModel.getQuest().getAssets().getCredits(), credits + foilRow.get("value").getAsInt());
    }

    // Fails if a quest made from the form is not opened and made current, or the form's options are not sent or miss a world's format or a casual format
    @Test(timeOut = 120_000)
    public void aQuestMadeFromTheFormOpens() throws Exception {
        final TestBrowser host = onTheShelf();
        send(host, TestBrowser.action("questOptions"));
        final JsonObject options = host.awaitMatching("questOptions", o -> true, "the form's options were not sent");
        final List<String> worlds = options.getAsJsonArray("worlds").asList().stream().map(JsonElement::toString).toList();
        Assert.assertEquals(options.getAsJsonArray("difficulties").size(), 4);
        // A world with its own sets replaces the starting pool. The casual formats are mobile's full list, minus formats made only of unselectable sets
        Assert.assertTrue(worlds.contains("{\"name\":\"Main world\",\"ownSets\":false,\"generated\":false}"), worlds.toString());
        Assert.assertTrue(worlds.contains("{\"name\":\"Ravnica\",\"ownSets\":true,\"generated\":false}"), worlds.toString());
        Assert.assertTrue(worlds.contains("{\"name\":\"Kaladesh (*)\",\"ownSets\":true,\"generated\":true}"), worlds.toString());
        Assert.assertTrue(options.getAsJsonArray("casual").contains(new JsonPrimitive("Premodern")));
        Assert.assertFalse(options.getAsJsonArray("casual").contains(new JsonPrimitive("Pre-format (LEB)")));
        final String name = QuestFixture.expected();
        send(host, message("questCreate", "name", name, "difficulty", 1, "mode", "Fantasy", "commander", false, "world", "Main world",
                "pool", "Complete", "poolType", "BALANCED", "colors", "G", "artifacts", false, "completeSet", false, "duplicates", false,
                "boosters", 0, "allowUnlocks", true));
        host.awaitMatching("hello", h -> name.equals(str(h, "campaignSave")), "the new quest was not opened");
        Assert.assertEquals(FModel.getQuestPreferences().getPref(QPref.CURRENT_QUEST), name + ".dat");
        Assert.assertEquals(FModel.getQuest().getName(), name);
        Assert.assertEquals(FModel.getQuest().getAchievements().getDifficulty(), 1);
    }

    /** The fixture with QuestFixture's tournament added, changed as the test needs, and saved. */
    private static QuestData withTournament(final Consumer<QuestEventDraft> change) throws IOException {
        final QuestData data = QuestFixture.install();
        final QuestController quest = FModel.getQuest();
        quest.load(data);
        change.accept(QuestFixture.tournament(quest));
        quest.save();
        return data;
    }

    private static String[] standings(final String... seats) {
        final String[] all = new String[15];
        Arrays.fill(all, QuestEventDraft.UNDETERMINED);
        for (int i = 0; i < seats.length; i++) {
            all[i] = "u".equals(seats[i]) ? QuestEventDraft.UNDETERMINED : "h".equals(seats[i]) ? QuestEventDraft.HUMAN : seats[i];
        }
        return all;
    }

    private static QuestEventDraft draftOf(final QuestData data) throws IOException {
        return saved(data).getAchievements().getDraftEvents().stream().filter(d -> "Test tournament".equals(d.getTitle())).findFirst().orElse(null);
    }

    private JsonObject tournaments(final TestBrowser host) throws InterruptedException {
        send(host, TestBrowser.action("questTournaments"));
        return host.awaitMatching("questTournaments", p -> true, "the tournaments were not sent");
    }

    /** Starts the player's tournament match from the tournaments page and waits for priority. */
    private TestBrowser inTournamentMatch(final QuestData data) throws InterruptedException {
        final TestBrowser host = hostInQuest(data);
        tournaments(host);
        send(host, TestBrowser.action("questTournamentNext"));
        host.awaitMatching("hello", h -> "playing".equals(h.get("screen").getAsString()), "the tournament match did not start");
        awaitPriority(host);
        return host;
    }

    // Fails if entering a tournament does not charge its fee and open its draft, or its tile lacks a picture for each pack
    @Test(timeOut = 180_000)
    public void enteringATournamentTakesItsFeeAndOpensItsDraft() throws Exception {
        WebTestSupport.skipUnlessStress();
        final QuestData data = QuestFixture.install();
        data.getAssets().setCredits(100_000);
        data.saveData();
        final TestBrowser host = hostInQuest(data);
        final JsonObject page = tournaments(host);
        final JsonArray offered = page.getAsJsonArray("offered");
        Assert.assertTrue(offered.size() > 0, "no tournament is offered: " + page);
        final JsonObject row = offered.get(0).getAsJsonObject();
        final JsonArray pictures = row.getAsJsonArray("packImages");
        Assert.assertEquals(pictures.size(), row.getAsJsonArray("packs").size());
        Assert.assertTrue(pictures.get(0).getAsString().startsWith("b:"), "not a booster's picture: " + pictures);
        send(host, message("questEnter", "title", row.get("title").getAsString()));
        host.awaitMatching("hello", h -> h.get("drafting").getAsBoolean(), "the draft did not open");
        final JsonObject first = host.awaitMatching("draft", d -> !d.getAsJsonArray("cards").isEmpty(), "no pack was dealt");
        Assert.assertEquals(first.get("pack").getAsInt(), 1);
        final QuestData after = saved(data);
        Assert.assertEquals(after.getAssets().getCredits(), 100_000 - row.get("fee").getAsInt());
        Assert.assertEquals(after.getAchievements().getCurrentDraft().getTitle(), row.get("title").getAsString());
    }

    // Fails if an edit to the tournament deck stays in memory, so that opening another quest or stopping the server loses it
    @Test(timeOut = 120_000)
    public void editsToTheTournamentDeckAreSaved() throws Exception {
        final QuestData data = withTournament(d -> { });
        final TestBrowser host = hostInQuest(data);
        send(host, TestBrowser.action("questTournamentDeck"));
        host.awaitMatching("editor", e -> e.has("state") && !e.get("state").isJsonNull(), "the deck did not open");
        send(host, message("editorEdit", "op", "remove", "name", "Forest", "from", "Main", "count", 1));
        host.awaitMatching("editor", e -> e.has("state") && !e.get("state").isJsonNull(), "the editor did not answer");
        Assert.assertEquals(saved(data).getAssets().getDraftDeckStorage().get(QuestEventDraft.DECK_NAME).getHumanDeck().getMain().countAll(), 39);
    }

    // Fails if a won tournament match does not advance the player in the bracket
    @Test(timeOut = 300_000)
    public void aWonTournamentMatchAdvancesThePlayer() throws Exception {
        WebTestSupport.skipUnlessStress();
        final QuestData data = withTournament(d -> d.setStarted(true));
        final TestBrowser host = inTournamentMatch(data);
        computerLoses(host);
        Assert.assertEquals(buttons(host.awaitMatching("campaignResult", r -> true, "no result was sent")), List.of("nextGame", "quit"));
        send(host, message("nextGame", "decision", "CONTINUE"));
        awaitPriority(host);
        computerLoses(host);
        Assert.assertEquals(buttons(host.awaitMatching("campaignResult", r -> true, "no second result was sent")), List.of("leave"));
        send(host, TestBrowser.action("leave"));
        host.awaitMatching("hello", h -> !"playing".equals(h.get("screen").getAsString()), "leaving did not return to the quest");
        final JsonObject page = tournaments(host);
        Assert.assertEquals(draftOf(data).getStandings()[9], QuestEventDraft.HUMAN);
        final JsonArray second = page.getAsJsonObject("bracket").getAsJsonArray("rounds").get(1).getAsJsonArray();
        Assert.assertTrue(second.get(1).getAsJsonObject().get("you").getAsBoolean(), "the bracket does not show the player in the second round: " + page);
    }

    // Fails if a finished tournament's prizes are not saved and sent to reveal, the tournament stays open, or the rare choice has no pictures
    @Test(timeOut = 240_000)
    public void aFinishedTournamentsPrizesAreSavedAndShown() throws Exception {
        final QuestData data = withTournament(d -> {
            d.setStandings(standings("1", "2", "h", "3", "4", "5", "6", "7", "1", "h", "4", "6", "h", "4", "h"));
            d.setStarted(true);
        });
        final long credits = data.getAssets().getCredits();
        final int cards = data.getAssets().getCardPool().countAll();
        final TestBrowser host = hostInQuest(data);
        tournaments(host);
        send(host, TestBrowser.action("questTournamentLeave"));
        final AtomicBoolean rareOffered = new AtomicBoolean();
        final JsonObject reward = untilRewarded(host, question -> {
            if ("confirm".equals(question.get("kind").getAsString())) {
                // Do not copy the draft to the regular drafts
                return 1;
            }
            Assert.assertEquals(str(question, "look"), "card");
            question.getAsJsonArray("options").forEach(o -> Assert.assertEquals(o.getAsJsonObject().getAsJsonArray("images").size(), 1, "a rare without its picture: " + o));
            rareOffered.set(true);
            return 0;
        });
        Assert.assertTrue(rareOffered.get(), "no rare was offered");
        step(reward, "CARDS", Localizer.getInstance().getMessage("lblTournamentReward"));
        final QuestData after = saved(data);
        Assert.assertTrue(after.getAssets().getCredits() > credits, "no credits were won: " + credits + " then " + after.getAssets().getCredits());
        Assert.assertTrue(after.getAssets().getCardPool().countAll() > cards, "no cards were won");
        Assert.assertEquals(after.getAchievements().getDraftTokens(), 1, "first place's token was not given");
        Assert.assertEquals(after.getAchievements().getWinsForPlace(1), 1);
        Assert.assertNull(after.getAchievements().getCurrentDraft(), "the tournament is still open");
    }

    /** Sets a quest preference from the browser and returns the preferences page sent back. */
    private JsonObject setQuestPref(final TestBrowser host, final String key, final String value) throws InterruptedException {
        send(host, message("campaignPref", "key", key, "value", value));
        return host.awaitMatching("campaignPrefs", p -> true, "the preferences were not sent again");
    }

    // Fails if a decimal preference refuses a decimal value, or a value that Quest's validation refuses is saved
    @Test(timeOut = 120_000)
    public void theDecimalPreferencesAreTakenAndARefusedValueIsNot() throws Exception {
        final QuestPreferences prefs = FModel.getQuestPreferences();
        final String distance = prefs.getPref(QPref.UNLOCK_DISTANCE_MULTIPLIER);
        final String bias = prefs.getPref(QPref.STARTING_POOL_COLOR_BIAS);
        try {
            final TestBrowser host = hostInQuest(QuestFixture.install());
            Assert.assertNull(setQuestPref(host, "UNLOCK_DISTANCE_MULTIPLIER", "1.5").get("problem"));
            Assert.assertEquals(prefs.getPref(QPref.UNLOCK_DISTANCE_MULTIPLIER), "1.5");
            Assert.assertNotNull(setQuestPref(host, "STARTING_POOL_COLOR_BIAS", "0").get("problem"), "a bias of 0 was taken");
            Assert.assertEquals(prefs.getPref(QPref.STARTING_POOL_COLOR_BIAS), bias);
            Assert.assertNotNull(setQuestPref(host, "REWARDS_WINS_MULTIPLIER", "0.5").get("problem"), "a decimal was taken where Quest reads a whole number");
        } finally {
            prefs.setPref(QPref.UNLOCK_DISTANCE_MULTIPLIER, distance);
            prefs.setPref(QPref.STARTING_POOL_COLOR_BIAS, bias);
            prefs.save();
        }
    }

    // Fails if a name containing a path finds a file outside the saves
    @Test
    public void aNameWithAPathInItFindsNothing() throws Exception {
        final QuestData data = QuestFixture.install();
        Assert.assertNotNull(QuestGame.find(data.getName()));
        Assert.assertNull(QuestGame.find("../saves/" + data.getName()));
        Assert.assertNull(QuestGame.find("..\\saves\\" + data.getName()));
        Assert.assertNull(QuestGame.find("./" + data.getName()));
        Assert.assertNull(QuestGame.find(null));
    }
}
