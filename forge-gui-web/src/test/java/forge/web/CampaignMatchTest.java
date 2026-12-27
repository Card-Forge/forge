package forge.web;

import forge.game.GameRules;
import forge.game.GameType;
import forge.game.GameView;
import forge.game.player.RegisteredPlayer;
import forge.gamemodes.match.PreparedMatch;
import forge.player.GamePlayerUtil;
import forge.player.LobbyPlayerHuman;
import forge.web.campaign.Campaign;
import forge.web.protocol.BrowserChannel;
import forge.web.protocol.CampaignProtocol.CampaignBar;
import forge.web.protocol.CampaignProtocol.CampaignResult;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** Tests how a campaign mode starts a match, with a mode that has no pages. */
public class CampaignMatchTest extends WebHubTest {
    private static final String MODE = "stub";
    private static final String SAVE = "save";

    private static final class StubMode implements Campaign {
        private volatile Host host;

        @Override
        public boolean handles(final Record command) {
            return false;
        }

        @Override
        public Record saves() {
            return new CampaignBar("", "", List.of(), Map.of());
        }

        @Override
        public String open(final String save) {
            return save;
        }

        @Override
        public List<Record> page() {
            return List.of();
        }

        /** Claiming a reward is the one call that hands a mode its host outside its own commands. */
        @Override
        public void claim(final Host h) {
            host = h;
        }

        @Override
        public CampaignResult gameOver(final GameView hostGame) {
            return new CampaignResult(false, true, null, null, List.of());
        }

        @Override
        public void left(final String choice) {
        }

        @Override
        public void handle(final BrowserChannel channel, final Record command, final String save, final Host h) {
        }
    }

    private final StubMode mode = new StubMode();
    private WebSession session;
    private final AtomicInteger failures = new AtomicInteger();

    @BeforeClass
    public void addModes() throws Exception {
        final TestBrowser host = connect("host");
        sessions.onMessage(host, TestBrowser.action("claimHost"));
        sessions.onMessage(host, message("setName", "name", "Host"));
        session = sessions.host;
        session.addCampaign(MODE, mode);
        session.addCampaign("other", new StubMode());
        send(hostIn(MODE), TestBrowser.action("rewardClaim"));
        awaitTrue(() -> mode.host != null, "the mode was not given its host");
        leaveTheMode();
    }

    @AfterMethod(alwaysRun = true)
    public void leaveTheMode() throws InterruptedException {
        final TestBrowser host = connect("host");
        if ("playing".equals(host.hello.get("screen").getAsString())) {
            send(host, TestBrowser.action("leave"));
            host.awaitMatching("hello", h -> !"playing".equals(h.get("screen").getAsString()), "the match was not left");
        }
        while (str(host.hello, "campaign") != null) {
            send(host, TestBrowser.action("campaignLeave"));
            host.awaitMatching("hello", h -> true, "the mode was not left");
        }
        failures.set(0);
    }

    private TestBrowser hostIn(final String opened) throws InterruptedException {
        final TestBrowser host = connect("host");
        sessions.onMessage(host, message("campaignOpen", "mode", opened));
        host.awaitMatching("hello", h -> opened.equals(str(h, "campaign")), "the mode did not open");
        send(host, message("campaignLoad", "name", SAVE));
        host.awaitMatching("hello", h -> SAVE.equals(str(h, "campaignSave")), "the save did not open");
        return host;
    }

    private void startMatch() {
        mode.host.startMatch(MODE, SAVE, () -> {
            final RegisteredPlayer human = new RegisteredPlayer(TestDecks.of("Human", "Forest", 60)).setPlayer(new LobbyPlayerHuman("Nobody"));
            final RegisteredPlayer computer = new RegisteredPlayer(TestDecks.of("Computer", "Forest", 60)).setPlayer(GamePlayerUtil.createAiPlayer("Computer", -1, -1));
            return new PreparedMatch(new GameRules(GameType.Constructed), Set.of(), List.of(human, computer), human);
        }, failures::incrementAndGet);
    }

    // Fails if a match starts outside the mode that asked for it, such as from the menu or another mode, or the mode that asked is not told
    @Test(timeOut = 120_000)
    public void aMatchDoesNotStartFromAnotherModesStage() throws Exception {
        Assert.assertEquals(session.stage(), new WebSession.Menu());
        startMatch();
        Assert.assertEquals(failures.get(), 1);
        Assert.assertNull(sessions.hostLobby());

        hostIn("other");
        final WebSession.Stage before = session.stage();
        startMatch();
        Assert.assertEquals(failures.get(), 2);
        Assert.assertSame(session.stage(), before);
        Assert.assertNull(sessions.hostLobby());
    }

    // Fails if a match that cannot be built, or whose undoing fails as well, leaves the player in no match, or is undone twice or before the player is back
    @Test(timeOut = 120_000)
    public void aMatchThatCannotBeBuiltGoesBackToItsMode() throws Exception {
        final TestBrowser host = hostIn(MODE);
        final WebSession.Stage before = session.stage();
        final List<WebSession.Stage> undone = new CopyOnWriteArrayList<>();
        Assert.assertThrows(RuntimeException.class, () -> mode.host.startMatch(MODE, SAVE, () -> {
            throw new NoClassDefFoundError("a card");
        }, () -> {
            undone.add(session.stage());
            throw new IllegalStateException("cannot be undone");
        }));
        Assert.assertEquals(undone, List.of(before));
        Assert.assertEquals(session.stage(), before);
        host.awaitMatching("error", e -> str(e, "message").contains("a card"), "the player was not told");
    }
}
