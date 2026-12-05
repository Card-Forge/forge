package forge.screens.home.online;

import forge.gamemodes.net.PublicLobbyClient.Announcement;
import forge.gamemodes.net.PublicLobbyClient.Room;
import forge.gamemodes.net.PublicLobbyClient;
import forge.gamemodes.net.PublicLobbyLabels.Language;
import forge.gamemodes.net.PublicLobbyLabels;
import forge.gamemodes.net.PublicLobbyService.SavedLobby;
import forge.gamemodes.net.PublicLobbyService;
import forge.gamemodes.net.server.FServerManager;
import forge.gui.GuiBase;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.localinstance.skin.FSkinProp;
import forge.model.FModel;
import forge.toolbox.FButton;
import forge.toolbox.FComboBox;
import forge.toolbox.FLabel;
import forge.toolbox.FOptionPane;
import forge.toolbox.FScrollPane;
import forge.toolbox.FSkin.SkinColor;
import forge.toolbox.FSkin.SkinnedTable;
import forge.toolbox.FSkin.SkinnedTableHeader;
import forge.toolbox.FSkin;
import forge.toolbox.FTextField;
import forge.util.Localizer;
import net.miginfocom.swing.MigLayout;

import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.border.Border;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import javax.swing.plaf.basic.ComboPopup;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.JTableHeader;
import javax.swing.table.TableColumnModel;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Rectangle;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

final class PublicLobbyDialogs {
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
    static final Color PUBLIC = new Color(255, 239, 92);

    private PublicLobbyDialogs() {}

    static void showJoinDialog(final Consumer<String> join) {
        new JoinDialog(join).show();
    }

    static void publish(final String suggestedAddress, final Runnable onChanged) {
        final var service = FServerManager.getInstance().getPublicLobby();
        final var hosting = service.hosting();
        if (hosting == null) {
            FOptionPane.showErrorDialog(label("lblForgeLobbyHostRequired"), label("lblForgeLobbyTitle"));
            return;
        }
        if (service.isPublishing()) {
            FOptionPane.showMessageDialog(label("lblForgeLobbyAlreadyPublishing"), label("lblForgeLobbyTitle"));
            return;
        }
        showPublicationForm(suggestedAddress, onChanged, service, hosting);
    }

    private static final class JoinDialog {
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
        private final LobbyCombo lobby = new LobbyCombo(this::refresh);
        private final FLabel host = strong(" ");
        private final FLabel facts = small(" ");
        private final FLabel description = body(" ");
        private final FLabel address = body(" ");
        private final FLabel version = small(" ");
        private final FButton copy = new FButton(label("lblCopy"));
        private final FOptionPane dialog;
        private String directAddress;

        private JoinDialog(final Consumer<String> join) {
            this.join = join;
            styleRoomTable(table, model);
            table.getSelectionModel().addListSelectionListener(e -> showSelection());
            copy.addActionListener(e -> {
                final Room room = selectedRoom();
                if (room != null) {
                    GuiBase.getInterface().copyToClipboard(room.connectionAddress());
                }
            });
            server.addActionListener(e -> connect());

            final FButton connect = new FButton(label("lblForgeLobbyConnect"));
            connect.addActionListener(e -> connect());
            final FButton refresh = new FButton(label("lblRefresh"));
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
            panel.add(lobby.combo, "h " + FIELD_HEIGHT + "!");
            panel.add(refresh, "w 120!, h " + BUTTON_HEIGHT + "!, wrap");
            panel.add(new FScrollPane(table, true), "span 3, w 780!, h 230!, wrap");
            panel.add(details, "span 3, growx");
            dialog = new FOptionPane(null, label("lblJoinGame"), null, panel,
                    List.of(label("lblCancel"), label("lblForgeLobbyJoin")), 1);
            showSelection();
        }

        private void show() {
            refresh();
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
            final PublicLobbyClient api;
            try {
                api = PublicLobbyClient.selectLobby(lobby.text());
            } catch (final IllegalArgumentException e) {
                showRooms(List.of(), label("lblForgeLobbyInvalidDirectoryUrl"));
                return;
            }
            if (api == null) {
                showRooms(List.of(), label("lblForgeLobbyChooseLobby"));
                return;
            }
            showRooms(List.of(), label("lblForgeLobbyLoading"));
            final String requested = lobby.text();
            api.browse(result -> {
                if (requested.equals(lobby.text())) {
                    showRooms(result, label("lblForgeLobbyEmpty"));
                }
            }, () -> {
                if (requested.equals(lobby.text())) {
                    showRooms(List.of(), label("lblForgeLobbyListError"));
                }
            });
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
            setText(host, PublicLobbyLabels.listedHost(room));
            setText(facts, PublicLobbyLabels.facts(room));
            setText(version, room.version() == null || room.version().isBlank() ? "" : label("lblForgeLobbyVersion", room.version()));
            setText(description, room.description() == null ? "" : room.description());
            setText(address, room.connectionAddress());
            copy.setVisible(true);
            dialog.setButtonEnabled(1, room.canJoin());
        }

        private void showMessage(final String message) {
            setText(host, "");
            setText(facts, "");
            setText(description, message);
            setText(address, "");
            setText(version, "");
            copy.setVisible(false);
            dialog.setButtonEnabled(1, false);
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
                case 1 -> PublicLobbyLabels.listedHost(room);
                case 2 -> PublicLobbyLabels.roomFormat(room);
                case 3 -> PublicLobbyLabels.language(room.language());
                default -> PublicLobbyLabels.seats(room);
            };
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

    /** The saved lobbies, each with edit and remove, then Add new. */
    private static final class LobbyCombo {
        private static final int ICON_WIDTH = 24;
        private final SavedLobby addNew = new SavedLobby(label("lblForgeLobbyAddNew"), "");
        private final FComboBox<SavedLobby> combo = new FComboBox<>();
        private final Runnable picked;
        private boolean rebuilding;
        private Runnable pendingAction;
        private int pressedIndex = -1;
        private SavedLobby current;

        private LobbyCombo(final Runnable picked) {
            this.picked = picked;
            combo.setSkinFont(FSkin.getFont(BODY));
            // Arrow keys move through the list without choosing; Enter or a click chooses
            combo.putClientProperty("JComboBox.isTableCellEditor", Boolean.TRUE);
            final ListCellRenderer<? super SavedLobby> base = combo.getRenderer();
            combo.setRenderer((list, value, index, isSelected, hasFocus) -> {
                final JLabel text = (JLabel) base.getListCellRendererComponent(list, value, index, isSelected, hasFocus);
                text.putClientProperty("html.disable", true);
                if (value == null || value == addNew) {
                    return text;
                }
                text.setText(value.name() + " - " + value.url());
                if (index < 0) {
                    return text;
                }
                final JPanel row = new JPanel(new BorderLayout());
                row.setOpaque(true);
                row.setBackground(text.getBackground());
                text.setOpaque(false);
                row.add(text, BorderLayout.CENTER);
                row.add(new JLabel(new RowIcons()), BorderLayout.EAST);
                return row;
            });
            if (combo.getUI().getAccessibleChild(combo, 0) instanceof ComboPopup popup) {
                popup.getList().addMouseListener(new MouseAdapter() {
                    @Override
                    public void mousePressed(final MouseEvent e) {
                        final JList<?> list = popup.getList();
                        final int index = list.locationToIndex(e.getPoint());
                        pressedIndex = index;
                        final Rectangle cell = index < 0 ? null : list.getCellBounds(index, index);
                        if (cell == null || !(list.getModel().getElementAt(index) instanceof SavedLobby lobby) || lobby == addNew) {
                            return;
                        }
                        final int fromRight = cell.x + cell.width - e.getX();
                        if (fromRight <= ICON_WIDTH) {
                            pendingAction = () -> remove(lobby);
                        } else if (fromRight <= 2 * ICON_WIDTH) {
                            pendingAction = () -> edit(lobby);
                        }
                    }

                    @Override
                    public void mouseReleased(final MouseEvent e) {
                        if (popup.getList().locationToIndex(e.getPoint()) != pressedIndex) {
                            pendingAction = null;
                        }
                    }
                });
            }
            combo.addPopupMenuListener(new PopupMenuListener() {
                @Override
                public void popupMenuWillBecomeVisible(final PopupMenuEvent e) {
                    pendingAction = null;
                }

                @Override
                public void popupMenuWillBecomeInvisible(final PopupMenuEvent e) {
                }

                @Override
                public void popupMenuCanceled(final PopupMenuEvent e) {
                }
            });
            combo.addActionListener(e -> {
                if (rebuilding) {
                    return;
                }
                final Runnable action = pendingAction;
                pendingAction = null;
                final SavedLobby selected = combo.getSelectedItem();
                if (action != null || selected == addNew) {
                    // An icon or Add new was clicked: keep the current lobby and act instead of choosing
                    SwingUtilities.invokeLater(() -> {
                        select(current);
                        if (action != null) {
                            action.run();
                        } else {
                            add();
                        }
                    });
                } else if (selected != null && !selected.equals(current)) {
                    current = selected;
                    picked.run();
                }
            });
            current = PublicLobbyService.savedLobbyFor(PublicLobbyClient.lobbyUrl());
            reload();
        }

        private String text() {
            return current == null ? "" : current.url();
        }

        private void select(final SavedLobby lobby) {
            rebuilding = true;
            current = lobby;
            if (lobby == null) {
                combo.setSelectedIndex(-1);
            } else {
                combo.setSelectedItem(lobby);
            }
            rebuilding = false;
        }

        private void reload() {
            final List<SavedLobby> saved = PublicLobbyService.savedLobbies();
            rebuilding = true;
            combo.removeAllItems();
            for (final SavedLobby lobby : saved) {
                combo.addItem(lobby);
            }
            combo.addItem(addNew);
            rebuilding = false;
            select(saved.contains(current) ? current : null);
        }

        private void add() {
            final SavedLobby added = promptLobby(null);
            if (added != null) {
                replace(null, added);
                choose(added);
            }
        }

        private void edit(final SavedLobby lobby) {
            final SavedLobby edited = promptLobby(lobby);
            if (edited != null) {
                // Editing can also drop another entry with the same URL, which may be the chosen one
                final boolean affectsCurrent = lobby.equals(current) || current != null && current.url().equals(edited.url());
                replace(lobby, edited);
                if (affectsCurrent) {
                    choose(edited);
                }
            }
        }

        private void remove(final SavedLobby lobby) {
            final boolean wasCurrent = lobby.equals(current);
            replace(lobby, null);
            if (wasCurrent) {
                picked.run();
            }
        }

        private void choose(final SavedLobby lobby) {
            select(lobby);
            picked.run();
        }

        private void replace(final SavedLobby old, final SavedLobby replacement) {
            PublicLobbyService.replaceSavedLobby(old, replacement);
            reload();
        }
    }

    /** The deck manager's edit and delete icons, drawn at the right edge of each saved lobby row. */
    private static final class RowIcons implements Icon {
        private static final int SIZE = 20;
        private static final FSkin.SkinIcon EDIT = FSkin.getIcon(FSkinProp.ICO_EDIT);
        private static final FSkin.SkinIcon DELETE = FSkin.getIcon(FSkinProp.ICO_DELETE);

        @Override
        public void paintIcon(final Component c, final Graphics g, final int x, final int y) {
            final int inset = (LobbyCombo.ICON_WIDTH - SIZE) / 2;
            FSkin.drawImage(g, EDIT, x + inset, y, SIZE, SIZE);
            FSkin.drawImage(g, DELETE, x + LobbyCombo.ICON_WIDTH + inset, y, SIZE, SIZE);
        }

        @Override
        public int getIconWidth() {
            return 2 * LobbyCombo.ICON_WIDTH;
        }

        @Override
        public int getIconHeight() {
            return SIZE;
        }
    }

    private static SavedLobby promptLobby(final SavedLobby current) {
        final FTextField name = field(new FTextField.Builder().text(current == null ? "" : current.name()).build());
        final FTextField url = field(new FTextField.Builder().text(current == null ? "https://" : current.url()).build());
        final JPanel panel = new JPanel(new MigLayout("insets 0, gap 12 10", "[80!][320!]"));
        panel.setOpaque(false);
        panel.add(body(label("lblName")));
        panel.add(name, "w 320!, h " + FIELD_HEIGHT + "!, wrap");
        panel.add(body(label("lblForgeLobbyUrl")));
        panel.add(url, "w 320!, h " + FIELD_HEIGHT + "!");
        while (true) {
            final FOptionPane dialog = new FOptionPane(null,
                    label(current == null ? "lblForgeLobbyAddTitle" : "lblForgeLobbyEditTitle"), null, panel,
                    List.of(label("lblCancel"), label("lblSave")), 1);
            dialog.setVisible(true);
            dialog.dispose();
            if (dialog.getResult() != 1) {
                return null;
            }
            if (name.getText().isBlank()) {
                FOptionPane.showErrorDialog(label("lblForgeLobbyNameRequired"), label("lblForgeLobbyTitle"));
            } else if (!PublicLobbyService.isLobbyUrl(url.getText())) {
                FOptionPane.showErrorDialog(label("lblForgeLobbyInvalidDirectoryUrl"), label("lblForgeLobbyTitle"));
            } else {
                return new SavedLobby(name.getText().trim(), url.getText().trim());
            }
        }
    }

    private static void showPublicationForm(final String suggestedAddress, final Runnable onChanged,
                                            final PublicLobbyService service,
                                            final PublicLobbyService.Hosting hosting) {
        final Announcement listed = service.listedDetails();
        final Announcement room = hosting.preview();
        final LobbyCombo lobbyChoice = new LobbyCombo(() -> { });
        final FTextField address = field(new FTextField.Builder().text(listed == null ? suggestedAddress : listed.address()).build());
        final FComboBox<Language> language = new FComboBox<>(Language.values());
        language.setSkinFont(FSkin.getFont(BODY));
        language.setSelectedItem(listed == null ? Language.forLocale(FModel.getPreferences().getPref(FPref.UI_LANGUAGE))
                : Language.forCode(listed.language()));
        final FTextField description = field(new FTextField.Builder().maxLength(PublicLobbyLabels.MAX_DESCRIPTION_LENGTH)
                .text(listed == null ? PublicLobbyLabels.defaultDescription(room) : listed.description()).build());
        final FLabel count = small("");
        count.setHorizontalAlignment(SwingConstants.RIGHT);
        final Runnable updateCount = () -> count.setText(description.getText().length() + " / "
                + PublicLobbyLabels.MAX_DESCRIPTION_LENGTH);
        updateCount.run();
        description.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(final DocumentEvent e) { updateCount.run(); }
            @Override public void removeUpdate(final DocumentEvent e) { updateCount.run(); }
            @Override public void changedUpdate(final DocumentEvent e) { updateCount.run(); }
        });

        final JPanel panel = new JPanel(new MigLayout("insets 0, gap 16 10, fillx", "[150!][grow,fill]"));
        panel.setOpaque(false);
        final PublicLobbyClient listedLobby = service.listedLobby();
        if (listed != null && listedLobby != null) {
            final FLabel banner = body(label("lblForgeLobbyListedOn", listedLobby.url()));
            banner.setForeground(PUBLIC);
            panel.add(banner, "span 2, growx, wmin 0, wrap 2");
            panel.add(small(label("lblForgeLobbyListedFollows")), "span 2, growx, wmin 0, wrap");
        }
        panel.add(summary(room), "span 2, growx, wrap, gapbottom 6");
        if (listed == null) {
            panel.add(body(label("lblLobby")), "aligny top, gaptop 5");
            panel.add(lobbyChoice.combo, "h " + FIELD_HEIGHT + "!, wrap 2");
            panel.add(small(label("lblForgeLobbyLobbyHint")), "skip 1, wrap");
        }
        panel.add(body(label("lblForgeLobbyYourAddress")));
        panel.add(address, "w 260!, h " + FIELD_HEIGHT + "!, growx 0, wrap");
        panel.add(body(label("lblForgeLobbyLanguage")));
        panel.add(language, "w 260!, h " + FIELD_HEIGHT + "!, growx 0, wrap");
        panel.add(body(label("lblForgeLobbyDescription")));
        panel.add(description, "h " + FIELD_HEIGHT + "!, wrap 2");
        panel.add(count, "skip 1, alignx right, wrap");
        panel.add(small(label("lblForgeLobbyConsentShort")), "span 2, gaptop 8");

        final List<String> options = listed == null
                ? List.of(label("lblCancel"), label("lblForgeLobbyPublish"))
                : List.of(label("lblForgeLobbyRemove"), label("lblCancel"), label("lblForgeLobbyUpdate"));
        final int submit = options.size() - 1;
        // A validation error reopens the form with what the player entered
        while (true) {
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
            final String host = PublicLobbyService.hostAddress(address.getText());
            if (host.isEmpty()) {
                FOptionPane.showErrorDialog(label("lblForgeLobbyInvalidFields"), label("lblForgeLobbyTitle"));
                continue;
            }
            if (listed != null) {
                service.updateListing(host, language.getSelectedItem(), description.getText().trim());
                onChanged.run();
                return;
            }
            final PublicLobbyClient api;
            try {
                api = PublicLobbyClient.selectLobby(lobbyChoice.text());
            } catch (final IllegalArgumentException e) {
                FOptionPane.showErrorDialog(label("lblForgeLobbyInvalidDirectoryUrl"), label("lblForgeLobbyTitle"));
                continue;
            }
            if (api == null) {
                FOptionPane.showErrorDialog(label("lblForgeLobbyChooseLobby"), label("lblForgeLobbyTitle"));
                continue;
            }
            service.publish(hosting, api, host, language.getSelectedItem(), description.getText().trim(), () -> {
                onChanged.run();
                FOptionPane.showMessageDialog(label("lblForgeLobbyPublished"), label("lblForgeLobbyTitle"));
            }, () -> {
                onChanged.run();
                FOptionPane.showErrorDialog(label("lblForgeLobbyPublishError"), label("lblForgeLobbyTitle"));
            });
            return;
        }
    }

    private static JPanel summary(final Announcement room) {
        final JPanel strip = new JPanel(new MigLayout("insets 8 12 8 12, gap 24, fillx", "[grow,fill,sg][grow,fill,sg][grow,fill,sg][grow,fill,sg]"));
        strip.setOpaque(false);
        strip.setBorder(BorderFactory.createLineBorder(GRID.getColor()));
        final String[][] cells = {
                {label("lblHost"), room.name()},
                {label("lblFormat"), room.format()},
                {label("lblPlayers"), room.players() + " / " + room.capacity()},
                {label("lblForgeLobbyPort"), String.valueOf(room.port())}};
        for (final String[] cell : cells) {
            final JPanel item = new JPanel(new MigLayout("insets 0, gap 0, wrap 1, fillx", "[grow,fill]"));
            item.setOpaque(false);
            item.add(small(cell[0]));
            item.add(strong(cell[1]));
            strip.add(item);
        }
        return strip;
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
