package forge.gamemodes.net.server;

import forge.game.card.CardView;
import forge.gamemodes.net.CompatibleObjectEncoder;
import forge.gamemodes.net.GameProtocolSender;
import forge.gamemodes.net.IRemote;
import forge.gamemodes.net.NetworkByteTracker;
import forge.gamemodes.net.ProtocolMethod;
import forge.gamemodes.net.event.IdentifiableNetEvent;
import forge.gamemodes.net.event.NetEvent;
import forge.trackable.Tracker;
import forge.util.ThreadUtil;
import io.netty.buffer.ByteBuf;
import io.netty.channel.embedded.EmbeddedChannel;
import org.testng.annotations.Test;

import java.io.IOException;
import java.io.ObjectOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

/** Verifies the network remote serializes entity-bearing requests before releasing the game lock. */
public class RemoteClientSendAndWaitLockTest {

    private static final class BlockingCardViewList extends ArrayList<CardView> {
        private static final long serialVersionUID = 1L;
        private static volatile CountDownLatch serializationStarted;
        private static volatile CountDownLatch allowSerialization;

        private void writeObject(final ObjectOutputStream out) throws IOException {
            serializationStarted.countDown();
            try {
                if (!allowSerialization.await(5, TimeUnit.SECONDS)) {
                    throw new IOException("timed out waiting to finish request serialization");
                }
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted during request serialization", e);
            }
            out.defaultWriteObject();
        }
    }

    private static final class CapturingRemote implements IRemote {
        private final RemoteClient delegate;
        private volatile IdentifiableNetEvent request;

        private CapturingRemote(final RemoteClient delegate) {
            this.delegate = delegate;
        }

        @Override
        public void send(final NetEvent event) {
            delegate.send(event);
        }

        @Override
        public Object sendAndWait(final IdentifiableNetEvent event) {
            request = event;
            return delegate.sendAndWait(event);
        }
    }

    @Test(timeOut = 15000)
    public void entityRequestIsSerializedBeforeLockIsReleasedForReply() throws Exception {
        final CountDownLatch serializationStarted = new CountDownLatch(1);
        final CountDownLatch allowSerialization = new CountDownLatch(1);
        final CountDownLatch mutationAttempted = new CountDownLatch(1);
        final CountDownLatch mutationAcquiredLock = new CountDownLatch(1);
        final CountDownLatch releaseMutation = new CountDownLatch(1);
        final CountDownLatch requestReturned = new CountDownLatch(1);
        final AtomicReference<Object> reply = new AtomicReference<>();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final ReentrantLock gameLock = new ReentrantLock(true);

        BlockingCardViewList.serializationStarted = serializationStarted;
        BlockingCardViewList.allowSerialization = allowSerialization;

        final Tracker tracker = new Tracker();
        final CompatibleObjectEncoder encoder = new CompatibleObjectEncoder(new NetworkByteTracker());
        encoder.setTracker(tracker);
        final EmbeddedChannel channel = new EmbeddedChannel(encoder);
        final RemoteClient remote = new RemoteClient(channel);
        final CapturingRemote capturingRemote = new CapturingRemote(remote);
        final GameProtocolSender sender = new GameProtocolSender(capturingRemote);

        final CardView host = new CardView(1, tracker, "Serialization test host");
        final CardView affected = new CardView(2, tracker, "Serialization test affected card");
        final BlockingCardViewList affectedCards = new BlockingCardViewList();
        affectedCards.add(affected);

        try {
            ThreadUtil.invokeInGameThread(() -> {
                try {
                    final Boolean value = ThreadUtil.callWithGameThreadLock(gameLock,
                            () -> sender.sendAndWait(ProtocolMethod.confirmWithCards,
                                    host, affectedCards, "Proceed?", true, List.of("Yes", "No")));
                    reply.set(value);
                } catch (final Throwable t) {
                    failure.set(t);
                } finally {
                    requestReturned.countDown();
                }
            });

            assertTrue(serializationStarted.await(5, TimeUnit.SECONDS),
                    "the entity-bearing argument list must enter Java serialization");

            ThreadUtil.invokeInGameThread(() -> {
                mutationAttempted.countDown();
                ThreadUtil.runWithGameThreadLock(gameLock, () -> {
                    mutationAcquiredLock.countDown();
                    try {
                        releaseMutation.await(5, TimeUnit.SECONDS);
                    } catch (final InterruptedException e) {
                        Thread.currentThread().interrupt();
                        failure.compareAndSet(null, e);
                    }
                });
            });

            assertTrue(mutationAttempted.await(5, TimeUnit.SECONDS));
            assertFalse(mutationAcquiredLock.await(150, TimeUnit.MILLISECONDS),
                    "another game-state task must not enter while CardView arguments are being serialized");

            allowSerialization.countDown();
            assertTrue(mutationAcquiredLock.await(5, TimeUnit.SECONDS),
                    "the competing game task must proceed once the request is dispatched and reply waiting begins");

            final IdentifiableNetEvent request = capturingRemote.request;
            assertNotNull(request, "the blocking request reached the remote boundary");
            channel.runPendingTasks();
            final ByteBuf encodedRequest = channel.readOutbound();
            assertNotNull(encodedRequest, "the serialized request was queued to the channel");
            try {
                assertTrue(encodedRequest.isReadable(), "the entity-bearing request produced encoded bytes");
            } finally {
                encodedRequest.release();
            }

            // The remote's reply path is independent of the game lock. Complete it while
            // the competing task deliberately holds that lock; the sender cannot return
            // until it has reacquired the lock after the reply.
            remote.getReplyPool().complete(request.getId(), Boolean.TRUE);
            assertFalse(requestReturned.await(150, TimeUnit.MILLISECONDS),
                    "the game operation must reacquire the state lock before returning from sendAndWait");

            releaseMutation.countDown();
            assertTrue(requestReturned.await(5, TimeUnit.SECONDS));
            assertEquals(reply.get(), Boolean.TRUE);
            assertNull(failure.get());
        } finally {
            allowSerialization.countDown();
            releaseMutation.countDown();
            if (capturingRemote.request != null) {
                remote.getReplyPool().complete(capturingRemote.request.getId(), Boolean.TRUE);
            }
            requestReturned.await(5, TimeUnit.SECONDS);
            channel.finishAndReleaseAll();
            BlockingCardViewList.serializationStarted = null;
            BlockingCardViewList.allowSerialization = null;
        }
    }
}
