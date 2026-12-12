package forge.player;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.player.Player;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class UiCallWhileGameLockedTest extends AITest {

    /** These are called straight from the UI thread, so waiting for the game lock freezes the client. */
    @Test(timeOut = 20000)
    public void uiCallsReturnWhileGameThreadHoldsTheLock() throws Exception {
        final Game game = initAndCreateGame();
        final Player player = game.getPlayers().get(0);
        final PlayerControllerHuman human = new PlayerControllerHuman(game, player, new LobbyPlayerHuman("h"));

        final Map<String, Runnable> calls = new LinkedHashMap<>();
        calls.put("selectButtonOk", human::selectButtonOk);
        calls.put("selectButtonCancel", human::selectButtonCancel);
        calls.put("useMana", () -> human.useMana((byte) 0));
        calls.put("canUndoLastAction", human::canUndoLastAction);
        // queued behind each other: the setting starts off, so only the last request (on) leaves it on
        calls.put("setDisableAutoTriggers(true)", () -> human.setDisableAutoTriggers(true));
        calls.put("setDisableAutoTriggers(false)", () -> human.setDisableAutoTriggers(false));
        calls.put("setDisableAutoTriggers(true) again", () -> human.setDisableAutoTriggers(true));

        // stands in for the game thread during a long AI decision
        final CountDownLatch locked = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final Thread gameThread = new Thread(() -> game.getAction().runWithGameThreadLock(() -> {
            locked.countDown();
            try {
                release.await();
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        gameThread.setDaemon(true);

        final List<String> blocked = new ArrayList<>();
        final List<Thread> uiThreads = new ArrayList<>();
        try {
            gameThread.start();
            Assert.assertTrue(locked.await(5, TimeUnit.SECONDS));
            for (final Map.Entry<String, Runnable> call : calls.entrySet()) {
                final Thread ui = new Thread(call.getValue(), "UI " + call.getKey());
                ui.setDaemon(true);
                uiThreads.add(ui);
                ui.start();
                ui.join(1000);
                if (ui.isAlive()) {
                    blocked.add(call.getKey());
                }
            }
        } finally {
            release.countDown();
            gameThread.join(5000);
            for (final Thread ui : uiThreads) {
                ui.join(5000);
            }
        }
        Assert.assertTrue(blocked.isEmpty(), "blocked on the game lock: " + blocked);

        // returning is not enough: the queued requests must still be applied, in the order they were made
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline && !human.getYieldController().getDisableAutoTriggers()) {
            Thread.sleep(10);
        }
        Assert.assertTrue(human.getYieldController().getDisableAutoTriggers(),
                "the queued requests did not all run, or ran out of order");
    }
}
