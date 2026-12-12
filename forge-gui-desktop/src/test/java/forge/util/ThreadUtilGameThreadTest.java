package forge.util;

import org.testng.annotations.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

public class ThreadUtilGameThreadTest {

    @Test(timeOut = 10000)
    public void gameThreadTasksAreSerialized() throws Exception {
        final ReentrantLock gameLock = new ReentrantLock(true);
        final CountDownLatch firstStarted = new CountDownLatch(1);
        final CountDownLatch releaseFirst = new CountDownLatch(1);
        final CountDownLatch secondStarted = new CountDownLatch(1);
        final AtomicReference<Throwable> failure = new AtomicReference<>();

        ThreadUtil.invokeInGameThread(() -> ThreadUtil.runWithGameThreadLock(gameLock, () -> {
            firstStarted.countDown();
            try {
                releaseFirst.await();
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                failure.set(e);
            }
        }));

        try {
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
            ThreadUtil.invokeInGameThread(() -> ThreadUtil.runWithGameThreadLock(gameLock, secondStarted::countDown));
            assertFalse(secondStarted.await(100, TimeUnit.MILLISECONDS),
                    "a second game task must not run while the first owns game state");
        } finally {
            releaseFirst.countDown();
        }

        assertTrue(secondStarted.await(5, TimeUnit.SECONDS));
        assertNull(failure.get());
    }

    @Test(timeOut = 10000)
    public void waitingForInputReleasesGameThreadOwnership() throws Exception {
        final ReentrantLock gameLock = new ReentrantLock(true);
        final CountDownLatch firstWaiting = new CountDownLatch(1);
        final CountDownLatch inputCompleted = new CountDownLatch(1);
        final CountDownLatch secondTaskRan = new CountDownLatch(1);
        final CountDownLatch firstResumed = new CountDownLatch(1);
        final AtomicReference<Throwable> failure = new AtomicReference<>();

        ThreadUtil.invokeInGameThread(() -> ThreadUtil.runWithGameThreadLock(gameLock, () -> {
            firstWaiting.countDown();
            try {
                ThreadUtil.awaitGameThreadPause(inputCompleted);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                failure.set(e);
            } finally {
                firstResumed.countDown();
            }
        }));

        assertTrue(firstWaiting.await(5, TimeUnit.SECONDS));
        try {
            ThreadUtil.invokeInGameThread(() -> ThreadUtil.runWithGameThreadLock(gameLock, () -> {
                secondTaskRan.countDown();
                inputCompleted.countDown();
            }));

            assertTrue(secondTaskRan.await(5, TimeUnit.SECONDS),
                    "input work must be able to run while the game loop is waiting");
            assertTrue(firstResumed.await(5, TimeUnit.SECONDS));
            assertNull(failure.get());
        } finally {
            inputCompleted.countDown();
        }
    }

    @Test(timeOut = 10000)
    public void blockingRemoteReplyReleasesGameThreadOwnership() throws Exception {
        final ReentrantLock gameLock = new ReentrantLock(true);
        final CountDownLatch requestStarted = new CountDownLatch(1);
        final CountDownLatch replyAvailable = new CountDownLatch(1);
        final CountDownLatch replyTaskRan = new CountDownLatch(1);
        final AtomicReference<String> result = new AtomicReference<>();

        ThreadUtil.invokeInGameThread(() -> ThreadUtil.runWithGameThreadLock(gameLock,
                () -> result.set(ThreadUtil.callWhileGameThreadPaused(() -> {
            requestStarted.countDown();
            try {
                replyAvailable.await();
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            }
            return "reply";
        }))));

        try {
            assertTrue(requestStarted.await(5, TimeUnit.SECONDS));
            ThreadUtil.invokeInGameThread(() -> ThreadUtil.runWithGameThreadLock(gameLock, () -> {
                replyTaskRan.countDown();
                replyAvailable.countDown();
            }));

            assertTrue(replyTaskRan.await(5, TimeUnit.SECONDS),
                    "a remote input callback must be able to run while sendAndWait is blocked");
            final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (result.get() == null && System.nanoTime() < deadline) {
                Thread.yield();
            }
            assertEquals(result.get(), "reply");
        } finally {
            replyAvailable.countDown();
        }
    }

    @Test(timeOut = 10000)
    public void cancelledEvaluationKeepsCallerPausedUntilWorkerReleasesLock() throws Exception {
        final ReentrantLock gameLock = new ReentrantLock(true);
        final CountDownLatch evaluatorStarted = new CountDownLatch(1);
        final CountDownLatch evaluatorInterrupted = new CountDownLatch(1);
        final CountDownLatch releaseEvaluator = new CountDownLatch(1);
        final CountDownLatch callerResumed = new CountDownLatch(1);
        final AtomicBoolean evaluatorInsideLock = new AtomicBoolean();
        final AtomicBoolean callerOverlappedEvaluator = new AtomicBoolean();
        final AtomicReference<Throwable> failure = new AtomicReference<>();

        final Thread evaluator = new Thread(() -> ThreadUtil.runWithGameThreadLock(gameLock, () -> {
            evaluatorInsideLock.set(true);
            evaluatorStarted.countDown();
            try {
                while (true) {
                    try {
                        releaseEvaluator.await();
                        break;
                    } catch (final InterruptedException ignored) {
                        // Simulate an AI operation that does not respond to cancellation immediately.
                        evaluatorInterrupted.countDown();
                    }
                }
            } finally {
                evaluatorInsideLock.set(false);
            }
        }));

        final Thread caller = new Thread(() -> ThreadUtil.runWithGameThreadLock(gameLock, () -> {
            evaluator.start();
            ThreadUtil.callWhileGameThreadPaused(() -> {
                try {
                    assertTrue(evaluatorStarted.await(5, TimeUnit.SECONDS));
                    evaluator.interrupt();
                    assertTrue(evaluatorInterrupted.await(5, TimeUnit.SECONDS));
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                    failure.set(e);
                }
                return null;
            });
            callerOverlappedEvaluator.set(evaluatorInsideLock.get());
            callerResumed.countDown();
        }));
        caller.start();

        try {
            assertTrue(evaluatorStarted.await(5, TimeUnit.SECONDS));
            assertFalse(callerResumed.await(100, TimeUnit.MILLISECONDS),
                    "the caller must not resume while the cancelled evaluator still owns game state");
        } finally {
            releaseEvaluator.countDown();
        }

        assertTrue(callerResumed.await(5, TimeUnit.SECONDS));
        evaluator.join(5000);
        caller.join(5000);
        assertFalse(evaluator.isAlive());
        assertFalse(caller.isAlive());
        assertFalse(callerOverlappedEvaluator.get());
        assertNull(failure.get());
    }
}
