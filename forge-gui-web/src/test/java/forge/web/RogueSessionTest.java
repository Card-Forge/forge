package forge.web;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import forge.gamemodes.rogue.RogueIO;
import forge.gamemodes.rogue.RogueMetaProgress;
import forge.gamemodes.rogue.RogueRun;
import forge.gamemodes.rogue.npc.NPC;
import forge.gamemodes.rogue.path.NodeBazaar;
import forge.gamemodes.rogue.path.NodeEvent;
import forge.gamemodes.rogue.path.NodePlanebound;
import forge.gamemodes.rogue.path.NodeSanctum;
import forge.gamemodes.rogue.path.RoguePathNode;
import forge.item.PaperCard;
import forge.localinstance.properties.ForgePreferences;
import forge.util.Localizer;
import forge.web.campaign.CampaignSession;
import forge.web.campaign.rogue.RogueGame;
import org.testng.Assert;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

/**
 * Tests a Rogue Commander run as a browser sees it: its questions survive a reload and leaving, wrong answers are refused, and removing cards costs credits.
 * The game is the server's own kind, with its jobs counted, so a test waits until the game is idle or asks, and either lasts until the test acts.
 */
@Test(singleThreaded = true)
public class RogueSessionTest extends WebHubTest {
    private static final int EVENT = 8;
    private static final int BAZAAR = 7;
    private static final int PLANE = 5;
    private static RogueGame game;
    final Set<Integer> handled = ConcurrentHashMap.newKeySet();
    /** The jobs of this test's game that have not ended. Each game has its own, so a job an earlier test left waiting is not counted. */
    private AtomicInteger jobs;
    private CampaignSession campaigns;
    RogueRun run;

    /**
     * The host's session outlives the test, so it is put back at the menu. Otherwise the next test's opening would leave the run's pages,
     * and Back from them saves the run in memory over the run that test saved.
     */
    @Override
    void afterDisconnecting() {
        final WebSession host = sessions.host;
        if (host != null && host.stage() instanceof WebSession.InCampaign c) {
            host.move(c, new WebSession.Menu());
        }
        RogueFixture.clean();
    }

    @BeforeMethod
    public void clean() {
        RogueFixture.clean();
        ForgePreferences.DEV_MODE = false;
        // Each game numbers its questions from the start, so the earlier game's answers are forgotten
        handled.clear();
        jobs = new AtomicInteger();
        game = new RogueGame(counted(jobs, WebGuiBase.worker("WebRogueTest")));
    }

    static RogueGame game() {
        return game;
    }

    /** Runs each job on worker, counted in running, and wakes the browsers' waits when it ends. */
    private Executor counted(final AtomicInteger running, final Executor worker) {
        return job -> {
            running.incrementAndGet();
            worker.execute(() -> {
                try {
                    job.run();
                } finally {
                    running.decrementAndGet();
                }
            });
        };
    }

    /** Seats the browser as the host, with this test's game in its table of modes. */
    TestBrowser seat(final String id) throws InterruptedException {
        final TestBrowser browser = connect(id);
        sessions.onMessage(browser, TestBrowser.action("claimHost"));
        sessions.onMessage(browser, message("setName", "name", id));
        campaigns = sessions.host.addCampaign(RogueGame.MODE, game);
        return browser;
    }

    /** Waits for the commands the campaign thread holds, which may start jobs. Its work runs in order, so this ends after theirs. */
    void campaignThreadDone() throws InterruptedException {
        final CountDownLatch done = new CountDownLatch(1);
        campaigns.run(done::countDown);
        Assert.assertTrue(done.await(60, TimeUnit.SECONDS), "the campaign thread never reached the end of its work");
    }

    /** The newest question the browser was sent and nobody has answered, or null. */
    private JsonObject unanswered(final TestBrowser browser) {
        final JsonObject question = browser.last("rogueQuestion");
        return question != null && !handled.contains(question.get("id").getAsInt()) ? question : null;
    }

    /** Waits until no job runs or the job waits on a question, after the commands sent so far have started theirs. Either lasts until the test acts. */
    void idle(final TestBrowser browser) throws InterruptedException {
        campaignThreadDone();
        awaitTrue(() -> game.mayLeave(), "the game's job never finished");
    }

    /** Opens the fixture's run at a node of the given type, with 3 removal credits and the gold given, with every question on the way answered. */
    TestBrowser atRun(final Class<? extends RoguePathNode> at, final int gold) throws InterruptedException {
        run = RogueFixture.run(at);
        run.setRemovalCredits(3);
        run.setCurrentGold(gold);
        return openRun();
    }

    /** Saves run and opens it, with every question on the way answered. */
    TestBrowser openRun() throws InterruptedException {
        RogueIO.saveRun(run);
        final TestBrowser host = seat("host");
        send(host, message("campaignOpen", "mode", RogueGame.MODE));
        host.awaitMatching("hello", h -> RogueGame.MODE.equals(str(h, "campaign")), "Rogue did not open");
        settle(host);
        send(host, message("campaignLoad", "name", RogueGame.RUN));
        host.awaitMatching("hello", h -> RogueGame.RUN.equals(str(h, "campaignSave")), "the run did not open");
        settle(host);
        return host;
    }

    static long snapshot(final TestBrowser browser) {
        return browser.last("rogueHome").get("snapshot").getAsLong();
    }

    JsonObject enter(final TestBrowser host, final int node) throws InterruptedException {
        sessions.onMessage(host, message("rogueEnter", "snapshot", snapshot(host), "node", node));
        return host.awaitMatching("rogueQuestion", q -> !handled.contains(q.get("id").getAsInt()), "the node asked nothing");
    }

    static JsonObject answer(final int id, final JsonElement value) {
        final JsonObject m = message("rogueAnswer", "id", id);
        m.add("value", value);
        return m;
    }

    /** An answer each shape accepts: the first enabled choice, the fewest cards, leaving a shop. A Tell is answered with null. */
    static JsonElement acceptable(final JsonObject question) {
        if (question.has("choice")) {
            final JsonArray options = question.getAsJsonObject("choice").getAsJsonArray("options");
            for (int i = 0; i < options.size(); i++) {
                if (options.get(i).getAsJsonObject().get("enabled").getAsBoolean()) {
                    return new JsonPrimitive(i);
                }
            }
            return options.isEmpty() ? JsonNull.INSTANCE : new JsonPrimitive("skip");
        }
        if (question.has("cards")) {
            final JsonArray picked = new JsonArray();
            for (int i = 0; i < question.getAsJsonObject("cards").get("min").getAsInt(); i++) {
                picked.add(i);
            }
            return picked;
        }
        if (question.has("shop")) {
            return leaveTheShop();
        }
        return JsonNull.INSTANCE;
    }

    static JsonObject leaveTheShop() {
        final JsonObject leave = new JsonObject();
        leave.add("selected", new JsonArray());
        leave.addProperty("reroll", false);
        leave.addProperty("tab", 0);
        return leave;
    }

    /** Answers every question until no job runs. A job either ends or stops at a question, which stays open until answered. */
    void settle(final TestBrowser browser) throws InterruptedException {
        for (;;) {
            campaignThreadDone();
            awaitTrue(() -> jobs.get() == 0 || unanswered(browser) != null, "the game's job neither ended nor asked anything");
            final JsonObject question = unanswered(browser);
            if (question == null) {
                return;
            }
            handled.add(question.get("id").getAsInt());
            sessions.onMessage(browser, answer(question.get("id").getAsInt(), acceptable(question)));
        }
    }

    /** The runs page asks its story again before it can be left. */
    private void toMenu(final TestBrowser browser) throws InterruptedException {
        for (int i = 0; i < 3 && str(browser.hello, "campaign") != null; i++) {
            if (str(browser.hello, "campaignSave") == null) {
                settle(browser);
            }
            send(browser, TestBrowser.action("campaignLeave"));
            browser.awaitMatching("hello", h -> true, "Back did nothing");
        }
        Assert.assertNull(str(browser.hello, "campaign"), "Back did not reach the menu");
    }

    private JsonObject reopen(final TestBrowser browser, final int question) throws InterruptedException {
        send(browser, message("campaignOpen", "mode", RogueGame.MODE));
        send(browser, message("campaignLoad", "name", RogueGame.RUN));
        browser.awaitMatching("hello", h -> RogueGame.RUN.equals(str(h, "campaignSave")), "Rogue did not go straight to the run");
        return browser.awaitMatching("rogueQuestion", q -> q.get("id").getAsInt() == question, "the question did not come back");
    }

    // Fails if a reload loses the open question or sends it with other choices
    @Test(timeOut = 120_000)
    public void aReloadBringsBackTheSameQuestion() throws Exception {
        final TestBrowser host = atRun(NodeEvent.class, 8);
        final JsonObject asked = enter(host, EVENT);
        final TestBrowser reloaded = connect("host");
        final JsonObject again = reloaded.awaitMatching("rogueQuestion", q -> q.get("id").equals(asked.get("id")), "the reload lost the question");
        Assert.assertEquals(again.get("choice"), asked.get("choice"));
        reloaded.awaitMatching("rogueMap", m -> true, "the reload sent no pages under the question");
        settle(reloaded);
        Assert.assertTrue(RogueIO.loadRun(RogueIO.getRogueFile(run)).getPath().getNode(EVENT).isCompleted(), "the answer after the reload was not taken");
    }

    // Fails if leaving saves the run part-way through the question's step
    @Test(timeOut = 120_000)
    public void leavingDuringAQuestionSavesNothing() throws Exception {
        final TestBrowser host = atRun(NodeEvent.class, 8);
        final int asked = enter(host, EVENT).get("id").getAsInt();
        final Path file = RogueIO.getRogueFile(run).toPath();
        final byte[] before = Files.readAllBytes(file);
        send(host, TestBrowser.action("campaignLeave"));
        host.awaitMatching("hello", h -> str(h, "campaign") == null, "Back during a question did not go to the menu");
        Assert.assertEquals(Files.readAllBytes(file), before);
        reopen(host, asked);
        settle(host);
    }

    // Fails if an answer the offer does not allow is taken, or a refused answer closes the question
    @Test(timeOut = 120_000)
    public void aWrongAnswerLeavesTheQuestionOpen() throws Exception {
        final TestBrowser host = atRun(NodeBazaar.class, 8);
        sessions.onMessage(host, message("rogueEnter", "snapshot", snapshot(host), "node", BAZAAR));
        final JsonObject asked = host.awaitMatching("rogueQuestion", q -> q.has("shop"), "the bazaar opened no shop");
        final int id = asked.get("id").getAsInt();
        // The pages are sent before the question they are asked over
        final long now = snapshot(host);
        final JsonObject shop = asked.getAsJsonObject("shop");
        final JsonArray everything = new JsonArray();
        int total = 0;
        for (final JsonElement item : shop.getAsJsonArray("items")) {
            everything.add(item.getAsJsonObject().get("id"));
            total += item.getAsJsonObject().get("price").getAsInt();
        }
        Assert.assertTrue(total > shop.get("gold").getAsInt(), "the shop's items all fit in the gold, so buying them all is no wrong answer");

        final JsonObject tooDear = leaveTheShop();
        tooDear.add("selected", everything);
        final JsonObject noSuchItem = leaveTheShop();
        noSuchItem.add("selected", new JsonArray());
        noSuchItem.getAsJsonArray("selected").add(everything.size());
        for (final JsonObject wrong : new JsonObject[] {answer(id, tooDear), answer(id, noSuchItem), answer(id + 1000, leaveTheShop())}) {
            send(host, wrong);
            host.awaitMatching("rogueQuestion", q -> q.get("id").getAsInt() == id, "a refused answer did not send the question again");
            Assert.assertFalse(game().submit(now, -1, () -> { }), "a refused answer closed the question");
        }
        send(host, answer(id, leaveTheShop()));
        handled.add(id);
        settle(host);
        final RogueRun saved = RogueIO.loadRun(RogueIO.getRogueFile(run));
        Assert.assertTrue(saved.getPath().getNode(BAZAAR).isCompleted(), "the good answer was not taken");
        // The fixture's run has 8 gold
        Assert.assertEquals(saved.getCurrentGold(), 8);
    }

    // Fails if a run begun from the commanders the page was sent does not open on the run's pages once its start-of-run question is answered
    @Test(timeOut = 120_000)
    public void beginStartsTheRunOnThePage() throws Exception {
        final TestBrowser host = seat("host");
        send(host, message("campaignOpen", "mode", RogueGame.MODE));
        host.awaitMatching("hello", h -> RogueGame.MODE.equals(str(h, "campaign")), "Rogue did not open");
        settle(host);
        // Tyvar's third level offers a boon at the start of a run
        RogueMetaProgress.getInstance().setNPCLevel(NPC.TYVAR.id, 3);
        final JsonObject roster = host.awaitNewest("rogueRoster", "the commanders were not sent");
        final JsonObject begin = message("rogueBegin", "snapshot", snapshot(host),
                "deck", roster.getAsJsonArray("commanders").get(0).getAsJsonObject().get("deck").getAsString(), "custom", false, "descension", 0);
        begin.add("modifications", new JsonArray());
        sessions.onMessage(host, begin);
        final JsonObject boon = host.awaitMatching("rogueQuestion", q -> q.has("choice") && !handled.contains(q.get("id").getAsInt()),
                "the run asked nothing as it started");
        handled.add(boon.get("id").getAsInt());
        sessions.onMessage(host, answer(boon.get("id").getAsInt(), acceptable(boon)));
        host.awaitMatching("hello", h -> RogueGame.RUN.equals(str(h, "campaignSave")), "the begun run did not open");
        host.awaitMatching("rogueMap", m -> true, "the run's map was not sent");
    }

    // Fails if a battle whose result nobody left, because the server was stopped, keeps the next host out of Rogue
    @Test(timeOut = 120_000)
    public void theNextHostPlaysOnAfterAStopAtTheResult() throws Exception {
        final TestBrowser host = atRun(NodePlanebound.class, 8);
        sessions.onMessage(host, message("rogueEnter", "snapshot", snapshot(host), "node", PLANE));
        settle(host);
        awaitPriority(host);
        sessions.onMessage(host, TestBrowser.action("concede"));
        host.awaitMatching("campaignResult", r -> true, "the battle gave no result");
        sessions.shutdown();
        startSessions();

        final TestBrowser next = seat("host");
        send(next, message("campaignOpen", "mode", RogueGame.MODE));
        next.awaitMatching("hello", h -> RogueGame.MODE.equals(str(h, "campaign")), "Rogue did not open");
        settle(next);
        toMenu(next);
        Assert.assertEquals(RogueMetaProgress.getInstance().getRunHistory().size(), 1, "the lost run is not in the history once");
    }

    private JsonObject openEditor(final TestBrowser host) throws InterruptedException {
        send(host, message("rogueEditDeck", "snapshot", snapshot(host)));
        final JsonObject state = editor(host);
        idle(host);
        return state;
    }

    /** The editor's state sent in reply to the last message sent. */
    private static JsonObject editor(final TestBrowser host) throws InterruptedException {
        return host.awaitMatching("editor", e -> e.has("state") && !e.get("state").isJsonNull(), "the editor was not sent").getAsJsonObject("state");
    }

    private JsonObject edit(final TestBrowser host, final JsonObject command) throws InterruptedException {
        send(host, command);
        return editor(host);
    }

    private static JsonObject remove(final String name) {
        final JsonObject card = new JsonObject();
        card.addProperty("name", name);
        card.addProperty("count", 1);
        final JsonArray cards = new JsonArray();
        cards.add(card);
        final JsonObject m = message("editorEdit", "op", "removeCards", "count", 0);
        m.add("cards", cards);
        return m;
    }

    /** A card of the run's main deck that is not a basic land. */
    private String nonbasic(final int skip) {
        return run.getCurrentDeck().getMain().toFlatList().stream().filter(c -> !c.getRules().getType().isBasicLand())
                .map(PaperCard::getName).distinct().skip(skip).findFirst().orElseThrow();
    }

    private RogueRun saved() {
        return RogueIO.loadRun(RogueIO.getRogueFile(run));
    }

    private static int credits(final JsonObject state) {
        return state.getAsJsonObject("removals").get("credits").getAsInt();
    }

    // Fails if a removal is free, the run on disk does not hold the smaller deck and the spent credit, or undoing it does not give the credit back
    @Test(timeOut = 120_000)
    public void undoRefunds() throws Exception {
        final TestBrowser host = atRun(NodeSanctum.class, 8);
        Assert.assertEquals(credits(openEditor(host)), 3);
        final String card = nonbasic(0);
        final int copies = run.getCurrentDeck().getMain().countByName(card);
        Assert.assertEquals(credits(edit(host, remove(card))), 2);
        Assert.assertEquals(saved().getRemovalCredits(), 2);
        Assert.assertEquals(saved().getCurrentDeck().getMain().countByName(card), copies - 1);
        edit(host, landsTo("Forest", run.getCurrentDeck().getMain().countByName("Forest") + 1));
        edit(host, TestBrowser.action("editorUndo"));
        Assert.assertEquals(saved().getRemovalCredits(), 2, "undoing the added Forest gave a credit");
        Assert.assertEquals(credits(edit(host, TestBrowser.action("editorUndo"))), 3);
        Assert.assertEquals(saved().getRemovalCredits(), 3);
        Assert.assertEquals(saved().getCurrentDeck().getMain().countByName(card), copies);
    }

    private static JsonObject landsTo(final String name, final int count) {
        final JsonArray lands = new JsonArray();
        final JsonObject land = new JsonObject();
        land.addProperty("name", name);
        land.addProperty("count", count);
        lands.add(land);
        final JsonObject m = message("editorEdit", "op", "lands", "count", 0);
        m.add("lands", lands);
        return m;
    }

    // Fails if a removal beyond the credits is taken, or refused with other words than desktop's
    @Test(timeOut = 120_000)
    public void aFourthRemovalIsRefusedWithDesktopsWords() throws Exception {
        final TestBrowser host = atRun(NodeSanctum.class, 8);
        openEditor(host);
        for (int i = 0; i < 3; i++) {
            edit(host, remove(nonbasic(i)));
        }
        final String fourth = nonbasic(3);
        final int copies = saved().getCurrentDeck().getMain().countByName(fourth);
        final JsonObject state = edit(host, remove(fourth));
        final JsonObject notice = host.awaitMatching("notice", n -> true, "the refusal was not told");
        Assert.assertEquals(str(notice, "title"), Localizer.getInstance().getMessage("lblRogueRemovalLimitHint"));
        Assert.assertEquals(credits(state), 0);
        Assert.assertEquals(saved().getCurrentDeck().getMain().countByName(fourth), copies);
        Assert.assertEquals(saved().getRemovalCredits(), 0);
    }

    // Fails if a basic land outside the commander's colours or one the run does not list can be added
    @Test(timeOut = 120_000)
    public void basicsAreTheCommandersOnly() throws Exception {
        final TestBrowser host = atRun(NodeSanctum.class, 8);
        final JsonObject state = openEditor(host);
        final List<JsonObject> lands = StreamSupport.stream(state.getAsJsonArray("lands").spliterator(), false).map(JsonElement::getAsJsonObject).toList();
        final Set<String> allowed = lands.stream().filter(l -> l.get("allowed").getAsBoolean()).map(l -> str(l, "name"))
                .collect(Collectors.toSet());
        Assert.assertEquals(allowed, Set.of("Plains", "Island", "Mountain", "Forest"));
        edit(host, landsTo("Swamp", 1));
        edit(host, message("editorEdit", "op", "add", "name", "Wastes", "to", "Main", "count", 1));
        Assert.assertEquals(saved().getCurrentDeck().getMain().countByName("Swamp"), 0);
        Assert.assertEquals(saved().getCurrentDeck().getMain().countByName("Wastes"), 0);
    }
}
