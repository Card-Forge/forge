package forge.gamemodes.net;

import forge.gamemodes.net.ForgeLobbyClient.Announcement;
import forge.gamemodes.net.ForgeLobbyClient.Room;
import forge.gamemodes.net.server.ServerGameLobby;
import forge.gui.FThreads;
import forge.gui.GuiBase;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Shared request queue and publication lifecycle for the online lobby. */
public final class ForgeLobbyDirectoryService {
    private static final int MAX_RESPONSE_BYTES = 512 * 1024;
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .callTimeout(8, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build();

    private final ScheduledExecutorService requests = Executors.newSingleThreadScheduledExecutor(task -> {
        final Thread thread = new Thread(task, "Forge public lobby");
        thread.setDaemon(true);
        return thread;
    });

    private boolean loading;
    private Hosting hosting;
    private boolean publishing;
    private ForgeLobbyRoomSync listing;

    public record Hosting(ServerGameLobby lobby, int port) {
        public Announcement preview() {
            return ForgeLobbyRoomSync.snapshot(new Announcement("", "", "", 2, 1, "", port,
                    "", "", true), lobby).announcement();
        }
    }

    public static ForgeLobbyClient selectDirectory(final String url) {
        return ForgeLobbyClient.selectDirectory(url, ForgeLobbyDirectoryService::request);
    }

    private static ForgeLobbyClient.Response request(final URI uri, final String method, final String token,
                                                    final String body, final boolean readBody) throws IOException {
        final Request.Builder builder = new Request.Builder().url(uri.toString()).header("Accept", "application/json")
                .method(method, body == null ? null : RequestBody.create(MediaType.get("application/json"), body));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        try (var response = HTTP.newCall(builder.build()).execute()) {
            if (!readBody || !response.isSuccessful() || response.body() == null) {
                return new ForgeLobbyClient.Response(response.code(), "");
            }
            try (var input = response.body().byteStream()) {
                final var result = new java.io.ByteArrayOutputStream();
                final byte[] buffer = new byte[4096];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (result.size() + count > MAX_RESPONSE_BYTES) {
                        throw new IOException("Public lobby response exceeds size limit");
                    }
                    result.write(buffer, 0, count);
                }
                return new ForgeLobbyClient.Response(response.code(), new String(result.toByteArray(), StandardCharsets.UTF_8));
            }
        }
    }

    public void browse(final ForgeLobbyClient api, final Consumer<List<Room>> callback, final Runnable failed) {
        if (loading || api == null) {
            return;
        }
        loading = true;
        requests.execute(() -> {
            List<Room> rooms = null;
            try {
                rooms = api.listAvailable();
            } catch (final IOException | InterruptedException | RuntimeException e) {
                // Report the failure on the UI thread and allow another attempt.
            } finally {
                final List<Room> result = rooms;
                FThreads.invokeInEdtLater(() -> {
                    loading = false;
                    if (result == null) {
                        failed.run();
                    } else {
                        callback.accept(result);
                    }
                });
            }
        });
    }

    public synchronized void startHosting(final ServerGameLobby lobby, final int port) {
        stopHosting();
        hosting = new Hosting(lobby, port);
    }

    public synchronized Hosting hosting() {
        return hosting;
    }

    public synchronized boolean isPublishing() {
        return publishing;
    }

    public synchronized boolean isListed() {
        return listing != null;
    }

    public synchronized void stopHosting() {
        if (listing != null) {
            listing.stop();
        }
        listing = null;
        hosting = null;
        publishing = false;
    }

    public synchronized void publish(final Hosting expected, final ForgeLobbyClient api, final String address,
                                     final ForgeLobbyLabels.Language language, final String description,
                                     final Runnable published, final Runnable failed) {
        if (hosting != expected || publishing || listing != null) {
            return;
        }
        final var details = new Announcement("", "", language.apiValue(), 2, 1, address, expected.port(),
                GuiBase.getInterface().getCurrentVersion(), description, true);
        final var initial = ForgeLobbyRoomSync.snapshot(details, expected.lobby());
        publishing = true;
        requests.execute(() -> {
            try {
                final var publication = api.publish(initial.announcement());
                FThreads.invokeInEdtLater(() -> finishPublication(expected,
                        new ForgeLobbyRoomSync(api, requests, expected.lobby(), publication, initial), published));
            } catch (final IOException | InterruptedException | RuntimeException e) {
                FThreads.invokeInEdtLater(() -> finishPublication(expected, null, failed));
            }
        });
    }

    private synchronized void finishPublication(final Hosting expected, final ForgeLobbyRoomSync result, final Runnable callback) {
        if (hosting != expected) {
            if (result != null) {
                result.stop();
            }
            return;
        }
        publishing = false;
        listing = result;
        if (listing != null) {
            listing.start();
        }
        FThreads.invokeInEdtLater(callback);
    }
}
