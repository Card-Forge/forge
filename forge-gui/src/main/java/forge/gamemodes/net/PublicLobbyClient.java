package forge.gamemodes.net;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import forge.gui.FThreads;
import forge.localinstance.properties.ForgeNetPreferences.FNetPref;
import forge.model.FModel;
import forge.util.IHasForgeLog;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** HTTP client for a public lobby's room API. */
public final class PublicLobbyClient implements IHasForgeLog {
    private static final String CLIENT = "forge";
    private static final int MAX_RESPONSE_BYTES = 512 * 1024;
    private static final int TIMEOUT_MILLIS = 8000;
    private static final ExecutorService BROWSE = Executors.newSingleThreadExecutor(task -> {
        final Thread thread = new Thread(task, "Forge public lobby browse");
        thread.setDaemon(true);
        return thread;
    });

    private final String url;
    private final URI endpoint;

    private PublicLobbyClient(final String url, final URI endpoint) {
        this.url = url;
        this.endpoint = endpoint;
    }

    public static String lobbyUrl() {
        return FModel.getNetPreferences().getPref(FNetPref.NET_PUBLIC_LOBBY_URL);
    }

    /** Remembers the chosen lobby URL and returns its client, or null for a blank URL. */
    public static PublicLobbyClient selectLobby(final String input) {
        final String url = input.trim();
        final URI endpoint = url.isEmpty() ? null : roomsEndpoint(url);
        final var preferences = FModel.getNetPreferences();
        if (!url.equals(lobbyUrl())) {
            preferences.setPref(FNetPref.NET_PUBLIC_LOBBY_URL, url);
            preferences.save();
        }
        return endpoint == null ? null : new PublicLobbyClient(url, endpoint);
    }

    static URI roomsEndpoint(final String url) {
        final URI uri = URI.create(url);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null || url.indexOf('=') >= 0
                || uri.getPort() == 0 || uri.getPort() > 65535) {
            throw new IllegalArgumentException("Expected a public lobby HTTPS URL");
        }
        final String base = uri.toASCIIString().replaceFirst("/+$", "");
        return URI.create(base.endsWith("/api/v1/rooms") ? base : base + "/api/v1/rooms");
    }

    public String url() {
        return url;
    }

    public record Announcement(String name, String format, String language, int capacity,
                               int players, String address, int port, String version, String description,
                               boolean publicAddressAccepted) {}

    public record Publication(String id, String token) {}

    public record Room(String name, String format, String language, String address, int port,
                       String version, String status, int availableSlots, Integer capacity, Integer players,
                       String description) {
        public boolean canJoin() {
            return "open".equals(status) && availableSlots > 0;
        }

        public String connectionAddress() {
            return (address.contains(":") ? "[" + address + "]" : address) + ":" + port;
        }
    }

    public List<Room> list() throws IOException {
        final JsonObject response = request("GET", null, null, 200);
        final List<Room> result = new ArrayList<>();
        try {
            for (final JsonElement item : response.getAsJsonArray("rooms")) {
                try {
                    final JsonObject room = item.getAsJsonObject();
                    if (room.has("client") && !CLIENT.equals(string(room, "client"))) {
                        continue;
                    }
                    result.add(new Room(string(room, "name"), string(room, "format"), string(room, "language"),
                            string(room, "address"), requiredInt(room, "port"), string(room, "version"),
                            string(room, "status"), requiredInt(room, "availableSlots"),
                            optionalInt(room, "capacity"), optionalInt(room, "players"),
                            string(room, "description")));
                } catch (final RuntimeException e) {
                    netLog.warn(e, "Skipping malformed public lobby room from {}", endpoint);
                }
            }
        } catch (final RuntimeException e) {
            throw new IOException("Invalid public lobby room list", e);
        }
        return result;
    }

    /** Lists the lobby's games off the UI thread and reports back on it. */
    public void browse(final Consumer<List<Room>> callback, final Runnable failed) {
        BROWSE.execute(() -> {
            List<Room> rooms = null;
            try {
                rooms = listAvailable();
            } catch (final IOException | RuntimeException e) {
                netLog.warn(e, "Could not list rooms from public lobby {}", url);
            }
            final List<Room> result = rooms;
            FThreads.invokeInEdtLater(() -> {
                if (result == null) {
                    failed.run();
                } else {
                    callback.accept(result);
                }
            });
        });
    }

    public List<Room> listAvailable() throws IOException {
        return list().stream().filter(room -> room.address() != null
                && !room.address().trim().isEmpty() && room.port() > 0 && room.port() <= 65535)
                .sorted(Comparator.comparing(PublicLobbyLabels::roomFormat, String.CASE_INSENSITIVE_ORDER))
                .collect(Collectors.toList());
    }

    private static int requiredInt(final JsonObject room, final String key) {
        final Integer value = optionalInt(room, key);
        if (value == null) {
            throw new IllegalArgumentException("Expected an integer for " + key);
        }
        return value;
    }

    private static Integer optionalInt(final JsonObject room, final String key) {
        final JsonElement field = room.get(key);
        if (field == null || !field.isJsonPrimitive() || !field.getAsJsonPrimitive().isNumber()) {
            return null;
        }
        return field.getAsBigDecimal().intValueExact();
    }

    public Publication publish(final Announcement announcement) throws IOException {
        final JsonObject room = request("POST", null, toJson(announcement), 201);
        final String id = string(room, "id");
        final String token = string(room, "token");
        if (id == null || token == null) {
            throw new IOException("Incomplete public lobby publication");
        }
        return new Publication(id, token);
    }

    public void update(final Publication publication, final Announcement announcement, final String status)
            throws IOException {
        final JsonObject body = toJson(announcement);
        body.addProperty("status", status);
        request("PUT", publication, body, 200);
    }

    public void close(final Publication publication) throws IOException {
        request("DELETE", publication, null, 200);
    }

    private static JsonObject toJson(final Announcement announcement) {
        final JsonObject body = new JsonObject();
        body.addProperty("client", CLIENT);
        body.addProperty("name", announcement.name());
        body.addProperty("format", PublicLobbyLabels.formatId(announcement.format()));
        body.addProperty("language", announcement.language());
        body.addProperty("capacity", announcement.capacity());
        body.addProperty("players", announcement.players());
        body.addProperty("address", announcement.address());
        body.addProperty("port", announcement.port());
        body.addProperty("version", announcement.version());
        body.addProperty("description", announcement.description());
        body.addProperty("publicAddressAccepted", announcement.publicAddressAccepted());
        return body;
    }

    private static String string(final JsonObject object, final String key) {
        final JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }

    private JsonObject request(final String method, final Publication publication, final JsonObject body,
                               final int expected) throws IOException {
        final URI uri;
        if (publication != null) {
            uri = URI.create(endpoint + "?id=" + URLEncoder.encode(publication.id(), StandardCharsets.UTF_8.name()));
        } else if ("GET".equals(method)) {
            uri = URI.create(endpoint + "?client=" + CLIENT);
        } else {
            uri = endpoint;
        }
        final HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
        try {
            connection.setRequestMethod(method);
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(TIMEOUT_MILLIS);
            connection.setReadTimeout(TIMEOUT_MILLIS);
            connection.setRequestProperty("Accept", "application/json");
            if (publication != null) {
                connection.setRequestProperty("Authorization", "Bearer " + publication.token());
            }
            if (body != null) {
                final byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(bytes.length);
                connection.setRequestProperty("Content-Type", "application/json");
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(bytes);
                }
            }
            final int status = connection.getResponseCode();
            if (status != expected) {
                throw new IOException("Public lobby HTTP " + status + " for " + method + " " + endpoint);
            }
            final String text = readBody(connection);
            return text.isBlank() ? new JsonObject() : JsonParser.parseString(text).getAsJsonObject();
        } catch (final IllegalStateException | JsonParseException e) {
            throw new IOException("Invalid public lobby response for " + method + " " + endpoint, e);
        } finally {
            connection.disconnect();
        }
    }

    private static String readBody(final HttpURLConnection connection) throws IOException {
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
            return result.toString(StandardCharsets.UTF_8.name());
        }
    }
}
