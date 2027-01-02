package forge.net;

import forge.game.GameRules;
import forge.game.GameType;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.game.player.RegisteredPlayer;
import forge.gamemodes.match.GameLobby.GameLobbyData;
import forge.gamemodes.match.HostedMatch;
import forge.gamemodes.match.LobbySlotType;
import forge.gamemodes.match.NextGameDecision;
import forge.gamemodes.match.PreparedMatch;
import forge.gamemodes.match.input.InputPassPriority;
import forge.gamemodes.net.ChatMessage;
import forge.gamemodes.net.client.ClientGameLobby;
import forge.gamemodes.net.client.FGameClient;
import forge.gamemodes.net.server.FServerManager;
import forge.gamemodes.net.server.HostingServer;
import forge.gamemodes.net.server.HostingServer.AfkTimeout;
import forge.gamemodes.net.server.ServerGameLobby;
import forge.gui.FThreads;
import forge.interfaces.ILobbyListener;
import forge.player.GamePlayerUtil;
import forge.player.PlayerControllerHuman;
import forge.util.Localizer;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Observer;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** One lobby plays several matches at once, each between some of its seats. */
public class ConcurrentMatchesTest {
    private static final int REMOTE_SEATS = 3;

    private FServerManager server;
    private ServerGameLobby lobby;
    private final List<FGameClient> clients = new ArrayList<>();
    private CountDownLatch seatHeld;

    private class Listener implements ILobbyListener {
        final CountDownLatch seated = new CountDownLatch(1);
        private final ClientGameLobby clientLobby = new ClientGameLobby();

        @Override public void update(final GameLobbyData state, final int slot) {
            if (slot >= 0) {
                seated.countDown();
            }
        }
        @Override public void message(final String source, final String message, final ChatMessage.MessageType type) {
            // The host is told how to skip the wait once a dropped player's seat is held
            if (message.contains("/skipreconnect")) {
                seatHeld.countDown();
            }
        }
        @Override public void close() { }
        @Override public ClientGameLobby getLobby() {
            return clientLobby;
        }
    }

    /** Answers the prompts before the first turn, and leaves the game waiting at its first priority. */
    private static class OpeningHandGui extends HeadlessNetworkGuiGame {
        @Override
        public void updateButtons(final PlayerView owner, final String label1, final String label2, final boolean enable1, final boolean enable2, final boolean focus1) {
            if (enable1 && !label1.equals(Localizer.getInstance().getMessage("lblOK"))) {
                getGameController(owner).selectButtonOk();
            }
        }
    }

    @BeforeMethod
    public void seatRemotePlayers() throws InterruptedException {
        TestUtils.ensureFModelInitialized();
        final int port = PortAllocator.allocatePort();
        server = FServerManager.getInstance();
        server.startServer(port);
        seatHeld = new CountDownLatch(1);
        lobby = new ServerGameLobby();
        server.setLobby(lobby);
        server.setLobbyListener(new Listener());
        for (int i = 1; i <= REMOTE_SEATS; i++) {
            if (i > 1) {
                lobby.addSlot();
            }
            lobby.getSlot(i).setType(LobbySlotType.OPEN);
            final Listener listener = new Listener();
            final FGameClient client = new FGameClient("Seat" + i, new OpeningHandGui(), "localhost", port);
            client.addLobbyListener(listener);
            clients.add(client);
            client.connect();
            await(listener.seated, "Seat" + i + " did not connect");
            Assert.assertNotNull(server.findClientByIndex(i));
            lobby.getSlot(i).setIsReady(true);
        }
    }

    @AfterMethod(alwaysRun = true)
    public void stopServer() throws InterruptedException {
        try {
            for (int i = 1; i <= REMOTE_SEATS; i++) {
                if (lobby.getController(i) instanceof PlayerControllerHuman controller && !controller.getGame().isGameOver()) {
                    awaitPriority(lobby.getHostedMatch(i));
                    controller.concede();
                }
            }
        } finally {
            // Before the clients close: a client that leaves a running match is kept for its reconnect, and would outlive this server
            if (HostingServer.isHosting()) {
                server.stopServer();
            }
            clients.forEach(FGameClient::close);
            clients.clear();
        }
    }

    private static void await(final CountDownLatch signal, final String why) throws InterruptedException {
        Assert.assertTrue(signal.await(10, TimeUnit.SECONDS), why);
    }

    /** A match that is quit ends on the EDT, which has it queued by the time the call that quit it returns. */
    private static void awaitQuit() {
        FThreads.invokeInEdtAndWait(() -> { });
    }

    /** Waits until the match's game waits for a player with priority, so nothing but the test changes it. */
    private static void awaitPriority(final HostedMatch match) throws InterruptedException {
        final CountDownLatch priority = new CountDownLatch(1);
        for (final PlayerControllerHuman controller : match.getHumanControllers()) {
            final Observer observer = (queue, arg) -> {
                if (controller.getInputQueue().getInput() instanceof InputPassPriority) {
                    priority.countDown();
                }
            };
            controller.getInputQueue().addObserver(observer);
            observer.update(null, null);
        }
        await(priority, "no player got priority");
    }

    /** Starts a match between the given seats. An AI without a seat plays against a single one. */
    private HostedMatch start(final int gamesPerMatch, final int... seats) {
        final Map<RegisteredPlayer, Integer> seated = new HashMap<>();
        final List<RegisteredPlayer> players = new ArrayList<>();
        for (final int seat : seats) {
            final RegisteredPlayer player = new RegisteredPlayer(TestDeckLoader.createMinimalDeck("Forest", 60))
                    .setPlayer(GamePlayerUtil.getGuiPlayer("Seat" + seat, 0, 0, false));
            players.add(player);
            seated.put(player, seat);
        }
        if (seats.length == 1) {
            players.add(new RegisteredPlayer(TestDeckLoader.createMinimalDeck("Mountain", 60)).setPlayer(GamePlayerUtil.createAiPlayer("AI")));
        }
        final GameRules rules = HostedMatch.getDefaultRules(GameType.Constructed);
        rules.setGamesPerMatch(gamesPerMatch);
        return lobby.startPrepared(new PreparedMatch(rules, Set.of(), players, null), seated);
    }

    private PlayerControllerHuman controllerOf(final int seat) {
        return (PlayerControllerHuman) lobby.getController(seat);
    }

    private String stillPlaying(final int seat) {
        return Localizer.getInstance().getMessage("lblPlayerIsStillPlaying", lobby.getSlot(seat).getName());
    }

    private void concede(final int seat) throws InterruptedException {
        final HostedMatch match = lobby.getHostedMatch(seat);
        awaitPriority(match);
        final CountDownLatch gameEnded = new CountDownLatch(1);
        match.setEndGameHook(gameEnded::countDown);
        controllerOf(seat).concede();
        await(gameEnded, "the concession did not end the game");
    }

    // Fails if a second match cannot start beside a running one, a seat is answered by the other match, or a playing seat can start another
    @Test(timeOut = 60_000)
    public void eachSeatPlaysInItsOwnMatch() {
        final HostedMatch first = start(1, 1, 2);
        final HostedMatch second = start(1, 3);

        for (int seat = 1; seat <= REMOTE_SEATS; seat++) {
            final HostedMatch own = seat <= 2 ? first : second;
            Assert.assertSame(lobby.getHostedMatch(seat), own, "seat " + seat);
            Assert.assertSame(controllerOf(seat).getGame(), own.getGame(), "seat " + seat);
            final AfkTimeout timeout = server.armAfkTimeout(controllerOf(seat), null);
            Assert.assertNotSame(timeout, AfkTimeout.NOOP, "no AFK timer for seat " + seat);
            timeout.cancel();
        }
        Assert.assertThrows(IllegalStateException.class, () -> start(1, 3));
        Assert.assertSame(lobby.getHostedMatch(3), second);
    }

    // Fails if a match that ends takes the other's seats or GUIs with it, or if a late continue brings it back
    @Test(timeOut = 60_000)
    public void oneMatchEndsAndTheOtherPlaysOn() throws Exception {
        final HostedMatch first = start(3, 1, 2);
        final HostedMatch second = start(3, 3);
        final PlayerControllerHuman winner = controllerOf(2);
        final Object thirdGui = server.findClientByIndex(3).getGui();
        concede(1);
        winner.nextGameDecision(NextGameDecision.QUIT);
        awaitQuit();
        Assert.assertNull(lobby.getHostedMatch(1), "the finished match kept its seats");
        Assert.assertFalse(lobby.getSlot(2).isReady());
        Assert.assertNull(server.findClientByIndex(2).getGui(), "the finished match kept its client's GUI");

        Assert.assertSame(lobby.getHostedMatch(3), second);
        Assert.assertFalse(second.getGame().isGameOver());
        Assert.assertTrue(lobby.isMatchActive());
        Assert.assertTrue(lobby.getSlot(3).isReady(), "a seat still playing was made unready");
        final List<String> startProblems = lobby.startProblems(i -> null);
        Assert.assertTrue(startProblems.contains(stillPlaying(3)), "the Start button could take a player out of a running match");
        Assert.assertFalse(startProblems.contains(stillPlaying(1)), "a player whose match ended cannot start another");
        // A reconnecting client is paused, resumed and resynced through this GUI
        Assert.assertSame(server.findClientByIndex(3).getGui(), thirdGui, "the other match's client lost its GUI");

        first.continueMatch();
        Assert.assertNull(first.getGame(), "a match that was quit started another game");
        Assert.assertNotSame(start(3, 1, 2), first);
    }

    // Fails if quitting one winner's last match takes the GUI just given to the other, who then could not reconnect
    @Test(timeOut = 60_000)
    public void playersOfFinishedMatchesMeet() throws Exception {
        final HostedMatch first = start(1, 1);
        final HostedMatch second = start(1, 3);
        concede(1);
        concede(3);
        Assert.assertTrue(first.isMatchOver() && second.isMatchOver(), "the matches did not end with their games");

        final HostedMatch next = start(1, 1, 3);
        Assert.assertSame(lobby.getHostedMatch(1), next);
        Assert.assertSame(lobby.getHostedMatch(3), next);
        Assert.assertNotNull(server.findClientByIndex(1).getGui());
        Assert.assertNotNull(server.findClientByIndex(3).getGui());

        clients.get(1).close();
        await(seatHeld, "the server never saw the drop");
        Assert.assertThrows(IllegalStateException.class, () -> start(1, 2));
    }

    // Fails if a rematch still counts as over, which opens the lobby to new players while it runs
    @Test(timeOut = 60_000)
    public void aRematchCountsAsRunning() throws Exception {
        final HostedMatch match = start(1, 1, 2);
        concede(1);
        Assert.assertTrue(match.isMatchOver(), "a one-game match did not end with its game");
        Assert.assertFalse(lobby.isMatchActive());
        match.restartMatch();
        Assert.assertTrue(lobby.isMatchActive());
        Assert.assertSame(controllerOf(1).getGame(), match.getGame(), "the rematch's seat is answered by the first match's game");
    }

    // Fails if the AI's takeover reaches the other match, or a match that everybody left waits forever for its next game
    @Test(timeOut = 60_000)
    public void aMatchThatEverybodyLeftEnds() throws Exception {
        final HostedMatch first = start(3, 1, 2);
        final HostedMatch second = start(3, 3);
        final Player third = controllerOf(3).getPlayer();
        final Player leaver = controllerOf(1).getPlayer();
        concede(1);

        server.replaceWithAI(1);
        Assert.assertTrue(leaver.getController().isAI());
        // The host can lend the AI a seat and watch, and the match has to wait for the seat's player
        server.convertToAI(server.findClientByIndex(2));
        Assert.assertSame(lobby.getHostedMatch(2), first, "the match ended while a player still held a seat");
        server.replaceWithAI(2);
        awaitQuit();
        Assert.assertNull(lobby.getHostedMatch(2), "a match with nobody left kept its seats");

        Assert.assertSame(lobby.getHostedMatch(3), second);
        Assert.assertSame(third.getController(), controllerOf(3), "the other match's player lost its controller");
    }
}
