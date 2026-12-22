package forge.gamemodes.net;

import forge.game.GameFormat;
import forge.game.GameType;
import forge.deck.FormatChoices;
import forge.gamemodes.match.LobbySlotType;
import forge.gamemodes.net.PublicLobbyClient.Announcement;
import forge.gamemodes.net.PublicLobbyClient.Publication;
import forge.gamemodes.net.server.ServerGameLobby;
import forge.gui.FThreads;
import forge.util.IHasForgeLog;

import java.io.IOException;
import java.util.StringJoiner;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Keeps a host's public lobby listing in sync with the hosted game. */
public final class PublicLobbyListing implements IHasForgeLog {
    private final PublicLobbyClient api;
    private final ScheduledExecutorService requests;
    private volatile boolean stopped;
    private final ServerGameLobby lobby;
    private final Publication publication;
    private Announcement details;
    private ScheduledFuture<?> changes;
    private ScheduledFuture<?> refresh;
    private RoomState saved;
    private boolean started;
    private boolean updating;
    private boolean pending;

    public record RoomState(Announcement announcement, String status) {}

    public PublicLobbyListing(final PublicLobbyClient api, final ScheduledExecutorService requests,
                             final ServerGameLobby lobby,
                             final Publication publication, final RoomState initial) {
        this.api = api;
        this.requests = requests;
        this.lobby = lobby;
        this.publication = publication;
        details = initial.announcement();
        // POST always creates an open announcement
        saved = new RoomState(details, "open");
    }

    public Announcement details() {
        return details;
    }

    public PublicLobbyClient lobby() {
        return api;
    }

    // Called from the UI thread, like sync
    public void updateDetails(final Announcement edited) {
        details = edited;
        sync(false);
    }

    // Called from the UI thread; network callbacks post changes to that same thread
    public void start() {
        started = true;
        lobby.setRoomStateListener(() -> FThreads.invokeInEdtLater(this::scheduleChange));
        // Include changes made while the original POST was in flight
        sync(false);
        refresh = requests.scheduleWithFixedDelay(() -> FThreads.invokeInEdtLater(() -> sync(true)),
                60, 60, TimeUnit.SECONDS);
    }

    public void stop() {
        stopped = true;
        FThreads.invokeInEdtLater(() -> {
            if (changes != null) {
                changes.cancel(false);
            }
            if (refresh != null) {
                refresh.cancel(false);
            }
            if (started) {
                lobby.setRoomStateListener(null);
            }
        });
        requests.execute(() -> {
            try {
                api.close(publication);
            } catch (final IOException e) {
                // The lobby expires the listing if removal fails
                netLog.warn(e, "Could not remove listing from public lobby {}", api.url());
            }
        });
    }

    private void scheduleChange() {
        if (!stopped) {
            if (changes != null) {
                changes.cancel(false);
            }
            changes = requests.schedule(() -> FThreads.invokeInEdtLater(() -> sync(false)),
                    400, TimeUnit.MILLISECONDS);
        }
    }

    private void sync(final boolean force) {
        if (stopped) {
            return;
        }
        if (updating) {
            pending = true;
            return;
        }
        final RoomState state = snapshot(details, lobby);
        if (!force && state.equals(saved)) {
            return;
        }
        updating = true;
        requests.execute(() -> {
            boolean success = false;
            try {
                if (!stopped) {
                    api.update(publication, state.announcement(), state.status());
                    success = true;
                }
            } catch (final IOException e) {
                // The next refresh retries with the current state
                netLog.warn(e, "Could not update listing on public lobby {}", api.url());
            }
            final boolean updated = success;
            FThreads.invokeInEdtLater(() -> {
                updating = false;
                if (updated) {
                    saved = state;
                }
                if (pending) {
                    pending = false;
                    sync(false);
                }
            });
        });
    }

    public static RoomState snapshot(final Announcement details, final ServerGameLobby lobby) {
        final int slots = lobby.getNumberOfSlots();
        int occupied = 0;
        int open = 0;
        for (int i = 0; i < slots; i++) {
            final var slot = lobby.getSlot(i);
            if (slot != null) {
                if (slot.getType() == LobbySlotType.OPEN) {
                    open++;
                } else {
                    occupied++;
                }
            }
        }
        final int players = Math.max(1, occupied);
        final int capacity = Math.max(2, occupied + open);
        final String status = lobby.isMatchActive() ? "started" : open == 0 ? "full" : "open";
        final var event = lobby.getCurrentEvent();
        final String formatName;
        if (!lobby.getData().isLimitedMode()) {
            final StringJoiner formats = new StringJoiner(" + ").add(formatName(lobby.getFormatChoice()));
            FormatChoices.VARIANTS.stream().filter(lobby::hasVariant)
                    .map(GameType::getEnglishName).forEach(formats::add);
            formatName = formats.toString();
        } else if (event == null) {
            formatName = "Limited";
        } else {
            formatName = switch (event.getFormat()) {
                case BOOSTER_DRAFT -> "Booster Draft";
                case SEALED -> "Sealed";
            };
        }
        final String hostName = lobby.getSlot(0).getName();
        final int nameLength = Math.min(120, hostName.length());
        final int nameEnd = nameLength < hostName.length() && Character.isHighSurrogate(hostName.charAt(nameLength - 1))
                ? nameLength - 1 : nameLength;
        return new RoomState(new Announcement(hostName.substring(0, nameEnd), formatName, details.language(), capacity,
                players, details.address(), details.port(), details.version(), details.description(), true), status);
    }

    private static String formatName(final Object choice) {
        if (choice instanceof GameFormat format) {
            return format.getName();
        }
        if (choice instanceof GameType type) {
            return type.getEnglishName();
        }
        return GameType.Constructed.getEnglishName();
    }
}
