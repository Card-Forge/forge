package forge.game.player;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.player.PlayerController.FullControlFlag;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public class PlayerControllerFullControlTest extends AITest {

    @Test(timeOut = 20000)
    public void fullControlSnapshotsRemainSafeWhileFlagsAreToggled() throws Exception {
        final Game game = initAndCreateGame();
        final PlayerController controller = game.getPlayers().get(0).getController();
        final FullControlFlag flag = FullControlFlag.ChooseCostOrder;

        final Set<FullControlFlag> originalSnapshot = controller.getFullControl();
        Assert.assertFalse(originalSnapshot.contains(flag));
        controller.toggleFullControl(flag);
        Assert.assertTrue(controller.isFullControl(flag));
        Assert.assertFalse(originalSnapshot.contains(flag), "published snapshots must not change retroactively");
        try {
            originalSnapshot.add(flag);
            Assert.fail("getFullControl must not expose the mutable backing set");
        } catch (final UnsupportedOperationException expected) {
            // Expected: UI code must update flags through the lock-aware controller method.
        }
        controller.toggleFullControl(flag);
        Assert.assertFalse(controller.isFullControl(flag));

        final CountDownLatch start = new CountDownLatch(1);
        final ExecutorService executor = Executors.newFixedThreadPool(3);
        try {
            final Future<?> writer = executor.submit(() -> {
                await(start);
                for (int i = 0; i < 2000; i++) {
                    controller.toggleFullControl(flag);
                }
            });
            final Future<?> secondWriter = executor.submit(() -> {
                await(start);
                for (int i = 0; i < 2000; i++) {
                    controller.toggleFullControl(flag);
                }
            });
            final Future<?> reader = executor.submit(() -> {
                await(start);
                for (int i = 0; i < 2000; i++) {
                    for (final FullControlFlag current : controller.getFullControl()) {
                        Assert.assertNotNull(current);
                    }
                }
            });
            start.countDown();
            writer.get(10, TimeUnit.SECONDS);
            secondWriter.get(10, TimeUnit.SECONDS);
            reader.get(10, TimeUnit.SECONDS);
        } finally {
            start.countDown();
            executor.shutdownNow();
            Assert.assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }

        // The even number of concurrent toggles leaves the flag disabled.
        Assert.assertFalse(controller.isFullControl(flag));
    }

    private static void await(final CountDownLatch latch) {
        try {
            latch.await();
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while waiting for test start", e);
        }
    }
}
