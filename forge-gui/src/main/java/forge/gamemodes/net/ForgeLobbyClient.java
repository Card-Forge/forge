package forge.gamemodes.net;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import forge.localinstance.properties.ForgeNetPreferences.FNetPref;
import forge.model.FModel;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

/** HTTP client for the Forge Lobby room directory. */
public final class ForgeLobbyClient {
    private static final String CLIENT = "forge";

    @FunctionalInterface
    public interface Transport {
        Response request(URI uri, String method, String token, String body, boolean readBody)
                throws IOException, InterruptedException;
    }

    public record Response(int status, String body) {}

    private final URI endpoint;
    private final Transport transport;

    public ForgeLobbyClient(final URI endpoint, final Transport transport) {
        this.endpoint = endpoint;
        this.transport = transport;
    }

    public static String directoryUrl() {
        return FModel.getNetPreferences().getPref(FNetPref.NET_ROOM_DIRECTORY_URL);
    }

    public static ForgeLobbyClient selectDirectory(final String input, final Transport transport) {
        final String url = input.trim();
        final URI endpoint = url.isEmpty() ? null : roomsEndpoint(url);
        final var preferences = FModel.getNetPreferences();
        if (!url.equals(directoryUrl())) {
            preferences.setPref(FNetPref.NET_ROOM_DIRECTORY_URL, url);
            preferences.save();
        }
        return endpoint == null ? null : new ForgeLobbyClient(endpoint, transport);
    }

    static URI roomsEndpoint(final String url) {
        final URI uri = URI.create(url);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null || url.indexOf('=') >= 0
                || uri.getPort() == 0 || uri.getPort() > 65535) {
            throw new IllegalArgumentException("Expected a directory HTTPS URL");
        }
        final String base = uri.toASCIIString().replaceFirst("/+$", "");
        return URI.create(base.endsWith("/api/v1/rooms") ? base : base + "/api/v1/rooms");
    }

    public record Announcement(String name, String format, String language, int capacity,
                               int players, String address, int port, String version, String description,
                               boolean publicAddressAccepted) {}

    public record Publication(String id, String token) {
        @Override
        public String toString() {
            return id;
        }
    }

    public record Room(String name, String format, String language, String address, int port,
                       String version, String status, int availableSlots, Integer capacity, Integer players,
                       String description, String updatedAt) {
        public boolean canJoin() {
            return "open".equals(status) && availableSlots > 0;
        }

        public String connectionAddress() {
            return (address.contains(":") ? "[" + address + "]" : address) + ":" + port;
        }
    }

    public List<Room> list() throws IOException, InterruptedException {
        final List<Room> result = new ArrayList<>();
        try {
            for (final JsonElement item : request("GET", null, null, 200, true).getAsJsonArray("rooms")) {
                final JsonObject room = item.getAsJsonObject();
                if (room.has("client") && !CLIENT.equals(string(room, "client"))) {
                    continue;
                }
                result.add(new Room(string(room, "name"), string(room, "format"), string(room, "language"),
                        string(room, "address"), requiredInt(room, "port"), string(room, "version"),
                        string(room, "status"), requiredInt(room, "availableSlots"),
                        optionalInt(room, "capacity"), optionalInt(room, "players"),
                        string(room, "description"), string(room, "updatedAt")));
            }
        } catch (final RuntimeException e) {
            throw new IOException("Invalid Forge Lobby room list", e);
        }
        return result;
    }

    public List<Room> listAvailable() throws IOException, InterruptedException {
        return list().stream().filter(room -> room.address() != null
                && !room.address().trim().isEmpty() && room.port() > 0 && room.port() <= 65535)
                .sorted(Comparator.comparing(ForgeLobbyLabels::roomFormat, String.CASE_INSENSITIVE_ORDER))
                .collect(Collectors.toList());
    }

    private static int requiredInt(final JsonObject room, final String key) {
        final JsonElement field = room.get(key);
        if (field == null || !field.isJsonPrimitive() || !field.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("Expected an integer for " + key);
        }
        return field.getAsBigDecimal().intValueExact();
    }

    private static Integer optionalInt(final JsonObject room, final String key) {
        final JsonElement field = room.get(key);
        return field != null && field.isJsonPrimitive() && field.getAsJsonPrimitive().isNumber()
                ? field.getAsInt() : null;
    }

    public Publication publish(final Announcement announcement) throws IOException, InterruptedException {
        final JsonObject body = toJson(announcement);
        JsonObject room;
        try {
            room = request("POST", null, body, 201, true);
        } catch (final DirectoryStatusException e) {
            if (e.status != 400 || !useLegacyValues(body, announcement)) {
                throw e;
            }
            room = request("POST", null, body, 201, true);
        }
        final String id = string(room, "id");
        final String token = string(room, "token");
        if (id == null || token == null) {
            throw new IOException("Incomplete Forge Lobby publication");
        }
        return new Publication(id, token);
    }

    public void update(final Publication publication, final Announcement announcement, final String status)
            throws IOException, InterruptedException {
        final JsonObject body = toJson(announcement);
        body.addProperty("status", status);
        try {
            request("PUT", publication, body, 200, false);
        } catch (final DirectoryStatusException e) {
            if (e.status != 405) {
                throw e;
            }
            useLegacyValues(body, announcement);
            request("PATCH", publication, body, 200, false);
        }
    }

    public void close(final Publication publication) throws IOException, InterruptedException {
        request("DELETE", publication, null, 200, false);
    }

    private static JsonObject toJson(final Announcement announcement) {
        final JsonObject body = new JsonObject();
        body.addProperty("client", CLIENT);
        body.addProperty("name", announcement.name());
        body.addProperty("format", ForgeLobbyLabels.formatId(announcement.format()));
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

    private static boolean useLegacyValues(final JsonObject body, final Announcement announcement) {
        final String language = ForgeLobbyLabels.legacyLanguage(announcement.language());
        final boolean changed = !language.equals(announcement.language())
                || !body.get("format").getAsString().equals(announcement.format());
        body.addProperty("language", language);
        body.addProperty("format", announcement.format());
        return changed;
    }

    private static final class DirectoryStatusException extends IOException {
        private final int status;

        private DirectoryStatusException(final int status) {
            super("Public lobby HTTP " + status);
            this.status = status;
        }
    }

    private static String string(final JsonObject object, final String key) {
        final JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }

    private JsonObject request(final String method, final Publication publication, final JsonObject body,
                               final int expected, final boolean readBody) throws IOException, InterruptedException {
        final URI uri;
        if (publication != null) {
            uri = URI.create(endpoint + "?id=" + URLEncoder.encode(publication.id(), StandardCharsets.UTF_8.name()));
        } else if ("GET".equals(method)) {
            uri = URI.create(endpoint + "?client=" + CLIENT);
        } else {
            uri = endpoint;
        }
        final Response response = transport.request(uri, method, publication == null ? null : publication.token(),
                body == null ? null : body.toString(), readBody);
        if (response.status() != expected) {
            throw new DirectoryStatusException(response.status());
        }
        if (!readBody) {
            return null;
        }
        try {
            return JsonParser.parseString(response.body()).getAsJsonObject();
        } catch (final RuntimeException e) {
            throw new IOException("Invalid Forge Lobby response", e);
        }
    }
}
