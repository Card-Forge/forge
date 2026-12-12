package forge.util;

import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

public class ThreadUtil {
    private static final ThreadLocal<ReentrantLock> currentGameThreadLock = new ThreadLocal<>();
    static {
        System.out.printf("(ThreadUtil first call): Running with priority %d%n", Thread.currentThread().getPriority());
    }

    private static class WorkerThreadFactory implements ThreadFactory {
        private int countr = 0;
        private String prefix = "";

        public WorkerThreadFactory(String prefix) {
            this.prefix = prefix;
        }

        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, prefix + "-" + countr++);
            t.setDaemon(true); //set daemon to true for succesfully exiting the game while disposing assets
            return t;
        }
    }

    private final static ExecutorService gameThreadPool = Executors.newCachedThreadPool(new WorkerThreadFactory("Game"));
    private static ExecutorService getGameThreadPool() { return gameThreadPool; }
    private final static ScheduledExecutorService scheduledPool = Executors.newScheduledThreadPool(2, new WorkerThreadFactory("Delayed"));
    private static ScheduledExecutorService getScheduledPool() { return scheduledPool; }

    // This pool is designed to parallel CPU or IO intensive tasks like parse cards or download images, assuming a load factor of 0.5
    public final static ExecutorService getComputingPool(float loadFactor) {
        return Executors.newFixedThreadPool((int) (Runtime.getRuntime().availableProcessors() / (1 - loadFactor)), r -> {
            Thread t = Executors.defaultThreadFactory().newThread(r);
            t.setDaemon(true);
            return t;
        });
    }

    public static boolean isMultiCoreSystem() {
        return Runtime.getRuntime().availableProcessors() > 1;
    }

    public static void invokeInGameThread(Runnable toRun) {
        getGameThreadPool().execute(toRun);
    }

    /** Runs an operation while holding the lock owned by the specific game. */
    public static <T> T callWithGameThreadLock(final ReentrantLock lock, final Supplier<T> toCall) {
        final ReentrantLock previous = currentGameThreadLock.get();
        lock.lock();
        currentGameThreadLock.set(lock);
        try {
            return toCall.get();
        } finally {
            if (previous == null) {
                currentGameThreadLock.remove();
            } else {
                currentGameThreadLock.set(previous);
            }
            lock.unlock();
        }
    }

    public static void runWithGameThreadLock(final ReentrantLock lock, final Runnable toRun) {
        callWithGameThreadLock(lock, () -> {
            toRun.run();
            return null;
        });
    }

    /**
     * Runs a blocking GUI/network request without monopolizing this game's lock.
     * The lock is reacquired before the game loop continues.
     */
    public static <T> T callWhileGameThreadPaused(final Supplier<T> toCall) {
        final ReentrantLock lock = currentGameThreadLock.get();
        final int holdCount = lock != null && lock.isHeldByCurrentThread() ? lock.getHoldCount() : 0;
        if (holdCount == 0) {
            return toCall.get();
        }
        for (int i = 0; i < holdCount; i++) {
            lock.unlock();
        }
        try {
            return toCall.get();
        } finally {
            for (int i = 0; i < holdCount; i++) {
                lock.lock();
            }
        }
    }

    /** Waits for player input while allowing the input callback to acquire this game's lock. */
    public static void awaitGameThreadPause(final CountDownLatch done) throws InterruptedException {
        final ReentrantLock lock = currentGameThreadLock.get();
        final int holdCount = lock != null && lock.isHeldByCurrentThread() ? lock.getHoldCount() : 0;
        if (holdCount == 0) {
            done.await();
            return;
        }
        for (int i = 0; i < holdCount; i++) {
            lock.unlock();
        }
        try {
            done.await();
        } finally {
            for (int i = 0; i < holdCount; i++) {
                lock.lock();
            }
        }
    }

    public static ScheduledFuture<?> delay(int milliseconds, Runnable inputUpdater) {
        return getScheduledPool().schedule(inputUpdater, milliseconds, TimeUnit.MILLISECONDS);
    }

    public static boolean isGameThread() {
        return Thread.currentThread().getName().startsWith("Game");
    }


    private static ExecutorService service = Executors.newWorkStealingPool();
    public static ExecutorService getServicePool() {
        return service;
    }
    public static void refreshServicePool() {
        service = Executors.newWorkStealingPool();
    }
    public static <T> T limit(Callable<T> task, long millis){
        Future<T> future = null;
        T result;
        try {
            future = service.submit(task);
            result = future.get(millis, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            result = null;
        } finally {
            if (future != null)
                future.cancel(true);
        }
        return result;
    }
    public static <T> T executeWithTimeout(Callable<T> task, int milliseconds) {
        ExecutorService executor = Executors.newCachedThreadPool(r -> {
            Thread thread = new Thread(r);
            thread.setDaemon(true);
            return thread;
        });
        Future<T> future = executor.submit(task);
        T result;
        try {
            result = future.get(milliseconds, TimeUnit.MILLISECONDS); 
        }
        catch (Exception e) { //handle timeout and other exceptions
            e.printStackTrace();
            result = null;
        }
        finally {
           future.cancel(true);
        }
        return result;
    }
}