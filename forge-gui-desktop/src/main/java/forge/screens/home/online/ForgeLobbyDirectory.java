package forge.screens.home.online;

import forge.gamemodes.net.ForgeLobbyClient;
import forge.gamemodes.net.ForgeLobbyClient.Announcement;
import forge.gamemodes.net.ForgeLobbyClient.Room;
import forge.gamemodes.net.ForgeLobbyDirectoryService;
import forge.gamemodes.net.ForgeLobbyDirectoryService.RegisteredLobby;
import forge.gamemodes.net.ForgeLobbyLabels;
import forge.gamemodes.net.ForgeLobbyLabels.Language;
import forge.gamemodes.net.server.FServerManager;
import forge.gui.GuiBase;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.toolbox.FButton;
import forge.toolbox.FComboBox;
import forge.toolbox.FLabel;
import forge.toolbox.FOptionPane;
import forge.toolbox.FScrollPane;
import forge.toolbox.FSkin;
import forge.toolbox.FSkin.SkinColor;
import forge.toolbox.FSkin.SkinnedTable;
import forge.toolbox.FSkin.SkinnedTableHeader;
import forge.toolbox.FTextField;
import forge.util.Localizer;
import net.miginfocom.swing.MigLayout;

import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.border.Border;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.JTableHeader;
import javax.swing.table.TableColumnModel;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

final class ForgeLobbyDirectory {
    private static final int FIELD_HEIGHT = 30;
    private static final int BODY = 13;
    private static final int SMALL = 11;
    private static final int BUTTON_HEIGHT = 32;
    private static final SkinColor TEXT = FSkin.getColor(FSkin.Colors.CLR_TEXT);
    private static final SkinColor MUTED = TEXT.alphaColor(150);
    private static final SkinColor ROW = FSkin.getColor(FSkin.Colors.CLR_ZEBRA);
    private static final SkinColor ALT_ROW = ROW.getContrastColor(-20);
    private static final SkinColor HEADER = ROW.getContrastColor(-10);
    private static final SkinColor GRID = ROW.getContrastColor(20);
    private static final SkinColor SELECTED = FSkin.getColor(FSkin.Colors.CLR_ACTIVE);
    private static final Color PUBLIC = new Color(255, 239, 92);

    private ForgeLobbyDirectory() {}

    static void showJoinDialog(final Consumer<String> join) {
        final var service = FServerManager.getInstance().getRoomDirectory();
        service.loadRegisteredLobbies(lobbies -> new JoinDialog(service, lobbies, join).show());
    }

    static void publish(final String suggestedAddress, final Runnable onChanged) {
        final var service = FServerManager.getInstance().getRoomDirectory();
        final var hosting = service.hosting();
        if (hosting == null) {
            return;
        }
        if (service.isPublishing()) {
            FOptionPane.showMessageDialog(label("lblForgeLobbyAlreadyPublishing"), label("lblForgeLobbyTitle"));
            return;
        }
        service.loadRegisteredLobbies(lobbies -> {
            if (service.hosting() == hosting) {
                showPublicationForm(suggestedAddress, onChanged, service, hosting, lobbies);
            }
        });
    }

    private static final class JoinDialog {
        private final ForgeLobbyDirectoryService service;
        private final Consumer<String> join;
        private final List<Room> rooms = new ArrayList<>();
        private final RoomTableModel model = new RoomTableModel(rooms);
        private final SkinnedTable table = new SkinnedTable() {
            @Override
            protected JTableHeader createDefaultTableHeader() {
                return roomHeader(columnModel);
            }
        };
        private final FTextField server = field(new FTextField.Builder().ghostText(label("lblForgeLobbyServerHint")).build());
        private final FComboBox<RegisteredLobby> lobby;
        private final FLabel host = strong(" ");
        private final FLabel facts = small(" ");
        private final FLabel description = body(" ");
        private final FLabel address = body(" ");
        private final FLabel version = small(" ");
        private final FButton copy = button(label("lblCopy"));
        private final FOptionPane dialog;
        private String directAddress;

        private JoinDialog(final ForgeLobbyDirectoryService service, final List<RegisteredLobby> lobbies,
                           final Consumer<String> join) {
            this.service = service;
            this.join = join;
            lobby = lobbyCombo(lobbies, this::refresh);
            styleRoomTable(table, model);
            table.getSelectionModel().addListSelectionListener(e -> showSelection());
            copy.addActionListener(e -> {
                final Room room = selectedRoom();
                if (room != null) {
                    GuiBase.getInterface().copyToClipboard(room.connectionAddress());
                }
            });
            server.addActionListener(e -> connect());

            final FButton connect = button(label("lblForgeLobbyConnect"));
            connect.addActionListener(e -> connect());
            final FButton refresh = button(label("lblRefresh"));
            refresh.addActionListener(e -> refresh());

            final JPanel details = new JPanel(new MigLayout("insets 10 12 10 12, gap 6 2, fillx", "[grow,fill][right]"));
            details.setOpaque(false);
            details.setBorder(BorderFactory.createLineBorder(GRID.getColor()));
            details.add(host, "split 2, gapright 10");
            details.add(facts, "growx, wmin 0");
            details.add(small(label("lblAddress")), "wrap");
            details.add(description, "growx, wmin 0");
            details.add(address, "split 2");
            details.add(copy, "w 90!, h " + BUTTON_HEIGHT + "!, wrap");
            details.add(version, "span 2");

            final JPanel panel = new JPanel(new MigLayout("insets 0, gap 12 10, fillx", "[130!][grow,fill][]"));
            panel.setOpaque(false);
            panel.add(body(label("lblForgeLobbyServerAddress")));
            panel.add(server, "h " + FIELD_HEIGHT + "!");
            panel.add(connect, "w 120!, h " + BUTTON_HEIGHT + "!, wrap");
            final FLabel or = small(label("lblForgeLobbyOr"));
            or.setHorizontalAlignment(SwingConstants.CENTER);
            panel.add(or, "span 3, growx, gaptop 4, gapbottom 4, wrap");
            panel.add(body(label("lblForgeLobbyTitle")));
            panel.add(lobby, "h " + FIELD_HEIGHT + "!");
            panel.add(refresh, "w 120!, h " + BUTTON_HEIGHT + "!, wrap");
            panel.add(new FScrollPane(table, true), "span 3, w 780!, h 230!, wrap");
            panel.add(details, "span 3, growx");
            dialog = new FOptionPane(null, label("lblJoinGame"), null, panel,
                    List.of(label("lblCancel"), label("lblForgeLobbyJoin")), 1);
            showSelection();
        }

        private void show() {
            if (!lobby.getText().isBlank()) {
                refresh();
            }
            dialog.setVisible(true);
            dialog.dispose();
            final Room room = selectedRoom();
            if (directAddress != null) {
                join.accept(directAddress);
            } else if (dialog.getResult() == 1 && room != null && room.canJoin()) {
                join.accept(room.connectionAddress());
            }
        }

        private void connect() {
            final String url = server.getText().trim();
            if (!url.isEmpty()) {
                directAddress = url;
                dialog.setResult(0);
            }
        }

        private void refresh() {
            final ForgeLobbyClient api;
            try {
                api = ForgeLobbyDirectoryService.selectDirectory(lobby.getText());
            } catch (final IllegalArgumentException e) {
                showRooms(List.of(), label("lblForgeLobbyInvalidDirectoryUrl"));
                return;
            }
            if (api == null) {
                showRooms(List.of(), label("lblForgeLobbyChooseUrl"));
                return;
            }
            showRooms(List.of(), label("lblForgeLobbyLoading"));
            service.browse(api, result -> showRooms(result, label("lblForgeLobbyEmpty")),
                    () -> showRooms(List.of(), label("lblForgeLobbyListError")));
        }

        private void showRooms(final List<Room> result, final String emptyMessage) {
            rooms.clear();
            rooms.addAll(result);
            model.fireTableDataChanged();
            if (rooms.isEmpty()) {
                showMessage(emptyMessage);
            } else {
                table.setRowSelectionInterval(0, 0);
            }
        }

        private Room selectedRoom() {
            final int row = table.getSelectedRow();
            return row < 0 || row >= rooms.size() ? null : rooms.get(row);
        }

        private void showSelection() {
            final Room room = selectedRoom();
            if (room == null) {
                if (!rooms.isEmpty()) {
                    showMessage("");
                }
                return;
            }
            setText(host, ForgeLobbyLabels.listedHost(room));
            final List<String> parts = new ArrayList<>();
            parts.add(ForgeLobbyLabels.roomFormat(room));
            if (room.players() != null && room.capacity() != null) {
                parts.add(label("lblForgeLobbySeatsTaken", room.players(), room.capacity()));
            }
            parts.add(ForgeLobbyLabels.language(room.language()));
            setText(facts, String.join(" · ", parts));
            setText(version, room.version() == null || room.version().isBlank() ? "" : label("lblForgeLobbyVersion", room.version()));
            setText(description, room.description() == null ? "" : room.description());
            setText(address, room.connectionAddress());
            copy.setVisible(true);
            if (dialog != null) {
                dialog.setButtonEnabled(1, room.canJoin());
            }
        }

        private void showMessage(final String message) {
            setText(host, "");
            setText(facts, "");
            setText(description, message);
            setText(address, "");
            setText(version, "");
            copy.setVisible(false);
            if (dialog != null) {
                dialog.setButtonEnabled(1, false);
            }
        }
    }

    private static final class RoomTableModel extends AbstractTableModel {
        private static final String[] COLUMNS = {"lblForgeLobbyDescription", "lblHost", "lblFormat",
                "lblForgeLobbyLanguage", "lblForgeLobbySeats"};
        private final List<Room> rooms;

        private RoomTableModel(final List<Room> rooms) {
            this.rooms = rooms;
        }

        @Override
        public int getRowCount() {
            return rooms.size();
        }

        @Override
        public int getColumnCount() {
            return COLUMNS.length;
        }

        @Override
        public String getColumnName(final int column) {
            return label(COLUMNS[column]);
        }

        @Override
        public Object getValueAt(final int row, final int column) {
            final Room room = rooms.get(row);
            return switch (column) {
                case 0 -> room.description();
                case 1 -> ForgeLobbyLabels.listedHost(room);
                case 2 -> ForgeLobbyLabels.roomFormat(room);
                case 3 -> ForgeLobbyLabels.language(room.language());
                default -> seats(room);
            };
        }

        private static String seats(final Room room) {
            if (!"open".equals(room.status())) {
                return ForgeLobbyLabels.status(room);
            }
            if (room.players() != null && room.capacity() != null) {
                return label("lblForgeLobbySeatsValue", room.players(), room.capacity());
            }
            return label("lblForgeLobbyAvailable", room.availableSlots());
        }

        private boolean canJoin(final int row) {
            return rooms.get(row).canJoin();
        }
    }

    private static void styleRoomTable(final SkinnedTable table, final RoomTableModel model) {
        table.setModel(model);
        table.setBackground(ROW);
        table.setForeground(TEXT);
        table.setSelectionBackground(SELECTED);
        table.setSelectionForeground(TEXT);
        table.setGridColor(GRID);
        table.setFont(FSkin.getFont());
        table.setRowHeight(22);
        table.setShowHorizontalLines(false);
        table.setFillsViewportHeight(true);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setBorder((Border) null);
        table.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(final JTable t, final Object value, final boolean isSelected,
                                                           final boolean hasFocus, final int row, final int column) {
                final JLabel cell = (JLabel) super.getTableCellRendererComponent(t, value, isSelected, false, row, column);
                cell.putClientProperty("html.disable", true);
                cell.setBorder(new EmptyBorder(0, 6, 0, 6));
                cell.setBackground(isSelected ? SELECTED.getColor() : (row % 2 == 0 ? ROW : ALT_ROW).getColor());
                cell.setForeground(model.canJoin(row) ? TEXT.getColor() : MUTED.getColor());
                return cell;
            }
        });
        final int[] widths = {270, 150, 170, 90, 100};
        for (int i = 0; i < widths.length; i++) {
            table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        }
    }

    private static JTableHeader roomHeader(final TableColumnModel columns) {
        final SkinnedTableHeader header = new SkinnedTableHeader(columns);
        header.setBorder((Border) null);
        header.setBackground(HEADER);
        header.setForeground(TEXT);
        header.setReorderingAllowed(false);
        final var border = new FSkin.CompoundSkinBorder(new FSkin.MatteSkinBorder(0, 0, 1, 1, GRID), new EmptyBorder(0, 6, 0, 0));
        final DefaultTableCellRenderer base = (DefaultTableCellRenderer) header.getDefaultRenderer();
        header.setDefaultRenderer(new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(final JTable t, final Object value, final boolean isSelected,
                                                           final boolean hasFocus, final int row, final int column) {
                final JLabel cell = (JLabel) base.getTableCellRendererComponent(t, value, isSelected, hasFocus, row, column);
                cell.setHorizontalAlignment(SwingConstants.LEFT);
                FSkin.setTempBorder(cell, border);
                return cell;
            }
        });
        return header;
    }

    private static FComboBox<RegisteredLobby> lobbyCombo(final List<RegisteredLobby> lobbies, final Runnable picked) {
        final FComboBox<RegisteredLobby> combo = new FComboBox<>(lobbies);
        combo.setEditable(true);
        combo.setSkinFont(FSkin.getFont(BODY));
        final String saved = ForgeLobbyClient.directoryUrl();
        combo.setText(saved.isEmpty() && !lobbies.isEmpty() ? lobbies.get(0).url() : saved);
        combo.addActionListener(e -> {
            if (combo.getModel().getSelectedItem() instanceof RegisteredLobby chosen) {
                // The list shows names; the field holds the chosen lobby's URL
                SwingUtilities.invokeLater(() -> {
                    combo.setText(chosen.url());
                    if (picked != null) {
                        picked.run();
                    }
                });
            } else if ("comboBoxEdited".equals(e.getActionCommand()) && picked != null) {
                picked.run();
            }
        });
        return combo;
    }

    private static void showPublicationForm(final String suggestedAddress, final Runnable onChanged,
                                            final ForgeLobbyDirectoryService service,
                                            final ForgeLobbyDirectoryService.Hosting hosting,
                                            final List<RegisteredLobby> lobbies) {
        final Announcement listed = service.listedDetails();
        final Announcement room = hosting.preview();
        final FComboBox<RegisteredLobby> directory = lobbyCombo(lobbies, null);
        final FTextField address = field(new FTextField.Builder().text(listed == null ? suggestedAddress : listed.address()).build());
        final FComboBox<Language> language = new FComboBox<>(Language.values());
        language.setSkinFont(FSkin.getFont(BODY));
        language.setSelectedItem(listed == null ? Language.forLocale(FModel.getPreferences().getPref(FPref.UI_LANGUAGE))
                : Language.forCode(listed.language()));
        final FTextField description = field(new FTextField.Builder().maxLength(ForgeLobbyLabels.MAX_DESCRIPTION_LENGTH)
                .text(listed == null ? ForgeLobbyLabels.defaultDescription(room) : listed.description()).build());
        final FLabel count = small("");
        count.setHorizontalAlignment(SwingConstants.RIGHT);
        final Runnable updateCount = () -> count.setText(label("lblForgeLobbyCharCount",
                description.getText().length(), ForgeLobbyLabels.MAX_DESCRIPTION_LENGTH));
        updateCount.run();
        description.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(final DocumentEvent e) { updateCount.run(); }
            @Override public void removeUpdate(final DocumentEvent e) { updateCount.run(); }
            @Override public void changedUpdate(final DocumentEvent e) { updateCount.run(); }
        });

        final JPanel panel = new JPanel(new MigLayout("insets 0, gap 16 10, fillx", "[150!][grow,fill]"));
        panel.setOpaque(false);
        if (listed != null) {
            final FLabel banner = body(label("lblForgeLobbyListedOn", ForgeLobbyClient.directoryUrl()));
            banner.setForeground(PUBLIC);
            panel.add(banner, "span 2, growx, wmin 0, wrap 2");
            panel.add(small(label("lblForgeLobbyListedFollows")), "span 2, growx, wmin 0, wrap");
        }
        panel.add(summary(room), "span 2, growx, wrap, gapbottom 6");
        if (listed == null) {
            panel.add(body(label("lblLobby")), "aligny top, gaptop 5");
            panel.add(directory, "h " + FIELD_HEIGHT + "!, wrap 2");
            panel.add(small(label("lblForgeLobbyLobbyHint")), "skip 1, wrap");
        }
        panel.add(body(label("lblForgeLobbyYourAddress")));
        panel.add(address, "split 2, w 260!, h " + FIELD_HEIGHT + "!");
        panel.add(small(label("lblForgeLobbyPortValue", room.port())), "wrap");
        panel.add(body(label("lblForgeLobbyLanguage")));
        panel.add(language, "w 260!, h " + FIELD_HEIGHT + "!, growx 0, wrap");
        panel.add(body(label("lblForgeLobbyDescription")));
        panel.add(description, "h " + FIELD_HEIGHT + "!, wrap 2");
        panel.add(count, "skip 1, alignx right, wrap");
        panel.add(small(label("lblForgeLobbyConsentShort")), "span 2, gaptop 8");

        final List<String> options = listed == null
                ? List.of(label("lblCancel"), label("lblForgeLobbyPublishShort"))
                : List.of(label("lblForgeLobbyRemove"), label("lblCancel"), label("lblForgeLobbyUpdate"));
        final int submit = options.size() - 1;
        final FOptionPane dialog = new FOptionPane(null,
                label(listed == null ? "lblForgeLobbyPublish" : "lblForgeLobbyPublicGame"), null, panel, options, submit);
        dialog.setVisible(true);
        dialog.dispose();
        if (hosting != service.hosting()) {
            return;
        }
        if (listed != null && dialog.getResult() == 0) {
            service.unpublish();
            onChanged.run();
            return;
        }
        if (dialog.getResult() != submit) {
            return;
        }
        final String input = address.getText().trim();
        final String host = input.startsWith("[") && input.endsWith("]") ? input.substring(1, input.length() - 1) : input;
        if (host.isBlank()) {
            FOptionPane.showErrorDialog(label("lblForgeLobbyInvalidFields"), label("lblForgeLobbyTitle"));
            return;
        }
        final ForgeLobbyClient api;
        try {
            api = ForgeLobbyDirectoryService.selectDirectory(listed == null ? directory.getText() : ForgeLobbyClient.directoryUrl());
        } catch (final IllegalArgumentException e) {
            FOptionPane.showErrorDialog(label("lblForgeLobbyInvalidDirectoryUrl"), label("lblForgeLobbyTitle"));
            return;
        }
        if (api == null) {
            FOptionPane.showErrorDialog(label("lblForgeLobbyInvalidDirectoryUrl"), label("lblForgeLobbyTitle"));
            return;
        }
        if (listed != null) {
            service.unpublish();
        }
        service.publish(hosting, api, host, (Language) language.getSelectedItem(), description.getText().trim(), () -> {
            onChanged.run();
            FOptionPane.showMessageDialog(label("lblForgeLobbyPublished"), label("lblForgeLobbyTitle"));
        }, () -> {
            onChanged.run();
            FOptionPane.showErrorDialog(label("lblForgeLobbyPublishError"), label("lblForgeLobbyTitle"));
        });
    }

    private static JPanel summary(final Announcement room) {
        final JPanel strip = new JPanel(new MigLayout("insets 8 12 8 12, gap 24", "[grow][grow][grow][grow]"));
        strip.setOpaque(false);
        strip.setBorder(BorderFactory.createLineBorder(GRID.getColor()));
        final String[][] cells = {
                {label("lblHost"), room.name()},
                {label("lblFormat"), room.format()},
                {label("lblPlayers"), label("lblForgeLobbySeatsValue", room.players(), room.capacity())},
                {label("lblForgeLobbyPort"), String.valueOf(room.port())}};
        for (final String[] cell : cells) {
            final JPanel item = new JPanel(new MigLayout("insets 0, gap 0, wrap 1"));
            item.setOpaque(false);
            item.add(small(cell[0]));
            item.add(strong(cell[1]));
            strip.add(item);
        }
        return strip;
    }

    private static FButton button(final String text) {
        return new FButton(text);
    }

    private static void setText(final FLabel label, final String text) {
        label.setText(text.isEmpty() ? " " : text);
    }

    private static FTextField field(final FTextField field) {
        field.setFont(FSkin.getFont(BODY));
        return field;
    }

    private static FLabel body(final String text) {
        return text(text, BODY, Font.PLAIN);
    }

    private static FLabel strong(final String text) {
        return text(text, BODY, Font.BOLD);
    }

    private static FLabel small(final String text) {
        final FLabel label = text(text, SMALL, Font.PLAIN);
        label.setForeground(MUTED);
        return label;
    }

    private static FLabel text(final String text, final int size, final int style) {
        final FLabel label = new FLabel.Builder().text(text).fontSize(size).fontStyle(style)
                .fontAlign(SwingConstants.LEFT).build();
        label.putClientProperty("html.disable", true);
        return label;
    }

    private static String label(final String key, final Object... arguments) {
        return Localizer.getInstance().getMessage(key, arguments);
    }
}
