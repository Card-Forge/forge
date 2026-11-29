package forge.screens.home.online;

import forge.gamemodes.net.ForgeLobbyClient;
import forge.gamemodes.net.ForgeLobbyLabels;
import forge.gamemodes.net.ForgeLobbyLabels.Language;
import forge.gamemodes.net.ForgeLobbyRoomSync;
import forge.gamemodes.net.ForgeLobbyRoomSync.RoomState;
import forge.gamemodes.net.ForgeLobbyClient.Announcement;
import forge.gamemodes.net.ForgeLobbyClient.Publication;
import forge.gamemodes.net.ForgeLobbyClient.Room;
import forge.gamemodes.net.server.FServerManager;
import forge.gamemodes.net.server.ServerGameLobby;
import forge.gui.GuiBase;
import forge.toolbox.FComboBox;
import forge.toolbox.FLabel;
import forge.toolbox.FOptionPane;
import forge.toolbox.FTextField;
import forge.model.FModel;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.util.BuildInfo;
import forge.util.Localizer;
import io.netty.channel.ChannelFuture;

import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.GridLayout;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

final class ForgeLobbyDirectory {
    private static final Duration TIMEOUT = Duration.ofSeconds(8);
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private static final ScheduledExecutorService REQUESTS = Executors.newSingleThreadScheduledExecutor(task -> {
        final Thread thread = new Thread(task, "Forge Lobby directory");
        thread.setDaemon(true);
        return thread;
    });

    private static ChannelFuture publishing;
    private static boolean loading;

    private ForgeLobbyDirectory() {}

    private static ForgeLobbyClient.Response request(final URI uri, final String method, final String token,
                                                    final String body, final boolean readBody)
            throws IOException, InterruptedException {
        final var request = HttpRequest.newBuilder(uri).timeout(TIMEOUT).header("Accept", "application/json");
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        final var response = HTTP.send(request.build(), readBody
                ? HttpResponse.BodyHandlers.ofString() : HttpResponse.BodyHandlers.replacing(""));
        return new ForgeLobbyClient.Response(response.statusCode(), response.body());
    }

    private static ForgeLobbyClient chooseDirectory() {
        final String url = FOptionPane.showInputDialog(label("lblForgeLobbyDirectoryUrl"),
                label("lblForgeLobbyTitle"), FOptionPane.INFORMATION_ICON, ForgeLobbyClient.directoryUrl());
        if (url == null) {
            return null;
        }
        try {
            return ForgeLobbyClient.selectDirectory(url, ForgeLobbyDirectory::request);
        } catch (final IllegalArgumentException e) {
            FOptionPane.showErrorDialog(label("lblForgeLobbyInvalidDirectoryUrl"), label("lblForgeLobbyTitle"));
            return null;
        }
    }

    static void browse(final Consumer<String> join) {
        if (loading) {
            return;
        }
        final ForgeLobbyClient api = chooseDirectory();
        if (api == null) {
            return;
        }
        loading = true;
        REQUESTS.execute(() -> {
            try {
                final List<RoomChoice> rooms = api.listJoinable().stream()
                        .map(RoomChoice::new)
                        .toList();
                SwingUtilities.invokeLater(() -> {
                    loading = false;
                    if (rooms.isEmpty()) {
                        FOptionPane.showMessageDialog(label("lblForgeLobbyEmpty"), label("lblForgeLobbyTitle"));
                        return;
                    }
                    showRooms(rooms, join);
                });
            } catch (final IOException | InterruptedException e) {
                SwingUtilities.invokeLater(() -> {
                    loading = false;
                    FOptionPane.showErrorDialog(label("lblForgeLobbyListError"), label("lblForgeLobbyTitle"));
                });
            }
        });
    }

    private static void showRooms(final List<RoomChoice> rooms, final Consumer<String> join) {
        while (true) {
            final RoomChoice choice = FOptionPane.showInputDialog(label("lblForgeLobbyPickRoom"),
                    label("lblForgeLobbyTitle"), FOptionPane.INFORMATION_ICON, "", rooms);
            if (choice == null) {
                return;
            }
            final Room room = choice.room();
            final Locale locale = Locale.forLanguageTag(FModel.getPreferences().getPref(FPref.UI_LANGUAGE).replace('_', '-'));
            final String details = escapeHtml(ForgeLobbyLabels.roomDetails(room, locale));
            final List<String> options = room.canJoin()
                    ? List.of(label("lblForgeLobbyJoin"), label("lblCopy"), label("lblBack"))
                    : List.of(label("lblCopy"), label("lblBack"));
            final int copyOption = room.canJoin() ? 1 : 0;
            int result;
            do {
                result = FOptionPane.showOptionDialog(details, label("lblForgeLobbyDetailsTitle"), null, options, options.size() - 1);
                if (result == copyOption) {
                    GuiBase.getInterface().copyToClipboard(room.connectionAddress());
                }
            } while (result == copyOption);
            if (room.canJoin() && result == 0) {
                join.accept(room.connectionAddress());
                return;
            }
            if (result < 0) {
                return;
            }
        }
    }

    private static String escapeHtml(final String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    static void publish(final String suggestedAddress) {
        final FServerManager server = FServerManager.getInstance();
        final ChannelFuture closed = server.getServerCloseFuture();
        final ServerGameLobby lobby = server.getHostedLobby();
        if (closed == null || closed.isDone() || lobby == null) {
            return;
        }
        if (publishing == closed) {
            FOptionPane.showMessageDialog(label("lblForgeLobbyAlreadyPublishing"), label("lblForgeLobbyTitle"));
            return;
        }

        if (!(closed.channel().localAddress() instanceof InetSocketAddress listeningAddress)) {
            return;
        }

        final FTextField directory = new FTextField.Builder().text(ForgeLobbyClient.directoryUrl()).build();
        directory.setColumns(25);
        final FTextField address = new FTextField.Builder().text(suggestedAddress).build();
        address.setColumns(25);
        final FComboBox<Language> language = new FComboBox<>(Language.values());
        language.setSelectedItem(Language.forLocale(FModel.getPreferences().getPref(FPref.UI_LANGUAGE)));
        final JPanel fields = new JPanel(new GridLayout(0, 2, 8, 4));
        fields.setOpaque(false);
        final FLabel directoryLabel = new FLabel.Builder().text(label("lblForgeLobbyDirectoryField")).build();
        directoryLabel.setLabelFor(directory);
        fields.add(directoryLabel);
        fields.add(directory);
        final FLabel addressLabel = new FLabel.Builder().text(label("lblForgeLobbyPublicHost")).build();
        addressLabel.setLabelFor(address);
        fields.add(addressLabel);
        fields.add(address);
        final FLabel languageLabel = new FLabel.Builder().text(label("lblForgeLobbyLanguage")).build();
        languageLabel.setLabelFor(language);
        fields.add(languageLabel);
        fields.add(language);

        final Announcement preview = new Announcement("", "", "", 2, 1, "", listeningAddress.getPort(), "", "", true);
        final Announcement room = ForgeLobbyRoomSync.snapshot(preview, lobby).announcement();
        final String summary = escapeHtml(ForgeLobbyLabels.publication(room));
        final FTextField description = new FTextField.Builder().maxLength(ForgeLobbyLabels.MAX_DESCRIPTION_LENGTH)
                .text(ForgeLobbyLabels.defaultDescription(room)).build();
        description.setColumns(25);
        final FLabel descriptionLabel = new FLabel.Builder().text(label("lblForgeLobbyDescription")).build();
        descriptionLabel.setLabelFor(description);
        fields.add(descriptionLabel);
        fields.add(description);
        final FOptionPane dialog = new FOptionPane(summary, label("lblForgeLobbyPublish"),
                FOptionPane.INFORMATION_ICON, fields, List.of(label("lblOK"), label("lblCancel")), 1);
        final ForgeLobbyClient api;
        final String host;
        try {
            dialog.setVisible(true);
            if (dialog.getResult() != 0 || closed != server.getServerCloseFuture() || closed.isDone()) {
                return;
            }
            final String input = address.getText().trim();
            host = input.startsWith("[") && input.endsWith("]") ? input.substring(1, input.length() - 1) : input;
            if (host.isBlank()) {
                FOptionPane.showErrorDialog(label("lblForgeLobbyInvalidFields"), label("lblForgeLobbyTitle"));
                return;
            }
            if (directory.getText().isBlank()) {
                FOptionPane.showErrorDialog(label("lblForgeLobbyInvalidDirectoryUrl"), label("lblForgeLobbyTitle"));
                return;
            }
            api = ForgeLobbyClient.selectDirectory(directory.getText(), ForgeLobbyDirectory::request);
        } catch (final IllegalArgumentException e) {
            FOptionPane.showErrorDialog(label("lblForgeLobbyInvalidDirectoryUrl"), label("lblForgeLobbyTitle"));
            return;
        } finally {
            dialog.dispose();
        }
        final Announcement details = new Announcement("", "", ((Language) language.getSelectedItem()).apiValue(),
                2, 1, host, listeningAddress.getPort(), BuildInfo.getVersionString(), description.getText().trim(), true);
        final RoomState initial = ForgeLobbyRoomSync.snapshot(details, lobby);
        publishing = closed;
        REQUESTS.execute(() -> {
            try {
                if (closed.isDone()) {
                    return;
                }
                final Publication publication = api.publish(initial.announcement());
                SwingUtilities.invokeLater(() -> track(api, closed, lobby, publication, initial));
            } catch (final IOException | InterruptedException e) {
                SwingUtilities.invokeLater(() -> {
                    if (publishing == closed) {
                        publishing = null;
                    }
                    FOptionPane.showErrorDialog(label("lblForgeLobbyPublishError"), label("lblForgeLobbyTitle"));
                });
            }
        });
    }

    private static void track(final ForgeLobbyClient api, final ChannelFuture closed, final ServerGameLobby lobby,
                              final Publication publication, final RoomState initial) {
        new ForgeLobbyRoomSync(api, REQUESTS, closed, lobby, publication, initial).start(() -> {
            if (publishing == closed) {
                publishing = null;
            }
        });
        if (!closed.isDone()) {
            FOptionPane.showMessageDialog(label("lblForgeLobbyPublished"), label("lblForgeLobbyTitle"));
        }
    }

    private static String label(final String key) {
        return Localizer.getInstance().getMessage(key);
    }

    private record RoomChoice(Room room) {
        @Override
        public String toString() {
            final String summary = ForgeLobbyLabels.room(room);
            return room.description() == null || room.description().isBlank()
                    ? summary : summary + " — " + room.description().replaceAll("\\s+", " ");
        }
    }
}
