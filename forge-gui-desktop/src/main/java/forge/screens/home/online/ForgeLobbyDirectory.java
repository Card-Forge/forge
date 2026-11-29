package forge.screens.home.online;

import forge.gamemodes.net.ForgeLobbyClient;
import forge.gamemodes.net.ForgeLobbyDirectoryService;
import forge.gamemodes.net.ForgeLobbyDirectoryService.RegisteredLobby;
import forge.gamemodes.net.ForgeLobbyLabels;
import forge.gamemodes.net.ForgeLobbyLabels.Language;
import forge.gamemodes.net.ForgeLobbyClient.Announcement;
import forge.gamemodes.net.ForgeLobbyClient.Room;
import forge.gamemodes.net.server.FServerManager;
import forge.gui.GuiBase;
import forge.toolbox.FComboBox;
import forge.toolbox.FLabel;
import forge.toolbox.FOptionPane;
import forge.toolbox.FTextField;
import forge.model.FModel;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.util.Localizer;

import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

final class ForgeLobbyDirectory {
    private ForgeLobbyDirectory() {}

    private static FComboBox<RegisteredLobby> lobbyChoices(final List<RegisteredLobby> lobbies, final FTextField directory) {
        final FComboBox<RegisteredLobby> choices = new FComboBox<>(lobbies);
        if (!lobbies.isEmpty() && directory.getText().isEmpty()) {
            directory.setText(lobbies.get(0).url());
        }
        choices.setSelectedItem(lobbies.stream().filter(lobby -> lobby.url().equals(directory.getText()))
                .findFirst().orElse(null));
        choices.addActionListener(event -> {
            final RegisteredLobby lobby = choices.getSelectedItem();
            if (lobby != null) {
                directory.setText(lobby.url());
            }
        });
        return choices;
    }

    private static ForgeLobbyClient chooseDirectory(final List<RegisteredLobby> lobbies) {
        final FTextField url = new FTextField.Builder().text(ForgeLobbyClient.directoryUrl()).build();
        url.setColumns(30);
        final JPanel fields = new JPanel(new GridLayout(0, 1, 0, 5));
        fields.setOpaque(false);
        if (!lobbies.isEmpty()) {
            final FComboBox<RegisteredLobby> choices = lobbyChoices(lobbies, url);
            fields.add(choices);
        }
        fields.add(url);
        while (true) {
            final FOptionPane dialog = new FOptionPane(label("lblForgeLobbyChooseRegistered"), label("lblForgeLobbyTitle"),
                    null, fields, List.of(label("lblForgeLobbyFind"), label("lblCancel")), 0);
            dialog.setVisible(true);
            final int result = dialog.getResult();
            dialog.dispose();
            if (result != 0) {
                return null;
            }
            try {
                final ForgeLobbyClient api = ForgeLobbyDirectoryService.selectDirectory(url.getText());
                if (api != null) {
                    return api;
                }
            } catch (final IllegalArgumentException e) {
                // Keep the form open with the entered address.
            }
            FOptionPane.showErrorDialog(label("lblForgeLobbyInvalidDirectoryUrl"), label("lblForgeLobbyTitle"));
        }
    }

    static void browse(final Consumer<String> join) {
        final var directory = FServerManager.getInstance().getRoomDirectory();
        final Consumer<ForgeLobbyClient> load = api -> directory.browse(api, rooms -> {
            if (rooms.isEmpty()) {
                FOptionPane.showMessageDialog(label("lblForgeLobbyEmpty"), label("lblForgeLobbyTitle"));
            } else {
                showRooms(rooms, join);
            }
        }, () -> FOptionPane.showErrorDialog(label("lblForgeLobbyListError"), label("lblForgeLobbyTitle")));
        directory.loadRegisteredLobbies(lobbies -> load.accept(chooseDirectory(lobbies)));
    }

    private static void showRooms(final List<Room> rooms, final Consumer<String> join) {
        final String[] headings = {label("lblHost"), label("lblFormat"), label("lblForgeLobbyOpenSeats"),
                label("lblStatus"), label("lblForgeLobbyDescription")};
        final DefaultTableModel model = new DefaultTableModel(headings, 0) {
            @Override
            public boolean isCellEditable(final int row, final int column) {
                return false;
            }
        };
        for (final Room room : rooms) {
            model.addRow(new Object[]{ForgeLobbyLabels.listedHost(room), ForgeLobbyLabels.roomFormat(room),
                    room.availableSlots(), ForgeLobbyLabels.status(room), room.description()});
        }
        final JTable table = new JTable(model);
        final DefaultTableCellRenderer renderer = new DefaultTableCellRenderer();
        renderer.putClientProperty("html.disable", true);
        table.setDefaultRenderer(Object.class, renderer);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setRowSelectionInterval(0, 0);
        final JScrollPane scroll = new JScrollPane(table);
        scroll.setPreferredSize(new Dimension(640, 230));
        while (true) {
            final FOptionPane picker = new FOptionPane(label("lblForgeLobbyPickRoom"), label("lblForgeLobbyTitle"),
                    null, scroll, List.of(label("lblForgeLobbyDetailsTitle"), label("lblCancel")), 0);
            picker.setVisible(true);
            final int resultIndex = picker.getResult();
            picker.dispose();
            if (resultIndex != 0 || table.getSelectedRow() < 0) {
                return;
            }
            final Room room = rooms.get(table.getSelectedRow());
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

    static void publish(final String suggestedAddress, final Runnable onPublished) {
        final var service = FServerManager.getInstance().getRoomDirectory();
        final var hosting = service.hosting();
        if (hosting == null) {
            return;
        }
        if (service.isPublishing() || service.isListed()) {
            FOptionPane.showMessageDialog(label("lblForgeLobbyAlreadyPublishing"), label("lblForgeLobbyTitle"));
            return;
        }
        service.loadRegisteredLobbies(lobbies -> {
            if (service.hosting() == hosting) {
                showPublicationForm(suggestedAddress, onPublished, service, hosting, lobbies);
            }
        });
    }

    private static void showPublicationForm(final String suggestedAddress, final Runnable onPublished,
                                            final ForgeLobbyDirectoryService service,
                                            final ForgeLobbyDirectoryService.Hosting hosting,
                                            final List<RegisteredLobby> lobbies) {
        final FTextField directory = new FTextField.Builder().text(ForgeLobbyClient.directoryUrl()).build();
        directory.setColumns(25);
        final FTextField address = new FTextField.Builder().text(suggestedAddress).build();
        address.setColumns(25);
        final FComboBox<Language> language = new FComboBox<>(Language.values());
        language.setSelectedItem(Language.forLocale(FModel.getPreferences().getPref(FPref.UI_LANGUAGE)));
        final JPanel fields = new JPanel(new GridLayout(0, 2, 8, 4));
        fields.setOpaque(false);
        if (!lobbies.isEmpty()) {
            final FComboBox<RegisteredLobby> choices = lobbyChoices(lobbies, directory);
            final FLabel lobbyLabel = new FLabel.Builder().text(label("lblForgeLobbyTitle")).build();
            lobbyLabel.setLabelFor(choices);
            fields.add(lobbyLabel);
            fields.add(choices);
        }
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

        final Announcement room = hosting.preview();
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
            if (dialog.getResult() != 0 || hosting != service.hosting()) {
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
            api = ForgeLobbyDirectoryService.selectDirectory(directory.getText());
        } catch (final IllegalArgumentException e) {
            FOptionPane.showErrorDialog(label("lblForgeLobbyInvalidDirectoryUrl"), label("lblForgeLobbyTitle"));
            return;
        } finally {
            dialog.dispose();
        }
        service.publish(hosting, api, host, (Language) language.getSelectedItem(), description.getText().trim(), () -> {
            onPublished.run();
            FOptionPane.showMessageDialog(label("lblForgeLobbyPublished"), label("lblForgeLobbyTitle"));
        }, () -> FOptionPane.showErrorDialog(label("lblForgeLobbyPublishError"), label("lblForgeLobbyTitle")));
    }

    private static String label(final String key) {
        return Localizer.getInstance().getMessage(key);
    }

}
