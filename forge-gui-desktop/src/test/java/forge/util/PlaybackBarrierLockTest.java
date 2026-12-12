package forge.util;

import forge.game.GameAction;
import org.testng.annotations.Test;

import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

/** Regression coverage for playback barrier tasks running while game state is locked. */
public class PlaybackBarrierLockTest {

    @Test(timeOut = 10000)
    public void singleStepAndResumeCanReleasePausedPlayback() throws Exception {
        // GameAction's lock is the same lock held by the playback game thread while it
        // waits in FControlGamePlayback.visit(GameEventPlayerPriority).
        final GameAction action = new GameAction(null);
        final CyclicBarrier playbackBarrier = new CyclicBarrier(2);
        final AtomicBoolean paused = new AtomicBoolean(true);
        final CountDownLatch firstPriorityWaiting = new CountDownLatch(1);
        final CountDownLatch firstPriorityAdvanced = new CountDownLatch(1);
        final CountDownLatch secondPriorityWaiting = new CountDownLatch(1);
        final CountDownLatch playbackFinished = new CountDownLatch(1);
        final AtomicReference<Throwable> failure = new AtomicReference<>();

        ThreadUtil.invokeInGameThread(() -> action.runWithGameThreadLock(() -> {
            try {
                if (paused.get()) {
                    firstPriorityWaiting.countDown();
                    playbackBarrier.await(5, TimeUnit.SECONDS);
                    playbackBarrier.reset();
                }
                firstPriorityAdvanced.countDown();

                // singleStep leaves playback paused, so the next priority waits again.
                if (paused.get()) {
                    secondPriorityWaiting.countDown();
                    playbackBarrier.await(5, TimeUnit.SECONDS);
                    playbackBarrier.reset();
                }
            } catch (final InterruptedException | BrokenBarrierException | java.util.concurrent.TimeoutException e) {
                Thread.currentThread().interrupt();
                failure.compareAndSet(null, e);
            } finally {
                playbackFinished.countDown();
            }
        }));

        assertTrue(firstPriorityWaiting.await(5, TimeUnit.SECONDS));

        // This is the singleStep release path. It must join the barrier without taking
        // the lock already held by the waiting game thread.
        action.invokeWithoutGameThreadLock(() -> awaitBarrier(playbackBarrier, failure));
        assertTrue(firstPriorityAdvanced.await(5, TimeUnit.SECONDS));
        assertTrue(secondPriorityWaiting.await(5, TimeUnit.SECONDS));

        // Resume releases the current wait and lets subsequent priorities proceed.
        paused.set(false);
        action.invokeWithoutGameThreadLock(() -> awaitBarrier(playbackBarrier, failure));

        assertTrue(playbackFinished.await(5, TimeUnit.SECONDS),
                "resume must release the game thread from its playback barrier");
        assertNull(failure.get());
    }

    private static void awaitBarrier(final CyclicBarrier barrier, final AtomicReference<Throwable> failure) {
        try {
            barrier.await(5, TimeUnit.SECONDS);
        } catch (final InterruptedException | BrokenBarrierException | java.util.concurrent.TimeoutException e) {
            Thread.currentThread().interrupt();
            failure.compareAndSet(null, e);
        }
    }
}

