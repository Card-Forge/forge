package forge.gamemodes.net;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import forge.gamemodes.net.PublicLobbyClient.Announcement;
import forge.gamemodes.net.server.ServerGameLobby;
import forge.gui.FThreads;
import forge.gui.GuiBase;
import forge.localinstance.properties.ForgeNetPreferences.FNetPref;
import forge.model.FModel;
import forge.util.IHasForgeLog;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

/** Saved lobbies and the host's public lobby listing. */
public final class PublicLobbyService implements IHasForgeLog {
    private final ScheduledExecutorService requests = Executors.newSingleThreadScheduledExecutor(task -> {
        final Thread thread = new Thread(task, "Forge public lobby");
        thread.setDaemon(true);
        return thread;
    });

    private Hosting hosting;
    private boolean publishing;
    private PublicLobbyListing listing;

    public record Hosting(ServerGameLobby lobby, int port) {
        public Announcement preview() {
            return PublicLobbyListing.snapshot(new Announcement("", "", "", 2, 1, "", port,
                    "", "", true), lobby).announcement();
        }
    }

    public record SavedLobby(String name, String url) {
        @Override
        public String toString() {
            return name;
        }
    }

    public static List<SavedLobby> savedLobbies() {
        final List<SavedLobby> lobbies = new ArrayList<>();
        try {
            final String saved = FModel.getNetPreferences().getPref(FNetPref.NET_SAVED_LOBBIES);
            for (final JsonElement entry : JsonParser.parseString(saved).getAsJsonArray()) {
                final JsonObject lobby = entry.getAsJsonObject();
                lobbies.add(new SavedLobby(lobby.get("name").getAsString(), lobby.get("url").getAsString()));
            }
        } catch (final RuntimeException e) {
            netLog.warn(e, "Ignoring unreadable saved public lobbies");
        }
        return lobbies;
    }

    public static SavedLobby savedLobbyFor(final String url) {
        for (final SavedLobby lobby : savedLobbies()) {
            if (lobby.url().equals(url)) {
                return lobby;
            }
        }
        return null;
    }

    /** Replaces old with replacement in place (adds when old is null, removes when replacement is null), keeping one entry per URL. */
    public static void replaceSavedLobby(final SavedLobby old, final SavedLobby replacement) {
        final List<SavedLobby> lobbies = savedLobbies();
        final int index = old == null ? -1 : lobbies.indexOf(old);
        lobbies.remove(old);
        if (replacement != null) {
            lobbies.removeIf(lobby -> lobby.url().equals(replacement.url()));
            lobbies.add(index < 0 ? lobbies.size() : Math.min(index, lobbies.size()), replacement);
        }
        saveLobbies(lobbies);
    }

    public static void saveLobbies(final List<SavedLobby> lobbies) {
        final JsonArray entries = new JsonArray();
        for (final SavedLobby lobby : lobbies) {
            final JsonObject entry = new JsonObject();
            entry.addProperty("name", lobby.name());
            entry.addProperty("url", lobby.url());
            entries.add(entry);
        }
        final var preferences = FModel.getNetPreferences();
        // HTML-safe output escapes '=', which would otherwise split the preference line
        preferences.setPref(FNetPref.NET_SAVED_LOBBIES, new Gson().toJson(entries));
        preferences.save();
    }

    public static boolean isLobbyUrl(final String url) {
        try {
            PublicLobbyClient.roomsEndpoint(url.trim());
            return true;
        } catch (final IllegalArgumentException e) {
            return false;
        }
    }

    /** The host part of an address the player typed, without the brackets of an IPv6 literal. */
    public static String hostAddress(final String input) {
        final String trimmed = input.trim();
        return trimmed.startsWith("[") && trimmed.endsWith("]") ? trimmed.substring(1, trimmed.length() - 1) : trimmed;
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

    public synchronized PublicLobbyClient listedLobby() {
        return listing == null ? null : listing.lobby();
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

    public synchronized void publish(final Hosting expected, final PublicLobbyClient api, final String address,
                                     final PublicLobbyLabels.Language language, final String description,
                                     final Runnable published, final Runnable failed) {
        if (hosting != expected || publishing || listing != null) {
            return;
        }
        final var initial = PublicLobbyListing.snapshot(details(expected, address, language, description), expected.lobby());
        publishing = true;
        requests.execute(() -> {
            try {
                final var publication = api.publish(initial.announcement());
                FThreads.invokeInEdtLater(() -> finishPublication(expected,
                        new PublicLobbyListing(api, requests, expected.lobby(), publication, initial), published));
            } catch (final IOException | RuntimeException e) {
                netLog.warn(e, "Could not publish to public lobby {}", api.url());
                FThreads.invokeInEdtLater(() -> finishPublication(expected, null, failed));
            }
        });
    }

    /** Sends edited details through the live listing, which keeps its id. */
    public synchronized void updateListing(final String address, final PublicLobbyLabels.Language language,
                                           final String description) {
        if (listing != null && hosting != null) {
            listing.updateDetails(details(hosting, address, language, description));
        }
    }

    private static Announcement details(final Hosting hosting, final String address,
                                        final PublicLobbyLabels.Language language, final String description) {
        return new Announcement("", "", language.apiValue(), 2, 1, address, hosting.port(),
                GuiBase.getInterface().getCurrentVersion(), description, true);
    }

    private synchronized void finishPublication(final Hosting expected, final PublicLobbyListing result, final Runnable callback) {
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
