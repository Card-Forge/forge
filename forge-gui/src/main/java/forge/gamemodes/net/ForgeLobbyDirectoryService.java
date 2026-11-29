package forge.gamemodes.net;

import com.google.gson.JsonParser;

import forge.gamemodes.net.ForgeLobbyClient.Announcement;
import forge.gamemodes.net.ForgeLobbyClient.Room;
import forge.gamemodes.net.server.ServerGameLobby;
import forge.gui.FThreads;
import forge.gui.GuiBase;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Consumer;

/** Shared request queue and publication lifecycle for the online lobby. */
public final class ForgeLobbyDirectoryService {
    private static final URI REGISTRY = URI.create("https://forge-lobby.pages.dev/api/v1/lobbies");
    private static final int MAX_RESPONSE_BYTES = 512 * 1024;
    private static final int TIMEOUT_MILLIS = 8000;

    private final ScheduledExecutorService requests = Executors.newSingleThreadScheduledExecutor(task -> {
        final Thread thread = new Thread(task, "Forge public lobby");
        thread.setDaemon(true);
        return thread;
    });

    private boolean loading;
    private boolean loadingRegistry;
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
        final HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
        try {
            connection.setRequestMethod(method);
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(TIMEOUT_MILLIS);
            connection.setReadTimeout(TIMEOUT_MILLIS);
            connection.setRequestProperty("Accept", "application/json");
            if (token != null) {
                connection.setRequestProperty("Authorization", "Bearer " + token);
            }
            if (body != null) {
                final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(bytes.length);
                connection.setRequestProperty("Content-Type", "application/json");
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(bytes);
                }
            }
            final int status = connection.getResponseCode();
            if (!readBody || status < 200 || status >= 300) {
                return new ForgeLobbyClient.Response(status, "");
            }
            try (InputStream input = connection.getInputStream()) {
                final ByteArrayOutputStream result = new ByteArrayOutputStream();
                final byte[] buffer = new byte[4096];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (result.size() + count > MAX_RESPONSE_BYTES) {
                        throw new IOException("Public lobby response exceeds size limit");
                    }
                    result.write(buffer, 0, count);
                }
                return new ForgeLobbyClient.Response(status, result.toString(StandardCharsets.UTF_8.name()));
            }
        } finally {
            connection.disconnect();
        }
    }

    public record RegisteredLobby(String name, String url) {
        @Override
        public String toString() {
            return name;
        }
    }

    public void loadRegisteredLobbies(final Consumer<List<RegisteredLobby>> callback) {
        if (loadingRegistry || loading) {
            return;
        }
        loadingRegistry = true;
        requests.execute(() -> {
            List<RegisteredLobby> result;
            try {
                result = readRegistry();
            } catch (final IOException | RuntimeException e) {
                result = List.of();
            }
            final List<RegisteredLobby> lobbies = result;
            FThreads.invokeInEdtLater(() -> {
                try {
                    callback.accept(lobbies);
                } finally {
                    loadingRegistry = false;
                }
            });
        });
    }

    private static List<RegisteredLobby> readRegistry() throws IOException {
        final var response = request(REGISTRY, "GET", null, null, true);
        if (response.status() != 200) {
            return List.of();
        }
        final var entries = JsonParser.parseString(response.body()).getAsJsonObject().getAsJsonArray("lobbies");
        final List<RegisteredLobby> lobbies = new ArrayList<>();
        for (final var entry : entries) {
            try {
                final var lobby = entry.getAsJsonObject();
                final String name = lobby.get("name").getAsString().trim();
                final String url = lobby.get("url").getAsString().trim();
                if (!name.isEmpty()) {
                    ForgeLobbyClient.roomsEndpoint(url);
                    lobbies.add(new RegisteredLobby(name, url));
                }
            } catch (final RuntimeException e) {
                // A bad registry row should not hide the remaining lobbies or manual entry.
            }
        }
        return lobbies;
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

    public synchronized Announcement listedDetails() {
        return listing == null ? null : listing.details();
    }

    public synchronized void unpublish() {
        if (listing != null) {
            listing.stop();
        }
        listing = null;
    }

    public synchronized void stopHosting() {
        unpublish();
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
