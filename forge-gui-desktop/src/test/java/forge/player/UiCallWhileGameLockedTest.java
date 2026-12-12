package forge.player;

import forge.ai.AITest;
import forge.game.Game;
import forge.gamemodes.match.input.InputSynchronized;
import forge.gui.interfaces.IGuiGame;
import forge.game.player.Player;
import org.testng.Assert;
import org.testng.annotations.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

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

    @Test(timeOut = 20000)
    public void queuedPromptClickIsDiscardedWhenItsPromptIsReplaced() throws Exception {
        final Game game = initAndCreateGame();
        final Player player = game.getPlayers().get(0);
        final PlayerControllerHuman human = new PlayerControllerHuman(game, player, new LobbyPlayerHuman("h"));
        human.setGui(Mockito.mock(IGuiGame.class));

        final InputSynchronized oldPrompt = Mockito.mock(InputSynchronized.class);
        final InputSynchronized replacementPrompt = Mockito.mock(InputSynchronized.class);
        human.getInputQueue().setInput(oldPrompt);

        final CountDownLatch lockHeld = new CountDownLatch(1);
        final CountDownLatch replacePrompt = new CountDownLatch(1);
        final CountDownLatch replacementInstalled = new CountDownLatch(1);
        final Thread gameThread = new Thread(() -> game.getAction().runWithGameThreadLock(() -> {
            lockHeld.countDown();
            await(replacePrompt);
            human.getInputQueue().removeInput(oldPrompt);
            human.getInputQueue().setInput(replacementPrompt);
            replacementInstalled.countDown();
        }), "Game prompt replacement");
        gameThread.setDaemon(true);

        gameThread.start();
        try {
            Assert.assertTrue(lockHeld.await(5, TimeUnit.SECONDS));
            human.selectButtonOk(); // captures oldPrompt, then queues behind the held game lock
            replacePrompt.countDown();
            Assert.assertTrue(replacementInstalled.await(5, TimeUnit.SECONDS));
        } finally {
            replacePrompt.countDown();
            gameThread.join(5000);
        }

        // This marker is ordered behind the queued click, or runs immediately if it has already drained.
        final CountDownLatch queueDrained = new CountDownLatch(1);
        game.getAction().runFromUiThread(queueDrained::countDown);
        Assert.assertTrue(queueDrained.await(5, TimeUnit.SECONDS));
        Mockito.verify(oldPrompt, Mockito.never()).selectButtonOK();
        Mockito.verify(replacementPrompt, Mockito.never()).selectButtonOK();
    }

    @Test(timeOut = 10000)
    public void selectCardHasBoundedWaitWhenPromptExistsAndGameLockIsBusy() throws Exception {
        final Game game = initAndCreateGame();
        final Player player = game.getPlayers().get(0);
        final PlayerControllerHuman human = new PlayerControllerHuman(game, player, new LobbyPlayerHuman("h"));
        human.setGui(Mockito.mock(IGuiGame.class));
        human.getInputQueue().setInput(Mockito.mock(InputSynchronized.class));

        final CountDownLatch lockHeld = new CountDownLatch(1);
        final CountDownLatch releaseLock = new CountDownLatch(1);
        final Thread gameThread = new Thread(() -> game.getAction().runWithGameThreadLock(() -> {
            lockHeld.countDown();
            await(releaseLock);
        }), "Game select-card lock");
        gameThread.setDaemon(true);
        final AtomicBoolean selected = new AtomicBoolean(true);
        final Thread uiThread = new Thread(() -> selected.set(human.selectCard(null, null, null)), "UI selectCard");

        gameThread.start();
        try {
            Assert.assertTrue(lockHeld.await(5, TimeUnit.SECONDS));
            final long started = System.nanoTime();
            uiThread.start();
            uiThread.join(1000);
            final long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

            Assert.assertFalse(uiThread.isAlive(), "selectCard must not wait indefinitely for the game lock");
            Assert.assertFalse(selected.get(), "a card cannot be selected while the input callback is blocked");
            Assert.assertTrue(elapsedMillis >= 75 && elapsedMillis < 1000,
                    "selectCard should use an approximately 100 ms bounded wait; actual wait: " + elapsedMillis + " ms");
        } finally {
            releaseLock.countDown();
            gameThread.join(5000);
            uiThread.join(5000);
        }
    }

    @Test(timeOut = 20000)
    public void burstOfUiRequestsUsesOneDrainWorkerAndPreservesOrder() throws Exception {
        final Game game = initAndCreateGame();
        final CountDownLatch lockHeld = new CountDownLatch(1);
        final CountDownLatch releaseLock = new CountDownLatch(1);
        final Thread gameThread = new Thread(() -> game.getAction().runWithGameThreadLock(() -> {
            lockHeld.countDown();
            await(releaseLock);
        }), "Game queue burst lock");
        gameThread.setDaemon(true);

        final int requestCount = 200;
        final List<Integer> executionOrder = Collections.synchronizedList(new ArrayList<>());
        final Set<Long> workerThreadIds = ConcurrentHashMap.newKeySet();
        gameThread.start();
        try {
            Assert.assertTrue(lockHeld.await(5, TimeUnit.SECONDS));
            for (int i = 0; i < requestCount; i++) {
                final int requestId = i;
                game.getAction().runFromUiThread(() -> {
                    workerThreadIds.add(Thread.currentThread().getId());
                    executionOrder.add(requestId);
                });
            }
        } finally {
            releaseLock.countDown();
            gameThread.join(5000);
        }

        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (executionOrder.size() != requestCount && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        Assert.assertEquals(executionOrder.size(), requestCount, "every queued UI request must run");
        for (int i = 0; i < requestCount; i++) {
            Assert.assertEquals((int) executionOrder.get(i), i, "queued requests must retain FIFO order");
        }
        Assert.assertEquals(workerThreadIds.size(), 1,
                "one worker should drain the whole burst instead of creating one blocked worker per request");
    }

    private static void await(final CountDownLatch latch) {
        try {
            Assert.assertTrue(latch.await(5, TimeUnit.SECONDS), "timed out waiting for test latch");
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while waiting for test latch", e);
        }
    }
}
