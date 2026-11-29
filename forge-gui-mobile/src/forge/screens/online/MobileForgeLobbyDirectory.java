package forge.screens.online;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.utils.Align;
import com.badlogic.gdx.utils.Timer;

import forge.Forge;
import forge.Graphics;
import forge.assets.FSkinColor;
import forge.assets.FSkinFont;
import forge.assets.FSkinImage;
import forge.assets.TextRenderer;
import forge.gamemodes.net.ForgeLobbyClient;
import forge.gamemodes.net.ForgeLobbyClient.Announcement;
import forge.gamemodes.net.ForgeLobbyClient.Room;
import forge.gamemodes.net.ForgeLobbyDirectoryService;
import forge.gamemodes.net.ForgeLobbyDirectoryService.SavedLobby;
import forge.gamemodes.net.ForgeLobbyLabels;
import forge.gamemodes.net.ForgeLobbyLabels.Language;
import forge.gamemodes.net.server.FServerManager;
import forge.gui.GuiBase;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.menu.FMenuItem;
import forge.model.FModel;
import forge.toolbox.FButton;
import forge.toolbox.FComboBox;
import forge.toolbox.FContainer;
import forge.toolbox.FEvent.FEventHandler;
import forge.toolbox.FLabel;
import forge.toolbox.FList;
import forge.toolbox.FOptionPane;
import forge.toolbox.FTextArea;
import forge.toolbox.FTextField;
import forge.util.Utils;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

final class MobileForgeLobbyDirectory {
    private static final FSkinFont BODY = FSkinFont.get(13);
    private static final FSkinFont SMALL = FSkinFont.get(11);
    private static final FSkinFont STRONG = FSkinFont.get(15);
    private static final FSkinColor PUBLIC = FSkinColor.getStandardColor(255, 239, 92);
    private static final float PAD = Utils.scale(8);
    private static final float GAP = Utils.scale(6);
    private static final float ROW_HEIGHT = Utils.AVG_FINGER_HEIGHT * 1.2f;

    private MobileForgeLobbyDirectory() {}

    static void showJoin(final Consumer<String> join) {
        new JoinDialog(join).show();
    }

    static void publish(final String suggestedAddress, final Runnable onChanged) {
        final var service = FServerManager.getInstance().getRoomDirectory();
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
        private final ForgeLobbyDirectoryService service = FServerManager.getInstance().getRoomDirectory();
        private final List<Room> rooms = new ArrayList<>();
        private final FTextField server = new FTextField();
        private final LobbyCombo lobby = new LobbyCombo(this::refresh);
        private final FLabel host = text(" ", STRONG, false);
        private final FLabel facts = text(" ", SMALL, true);
        private final FLabel description = text(" ", BODY, false);
        private final FLabel address = text(" ", BODY, false);
        private final FLabel version = text(" ", SMALL, true);
        private final FButton copy = new FButton(label("lblCopy"));
        private final FList<Room> list = new FList<>() {
            @Override
            protected FSkinColor getItemFillColor(final int index) {
                if (index >= 0 && index < rooms.size() && rooms.get(index) == selected) {
                    return FList.getPressedColor();
                }
                return super.getItemFillColor(index);
            }
        };
        private final FOptionPane dialog;
        private Room selected;

        private JoinDialog(final Consumer<String> join) {
            this.join = join;
            server.setGhostText(label("lblForgeLobbyServerHint"));
            final FButton connect = new FButton(label("lblForgeLobbyConnect"), e -> connect());
            final FButton refresh = new FButton(label("lblRefresh"), e -> refresh());
            copy.setCommand(e -> {
                if (selected != null) {
                    GuiBase.getInterface().copyToClipboard(selected.connectionAddress());
                }
            });
            list.setListItemRenderer(new RoomRenderer());
            final FLabel serverLabel = text(label("lblForgeLobbyServerAddress"), BODY, false);
            final FLabel or = text(label("lblForgeLobbyOr"), SMALL, true);
            or.setAlignment(Align.center);
            final FLabel lobbyLabel = text(label("lblForgeLobbyTitle"), BODY, false);
            final float field = FTextField.getDefaultHeight();
            final float line = BODY.getLineHeight() + Utils.scale(4);
            final float smallLine = SMALL.getLineHeight() + Utils.scale(5);
            final float fixedHeight = 3 * line + 3 * smallLine + 4 * field + 4 * GAP;
            // The list takes what the screen has left, so the dialog's title and buttons stay visible
            final float listHeight = Math.max(ROW_HEIGHT * 2, Math.min(ROW_HEIGHT * 4,
                    FOptionPane.getMaxDisplayObjHeight() - fixedHeight - 2 * PAD));
            final FContainer content = new FContainer() {
                @Override
                protected void doLayout(final float width, final float height) {
                    final float w = width - 2 * PAD;
                    final float buttonWidth = w * 0.3f;
                    float y = 0;
                    serverLabel.setBounds(PAD, y, w, line);
                    y += line;
                    server.setBounds(PAD, y, w - buttonWidth - GAP, field);
                    connect.setBounds(PAD + w - buttonWidth, y, buttonWidth, field);
                    y += field + GAP;
                    or.setBounds(PAD, y, w, smallLine);
                    y += smallLine + GAP;
                    lobbyLabel.setBounds(PAD, y, w - buttonWidth - GAP, field);
                    refresh.setBounds(PAD + w - buttonWidth, y, buttonWidth, field);
                    y += field;
                    lobby.combo.setBounds(PAD, y, w, field);
                    y += field + GAP;
                    list.setBounds(PAD, y, w, listHeight);
                    y += listHeight + GAP;
                    host.setBounds(PAD, y, w, line);
                    y += line;
                    facts.setBounds(PAD, y, w, smallLine);
                    y += smallLine;
                    description.setBounds(PAD, y, w, line);
                    y += line;
                    address.setBounds(PAD, y, w - buttonWidth - GAP, field);
                    copy.setBounds(PAD + w - buttonWidth, y, buttonWidth, field);
                    y += field;
                    version.setBounds(PAD, y, w, smallLine);
                }
            };
            content.add(serverLabel);
            content.add(server);
            content.add(connect);
            content.add(or);
            content.add(lobbyLabel);
            content.add(lobby.combo);
            content.add(refresh);
            content.add(list);
            content.add(host);
            content.add(facts);
            content.add(description);
            content.add(address);
            content.add(copy);
            content.add(version);
            content.setHeight(fixedHeight + listHeight);
            dialog = new FOptionPane(null, null, label("lblJoinGame"), null, content,
                    List.of(label("lblCancel"), label("lblForgeLobbyJoin")), 1, null) {
                @Override
                public void setResult(final int result) {
                    if (result == 1 && (selected == null || !selected.canJoin())) {
                        return;
                    }
                    super.setResult(result);
                    if (result == 1) {
                        join.accept(selected.connectionAddress());
                    }
                }
            };
            showSelection();
        }

        private void show() {
            dialog.show();
            if (!lobby.text().isEmpty()) {
                refresh();
            }
        }

        private void connect() {
            final String url = server.getText().trim();
            if (!url.isEmpty()) {
                dialog.hide();
                join.accept(url);
            }
        }

        private void refresh() {
            final ForgeLobbyClient api;
            try {
                api = ForgeLobbyDirectoryService.selectDirectory(lobby.text());
            } catch (final IllegalArgumentException e) {
                showRooms(List.of(), label("lblForgeLobbyInvalidDirectoryUrl"));
                return;
            }
            if (api == null) {
                showRooms(List.of(), label("lblForgeLobbyChooseLobby"));
                return;
            }
            showRooms(List.of(), label("lblForgeLobbyLoading"));
            service.browse(api, result -> showRooms(result, label("lblForgeLobbyEmpty")),
                    () -> showRooms(List.of(), label("lblForgeLobbyListError")));
        }

        private void showRooms(final List<Room> result, final String emptyMessage) {
            rooms.clear();
            rooms.addAll(result);
            list.setListData(rooms);
            selected = rooms.isEmpty() ? null : rooms.get(0);
            if (selected == null) {
                showMessage(emptyMessage);
            } else {
                showSelection();
            }
        }

        private void showSelection() {
            final Room room = selected;
            if (room == null) {
                showMessage(" ");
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
            setText(description, room.description() == null ? "" : room.description());
            setText(address, room.connectionAddress());
            setText(version, room.version() == null || room.version().isBlank() ? "" : label("lblForgeLobbyVersion", room.version()));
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

        private final class RoomRenderer extends FList.ListItemRenderer<Room> {
            @Override
            public float getItemHeight() {
                return ROW_HEIGHT;
            }

            @Override
            public boolean tap(final Integer index, final Room room, final float x, final float y, final int count) {
                selected = room;
                showSelection();
                return true;
            }

            @Override
            public void drawValue(final Graphics g, final Integer index, final Room room, final FSkinFont font,
                                  final FSkinColor foreColor, final FSkinColor backColor, final boolean pressed,
                                  final float x, final float y, final float w, final float h) {
                final FSkinColor color = room.canJoin() ? foreColor : foreColor.alphaColor(0.5f);
                final String title = room.description() == null || room.description().isBlank()
                        ? ForgeLobbyLabels.listedHost(room) : room.description();
                final float half = h / 2;
                final float seatsWidth = w * 0.3f;
                g.drawText(title, BODY, color, x, y, w - seatsWidth, half, false, Align.left, true);
                g.drawText(seats(room), BODY, color, x + w - seatsWidth, y, seatsWidth, half, false, Align.right, true);
                final String details = ForgeLobbyLabels.listedHost(room) + " · " + ForgeLobbyLabels.roomFormat(room)
                        + " · " + ForgeLobbyLabels.language(room.language());
                g.drawText(details, SMALL, foreColor.alphaColor(room.canJoin() ? 0.75f : 0.4f), x, y + half, w, half, false, Align.left, true);
            }
        }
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

    /** The saved lobbies, each with edit and remove, then Add new. */
    private static final class LobbyCombo {
        private final SavedLobby addNew = new SavedLobby(label("lblForgeLobbyAddNew"), "");
        private final Runnable picked;
        private SavedLobby current;
        private final FComboBox<SavedLobby> combo = new FComboBox<>() {
            @Override
            protected String getDisplayText(final SavedLobby item) {
                return item == addNew ? item.name() : item.name() + " - " + item.url();
            }

            @Override
            protected FMenuItem createMenuItem(final SavedLobby item, final FEventHandler onTap) {
                return item == addNew ? super.createMenuItem(item, onTap) : new LobbyMenuItem(item, getDisplayText(item), onTap);
            }
        };

        private LobbyCombo(final Runnable picked) {
            this.picked = picked;
            combo.setFont(BODY);
            combo.setGhostText(label("lblForgeLobbyChooseLobby"));
            combo.setDropDownChangeHandler(e -> {
                final SavedLobby chosen = combo.getSelectedItem();
                if (chosen == addNew) {
                    select(current);
                    add();
                } else if (chosen != null) {
                    current = chosen;
                    if (picked != null) {
                        picked.run();
                    }
                }
            });
            final String url = ForgeLobbyClient.directoryUrl();
            current = ForgeLobbyDirectoryService.savedLobbies().stream().filter(lobby -> lobby.url().equals(url))
                    .findFirst().orElse(null);
            reload();
        }

        private String text() {
            return current == null ? "" : current.url();
        }

        private void select(final SavedLobby lobby) {
            current = lobby;
            combo.setSelectedItem(lobby);
        }

        private void reload() {
            final List<SavedLobby> saved = ForgeLobbyDirectoryService.savedLobbies();
            final List<SavedLobby> items = new ArrayList<>(saved);
            items.add(addNew);
            combo.setItems(items, null);
            select(saved.contains(current) ? current : null);
        }

        private void add() {
            promptLobby(null, null, null, added -> {
                save(null, added);
                choose(added);
            });
        }

        private void edit(final SavedLobby lobby) {
            promptLobby(lobby, lobby, null, edited -> {
                final boolean wasCurrent = lobby.equals(current);
                save(lobby, edited);
                if (wasCurrent) {
                    choose(edited);
                }
            });
        }

        private void remove(final SavedLobby lobby) {
            final boolean wasCurrent = lobby.equals(current);
            save(lobby, null);
            if (wasCurrent && picked != null) {
                picked.run();
            }
        }

        private void choose(final SavedLobby lobby) {
            select(lobby);
            if (picked != null) {
                picked.run();
            }
        }

        private void save(final SavedLobby old, final SavedLobby replacement) {
            final List<SavedLobby> lobbies = new ArrayList<>(ForgeLobbyDirectoryService.savedLobbies());
            final int index = old == null ? -1 : lobbies.indexOf(old);
            lobbies.remove(old);
            if (replacement != null) {
                lobbies.removeIf(lobby -> lobby.url().equals(replacement.url()));
                lobbies.add(index < 0 ? lobbies.size() : Math.min(index, lobbies.size()), replacement);
            }
            ForgeLobbyDirectoryService.saveLobbies(lobbies);
            reload();
        }

        /** A drop-down row with the deck manager's edit and delete icons at its right edge. */
        private final class LobbyMenuItem extends FMenuItem {
            private final SavedLobby lobby;

            private LobbyMenuItem(final SavedLobby lobby, final String text, final FEventHandler onTap) {
                super(text, onTap);
                this.lobby = lobby;
                setTextRenderer(new TextRenderer() {
                    @Override
                    public void drawText(final Graphics g, final String text, final FSkinFont font, final FSkinColor color,
                                         final float x, final float y, final float w, final float h, final float visibleStartY,
                                         final float visibleHeight, final boolean wrap, final int align, final boolean center) {
                        super.drawText(g, text, font, color, x, y, w - 2 * HEIGHT, h, visibleStartY, visibleHeight, wrap, align, center);
                    }

                    @Override
                    public void drawText(final Graphics g, final String text, final FSkinFont font, final Color color,
                                         final float x, final float y, final float w, final float h, final float visibleStartY,
                                         final float visibleHeight, final boolean wrap, final int align, final boolean center) {
                        super.drawText(g, text, font, color, x, y, w - 2 * HEIGHT, h, visibleStartY, visibleHeight, wrap, align, center);
                    }
                });
            }

            @Override
            public void draw(final Graphics g) {
                super.draw(g);
                final float size = HEIGHT * 0.55f;
                final float inset = (HEIGHT - size) / 2;
                final float right = getWidth();
                g.drawImage(FSkinImage.EDIT, right - 2 * HEIGHT + inset, inset, size, size);
                g.drawImage(FSkinImage.DELETE, right - HEIGHT + inset, inset, size, size);
            }

            @Override
            public boolean tap(final float x, final float y, final int count) {
                final float fromRight = getWidth() - x;
                if (fromRight <= 2 * HEIGHT) {
                    final Runnable action = fromRight <= HEIGHT ? () -> remove(lobby) : () -> edit(lobby);
                    Timer.schedule(new Timer.Task() {
                        @Override
                        public void run() {
                            action.run();
                        }
                    }, 0.1f);
                    return false;
                }
                return super.tap(x, y, count);
            }
        }
    }

    private static void promptLobby(final SavedLobby editing, final SavedLobby values, final String error,
                                    final Consumer<SavedLobby> done) {
        final FTextField name = new FTextField(values == null ? "" : values.name());
        final FTextField url = new FTextField(values == null ? "https://" : values.url());
        final FLabel nameLabel = text(label("lblName"), BODY, false);
        final FLabel urlLabel = text(label("lblForgeLobbyUrl"), BODY, false);
        final float field = FTextField.getDefaultHeight();
        final float line = BODY.getLineHeight() + Utils.scale(4);
        final FContainer fields = new FContainer() {
            @Override
            protected void doLayout(final float width, final float height) {
                final float w = width - 2 * PAD;
                nameLabel.setBounds(PAD, 0, w, line);
                name.setBounds(PAD, line, w, field);
                urlLabel.setBounds(PAD, line + field + GAP, w, line);
                url.setBounds(PAD, 2 * line + field + GAP, w, field);
            }
        };
        fields.add(nameLabel);
        fields.add(name);
        fields.add(urlLabel);
        fields.add(url);
        fields.setHeight(2 * line + 2 * field + GAP);
        new FOptionPane(error, null, label(editing == null ? "lblForgeLobbyAddTitle" : "lblForgeLobbyEditTitle"), null, fields,
                List.of(label("lblCancel"), label("lblSave")), 1, result -> {
                    if (result != 1) {
                        return;
                    }
                    final SavedLobby entered = new SavedLobby(name.getText().trim(), url.getText().trim());
                    if (entered.name().isEmpty()) {
                        promptLobby(editing, entered, label("lblForgeLobbyNameRequired"), done);
                    } else if (!ForgeLobbyDirectoryService.isLobbyUrl(entered.url())) {
                        promptLobby(editing, entered, label("lblForgeLobbyInvalidDirectoryUrl"), done);
                    } else {
                        done.accept(entered);
                    }
                }).show();
    }

    private static void showPublicationForm(final String suggestedAddress, final Runnable onChanged,
                                            final ForgeLobbyDirectoryService service,
                                            final ForgeLobbyDirectoryService.Hosting hosting) {
        final Announcement listed = service.listedDetails();
        final Announcement room = hosting.preview();
        final LobbyCombo directory = new LobbyCombo(null);
        final FTextField address = new FTextField(listed == null ? suggestedAddress : listed.address());
        final FComboBox<Language> language = new FComboBox<>(Language.values());
        language.setFont(BODY);
        language.setSelectedItem(listed == null ? Language.forLocale(FModel.getPreferences().getPref(FPref.UI_LANGUAGE))
                : Language.forCode(listed.language()));
        final FTextField description = new FTextField(listed == null ? ForgeLobbyLabels.defaultDescription(room)
                : listed.description());
        final FLabel count = text(" ", SMALL, true);
        count.setAlignment(Align.right);
        final Runnable updateCount = () -> setText(count, label("lblForgeLobbyCharCount",
                description.getText().length(), ForgeLobbyLabels.MAX_DESCRIPTION_LENGTH));
        updateCount.run();
        description.setLiveChangeEvents(true);
        description.setChangedHandler(e -> updateCount.run());

        final FLabel banner = text(listed == null ? " " : label("lblForgeLobbyListedOn", ForgeLobbyClient.directoryUrl()), BODY, false);
        banner.setTextColor(PUBLIC);
        final FLabel follows = text(label("lblForgeLobbyListedFollows"), SMALL, true);
        final FLabel[][] cells = {
                {text(label("lblHost"), SMALL, true), text(room.name(), STRONG, false)},
                {text(label("lblFormat"), SMALL, true), text(room.format(), STRONG, false)},
                {text(label("lblPlayers"), SMALL, true), text(label("lblForgeLobbySeatsValue", room.players(), room.capacity()), STRONG, false)},
                {text(label("lblForgeLobbyPort"), SMALL, true), text(String.valueOf(room.port()), STRONG, false)}};
        final FLabel lobbyLabel = text(label("lblLobby"), BODY, false);
        final FLabel lobbyHint = text(label("lblForgeLobbyLobbyHint"), SMALL, true);
        final FLabel addressLabel = text(label("lblForgeLobbyYourAddress"), BODY, false);
        final FLabel languageLabel = text(label("lblForgeLobbyLanguage"), BODY, false);
        final FLabel descriptionLabel = text(label("lblForgeLobbyDescription"), BODY, false);
        final FTextArea consent = new FTextArea(false, label("lblForgeLobbyConsentShort"));
        consent.setFont(SMALL);
        consent.setTextColor(FSkinColor.get(FSkinColor.Colors.CLR_TEXT).alphaColor(0.65f));
        final FOptionPane[] dialog = new FOptionPane[1];
        final FButton remove = new FButton(label("lblForgeLobbyRemove"), e -> {
            dialog[0].hide();
            if (hosting == service.hosting()) {
                service.unpublish();
                onChanged.run();
            }
        });
        final float field = FTextField.getDefaultHeight();
        final float line = BODY.getLineHeight() + Utils.scale(4);
        final float smallLine = SMALL.getLineHeight() + Utils.scale(5);
        final float strongLine = STRONG.getLineHeight() + Utils.scale(2);
        final float cellHeight = smallLine + strongLine;
        final float stripHeight = 2 * cellHeight + 2 * GAP;
        final float bannerHeight = listed == null ? 0 : line + smallLine + GAP;
        final float lobbyHeight = listed == null ? line + field + smallLine + GAP : 0;
        final FContainer fields = new FContainer() {
            @Override
            protected void doLayout(final float width, final float height) {
                final float w = width - 2 * PAD;
                float y = 0;
                banner.setVisible(listed != null);
                follows.setVisible(listed != null);
                if (listed != null) {
                    banner.setBounds(PAD, y, w, line);
                    follows.setBounds(PAD, y + line, w, smallLine);
                    y += bannerHeight;
                }
                final float cellWidth = (w - 2 * GAP) / 2;
                for (int i = 0; i < cells.length; i++) {
                    final float cx = PAD + GAP + (i % 2) * cellWidth;
                    final float cy = y + GAP + (i / 2) * cellHeight;
                    cells[i][0].setBounds(cx, cy, cellWidth, smallLine);
                    cells[i][1].setBounds(cx, cy + smallLine, cellWidth, strongLine);
                }
                y += stripHeight + GAP;
                lobbyLabel.setVisible(listed == null);
                directory.combo.setVisible(listed == null);
                lobbyHint.setVisible(listed == null);
                if (listed == null) {
                    lobbyLabel.setBounds(PAD, y, w, line);
                    directory.combo.setBounds(PAD, y + line, w, field);
                    lobbyHint.setBounds(PAD, y + line + field, w, smallLine);
                    y += lobbyHeight;
                }
                addressLabel.setBounds(PAD, y, w, line);
                address.setBounds(PAD, y + line, w, field);
                y += line + field + GAP;
                languageLabel.setBounds(PAD, y, w, line);
                language.setBounds(PAD, y + line, w, field);
                y += line + field + GAP;
                descriptionLabel.setBounds(PAD, y, w, line);
                description.setBounds(PAD, y + line, w, field);
                count.setBounds(PAD, y + line + field, w, smallLine);
                y += line + field + smallLine + GAP;
                consent.setBounds(PAD, y, w, 2 * smallLine);
                remove.setVisible(listed != null);
                if (listed != null) {
                    remove.setBounds(PAD, y + 2 * smallLine + GAP, w, field);
                }
            }

            @Override
            protected void drawOverlay(final Graphics g) {
                final float top = listed == null ? 0 : bannerHeight;
                g.drawRect(Utils.scale(1), FSkinColor.get(FSkinColor.Colors.CLR_TEXT).alphaColor(0.3f),
                        PAD, top, getWidth() - 2 * PAD, stripHeight);
            }
        };
        fields.add(banner);
        fields.add(follows);
        for (final FLabel[] cell : cells) {
            fields.add(cell[0]);
            fields.add(cell[1]);
        }
        fields.add(lobbyLabel);
        fields.add(directory.combo);
        fields.add(lobbyHint);
        fields.add(addressLabel);
        fields.add(address);
        fields.add(languageLabel);
        fields.add(language);
        fields.add(descriptionLabel);
        fields.add(description);
        fields.add(count);
        fields.add(consent);
        fields.add(remove);
        fields.setHeight(bannerHeight + stripHeight + GAP + lobbyHeight + 3 * (line + field + GAP) + 3 * smallLine
                + (listed == null ? 0 : field + GAP));

        final List<String> options = List.of(label("lblCancel"),
                label(listed == null ? "lblForgeLobbyPublishAction" : "lblForgeLobbyUpdate"));
        final int submit = 1;
        dialog[0] = new FOptionPane(null, null, label(listed == null ? "lblForgeLobbyPublish" : "lblForgeLobbyPublicGame"), null,
                fields, options, submit, null) {
            @Override
            public void setResult(final int result) {
                if (result != submit || hosting != service.hosting()) {
                    super.setResult(result);
                    return;
                }
                final String input = address.getText().trim();
                final String host = input.startsWith("[") && input.endsWith("]") ? input.substring(1, input.length() - 1) : input;
                if (host.isEmpty()) {
                    FOptionPane.showErrorDialog(label("lblForgeLobbyInvalidFields"), label("lblForgeLobbyTitle"));
                    return;
                }
                final String note = description.getText().trim();
                if (note.length() > ForgeLobbyLabels.MAX_DESCRIPTION_LENGTH) {
                    FOptionPane.showErrorDialog(label("lblForgeLobbyDescriptionTooLong"), label("lblForgeLobbyTitle"));
                    return;
                }
                final ForgeLobbyClient api;
                try {
                    api = ForgeLobbyDirectoryService.selectDirectory(listed == null ? directory.text() : ForgeLobbyClient.directoryUrl());
                } catch (final IllegalArgumentException e) {
                    FOptionPane.showErrorDialog(label("lblForgeLobbyInvalidDirectoryUrl"), label("lblForgeLobbyTitle"));
                    return;
                }
                if (api == null) {
                    FOptionPane.showErrorDialog(label("lblForgeLobbyChooseLobby"), label("lblForgeLobbyTitle"));
                    return;
                }
                super.setResult(result);
                if (listed != null) {
                    service.unpublish();
                }
                service.publish(hosting, api, host, language.getSelectedItem(), note, () -> {
                    onChanged.run();
                    FOptionPane.showMessageDialog(label("lblForgeLobbyPublished"), label("lblForgeLobbyTitle"));
                }, () -> {
                    onChanged.run();
                    FOptionPane.showErrorDialog(label("lblForgeLobbyPublishError"), label("lblForgeLobbyTitle"));
                });
            }
        };
        dialog[0].show();
    }

    private static FLabel text(final String text, final FSkinFont font, final boolean muted) {
        final FLabel.Builder builder = new FLabel.Builder().text(text).font(font).align(Align.left);
        if (muted) {
            builder.textColor(FSkinColor.get(FSkinColor.Colors.CLR_TEXT).alphaColor(0.65f));
        }
        return builder.build();
    }

    private static void setText(final FLabel label, final String text) {
        label.setText(text.isEmpty() ? " " : text);
    }

    private static String label(final String key, final Object... arguments) {
        return Forge.getLocalizer().getMessage(key, arguments);
    }
}
