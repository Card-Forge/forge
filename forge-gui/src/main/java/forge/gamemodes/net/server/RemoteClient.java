package forge.gamemodes.net.server;

import forge.gamemodes.net.CompatibleObjectDecoder;
import forge.gamemodes.net.CompatibleObjectEncoder;
import forge.gamemodes.net.ReplyPool;
import forge.trackable.Tracker;
import forge.gamemodes.net.event.IdentifiableNetEvent;
import forge.gamemodes.net.event.NetEvent;
import forge.util.IHasForgeLog;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;

import java.net.SocketAddress;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class RemoteClient implements IToClient, IHasForgeLog {

    /** Special value indicating the client hasn't been assigned a slot yet. */
    public static final int UNASSIGNED_SLOT = -1;

    /**
     * Token-bucket allowance for chat, sized for a person typing rather than a
     * script holding the key down. Read per call rather than into static final
     * fields, because Integer.getInteger in a static initialiser is fixed at
     * class-load and surefire shares one JVM, so a test could not vary them.
     * A burst of zero or less switches the limit off.
     */
    private static int chatBurst() {
        return Integer.getInteger("forge.net.chatBurst", 10);
    }

    private static int chatRefillMillis() {
        return Integer.getInteger("forge.net.chatRefillMillis", 1000);
    }

    private volatile Channel channel;
    private String username;
    private double chatTokens = chatBurst();
    private long chatLastRefill = System.currentTimeMillis();
    private int index = UNASSIGNED_SLOT;
    private boolean libgdx;
    private volatile ReplyPool replies = new ReplyPool();
    private volatile Tracker codecTracker;
    private volatile int codecConsumerId = -1;
    private final AtomicInteger sendErrors = new AtomicInteger(0);
    private RemoteClientGuiGame gui;

    // Package-private: SaturationLoggingHandler reads/resets these on writability transitions
    volatile long saturationStartMs = 0L;
    final AtomicInteger sendsDuringSaturation = new AtomicInteger(0);

    private void recordSendIfSaturated(final Channel ch) {
        if (!ch.isWritable()) {
            sendsDuringSaturation.incrementAndGet();
        }
    }

    private volatile Thread inputWorker;
    private final ThreadPoolExecutor inputThread = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> {
        final Thread thread = new Thread(r, "Net input");
        thread.setDaemon(true);
        inputWorker = thread;
        return thread;
    });

    public void invokeInInputThread(final Runnable proc) {
        inputThread.execute(proc);
    }

    public void invokeInInputThreadNowOrLater(final Runnable proc) {
        if (Thread.currentThread() == inputWorker) {
            proc.run();
        } else {
            inputThread.execute(proc);
        }
    }

    public RemoteClient(final Channel channel) {
        this.channel = channel;
        // The thread idles out, so a client that leaves for good needs no shutdown
        inputThread.allowCoreThreadTimeOut(true);
    }

    /**
     * Swap the underlying channel for a reconnecting client.
     * Updates the channel, creates a fresh ReplyPool, and re-applies the codec
     * tracker to the new channel's pipeline so IdRef resolution keeps working.
     */
    public void swapChannel(final Channel newChannel) {
        this.channel = newChannel;
        this.replies = new ReplyPool();
        applyCodecTracker(newChannel);
    }

    /**
     * Check if this client has been assigned a valid lobby slot.
     * @return true if the client has a valid slot (index >= 0)
     */
    public boolean hasValidSlot() {
        return index >= 0;
    }

    /** Remote peer address, for admission limits and logging. */
    public SocketAddress getRemoteAddress() {
        final Channel ch = channel;
        return ch == null ? null : ch.remoteAddress();
    }

    /**
     * Consume one chat allowance; false when the peer is over its rate.
     * Always true when the limit is switched off.
     */
    public synchronized boolean allowChatMessage() {
        final int burst = chatBurst();
        if (burst <= 0) {
            return true;
        }
        final long refill = Math.max(1, chatRefillMillis());
        final long now = System.currentTimeMillis();
        final long elapsed = now - chatLastRefill;
        if (elapsed > 0) {
            chatTokens = Math.min(burst, chatTokens + (double) elapsed / refill);
            chatLastRefill = now;
        }
        if (chatTokens < 1) {
            return false;
        }
        chatTokens -= 1;
        return true;
    }

    /** Encodes synchronously on the caller's thread. Returns null on failure (logged). */
    private ByteBuf encodeOnCallingThread(final NetEvent event) {
        final Channel ch = channel;
        final CompatibleObjectEncoder encoder = ch.pipeline().get(CompatibleObjectEncoder.class);
        if (encoder == null) {
            netLog.error("No encoder in pipeline for {} (event: {})", username, event);
            sendErrors.incrementAndGet();
            return null;
        }
        try {
            return encoder.encodeToBuf(event, ch.alloc());
        } catch (Exception e) {
            sendErrors.incrementAndGet();
            netLog.error(e, "Network encode error for {} (event: {})", username, event);
            return null;
        }
    }

    @Override
    public void send(final NetEvent event) {
        final Channel ch = channel;
        recordSendIfSaturated(ch);
        final ByteBuf encoded = encodeOnCallingThread(event);
        if (encoded == null) return;
        ch.writeAndFlush(encoded).addListener(f -> {
            if (!f.isSuccess()) {
                sendErrors.incrementAndGet();
                Throwable c = f.cause();
                if (c != null) {
                    netLog.error(c, "Network send error for {} (event: {})", username, event);
                } else {
                    netLog.error("Network send error for {} (event: {}, cause: {})",
                            username, event, f.isCancelled() ? "cancelled" : "no cause");
                }
            }
        });
    }

    @Override
    public void write(final NetEvent event) {
        final Channel ch = channel;
        recordSendIfSaturated(ch);
        final ByteBuf encoded = encodeOnCallingThread(event);
        if (encoded == null) return;
        ch.write(encoded).addListener(f -> {
            if (!f.isSuccess()) {
                sendErrors.incrementAndGet();
                Throwable c = f.cause();
                if (c != null) {
                    netLog.error(c, "Network write error for {} (event: {})", username, event);
                } else {
                    netLog.error("Network write error for {} (event: {}, cause: {})",
                            username, event, f.isCancelled() ? "cancelled" : "no cause");
                }
            }
        });
    }

    @Override
    public Object sendAndWait(final IdentifiableNetEvent event) {
        replies.initialize(event.getId());
        final Channel ch = channel;
        recordSendIfSaturated(ch);
        final ByteBuf encoded = encodeOnCallingThread(event);
        if (encoded == null) {
            replies.complete(event.getId(), null);
            return replies.get(event.getId());
        }
        ch.writeAndFlush(encoded).addListener(f -> {
            if (!f.isSuccess()) {
                sendErrors.incrementAndGet();
                Throwable c = f.cause();
                if (c != null) {
                    netLog.error(c, "sendAndWait write failed for {} (event: {})", username, event);
                } else {
                    netLog.error("sendAndWait write failed for {} (event: {}, cause: {})",
                            username, event, f.isCancelled() ? "cancelled" : "no cause");
                }
                replies.complete(event.getId(), null);
            }
        });
        return replies.get(event.getId());
    }

    public String getUsername() {
        return username;
    }
    public void setUsername(final String username) {
        this.username = username;
    }

    public int getIndex() {
        return index;
    }
    public void setIndex(final int index) {
        this.index = index;
    }

    public boolean isLibgdx() {
        return libgdx;
    }
    public void setLibgdx(final boolean libgdx) {
        this.libgdx = libgdx;
    }

    public RemoteClientGuiGame getGui() {
        return gui;
    }
    void setGui(final RemoteClientGuiGame gui) {
        this.gui = gui;
    }

    /**
     * Set the tracker and per-client consumerId on the channel's encoder and
     * decoder. Called when the game starts (before any client protocol
     * messages arrive). Cached so that {@link #swapChannel} can re-apply
     * after a reconnect. The consumerId is the {@code DeltaSyncManager} id
     * for this client; the encoder uses it to gate IdRef substitution to
     * objects this client has actually been told about.
     */
    public void setCodecTracker(Tracker tracker, int consumerId) {
        // Skip no-op rebinds: setGameView fires on every view push, the tracker changes per game.
        if (tracker == codecTracker && consumerId == codecConsumerId) {
            return;
        }
        this.codecTracker = tracker;
        this.codecConsumerId = consumerId;
        applyCodecTracker(channel);
    }

    private void applyCodecTracker(Channel ch) {
        if (codecTracker == null || ch == null) {
            return;
        }
        // Swap on the event loop so it lands between decoded frames: a message the
        // client sent against the previous game must not resolve against the new one.
        if (!ch.eventLoop().inEventLoop()) {
            ch.eventLoop().execute(() -> applyCodecTracker(ch));
            return;
        }
        CompatibleObjectEncoder encoder = ch.pipeline().get(CompatibleObjectEncoder.class);
        if (encoder != null) {
            encoder.setTracker(codecTracker);
            encoder.setConsumerId(codecConsumerId);
        }
        CompatibleObjectDecoder decoder = ch.pipeline().get(CompatibleObjectDecoder.class);
        if (decoder != null) {
            decoder.setTracker(codecTracker);
        }
    }

    public int getSendErrorCount() {
        return sendErrors.get();
    }

    ReplyPool getReplyPool() {
        return replies;
    }
}
