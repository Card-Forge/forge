package forge.screens.online;

import com.badlogic.gdx.utils.Align;

import forge.Forge;
import forge.Graphics;
import forge.assets.FSkinColor;
import forge.assets.FSkinFont;
import forge.gamemodes.net.ForgeLobbyClient;
import forge.gamemodes.net.ForgeLobbyDirectoryService;
import forge.gamemodes.net.ForgeLobbyClient.Announcement;
import forge.gamemodes.net.ForgeLobbyClient.Room;
import forge.gamemodes.net.ForgeLobbyLabels;
import forge.gamemodes.net.ForgeLobbyLabels.Language;
import forge.gamemodes.net.server.FServerManager;
import forge.gui.GuiBase;
import forge.toolbox.FComboBox;
import forge.toolbox.FContainer;
import forge.toolbox.FLabel;
import forge.toolbox.FList;
import forge.toolbox.FOptionPane;
import forge.toolbox.FTextField;
import forge.util.Utils;
import forge.model.FModel;
import forge.localinstance.properties.ForgePreferences.FPref;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

final class MobileForgeLobbyDirectory {
    private MobileForgeLobbyDirectory() {}

    private static void chooseDirectory(final Consumer<ForgeLobbyClient> action) {
        FOptionPane.showInputDialog(label("lblForgeLobbyDirectoryUrl"), label("lblForgeLobbyTitle"),
                ForgeLobbyClient.directoryUrl(), null, url -> {
                    if (url == null) {
                        return;
                    }
                    final ForgeLobbyClient api;
                    try {
                        api = ForgeLobbyDirectoryService.selectDirectory(url);
                    } catch (final IllegalArgumentException e) {
                        FOptionPane.showErrorDialog(label("lblForgeLobbyInvalidDirectoryUrl"), label("lblForgeLobbyTitle"));
                        return;
                    }
                    if (api != null) {
                        action.accept(api);
                    }
                }, false);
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
        chooseDirectory(load);
    }

    private static void showRooms(final List<Room> rooms, final Consumer<String> join) {
        final FList<Room> list = new FList<>(rooms);
        final FOptionPane dialog = new FOptionPane(null, null, label("lblForgeLobbyPickRoom"), null, list,
                List.of(label("lblCancel")), 0, null);
        final FSkinFont descriptionFont = FSkinFont.get(12);
        final float rowHeight = Utils.AVG_FINGER_HEIGHT * 1.6f;
        list.setListItemRenderer(new FList.DefaultListItemRenderer<>() {
            @Override
            public float getItemHeight() {
                return rowHeight;
            }

            @Override
            public boolean tap(final Integer index, final Room room, final float x, final float y, final int count) {
                dialog.hide();
                showRoomDetails(room, rooms, join);
                return true;
            }

            @Override
            public void drawValue(final Graphics graphics, final Integer index, final Room room, final FSkinFont font,
                                  final FSkinColor foreground, final FSkinColor background, final boolean pressed,
                                  final float x, final float y, final float width, final float height) {
                final float headingHeight = height * 0.32f;
                graphics.drawText(ForgeLobbyLabels.room(room), font, foreground, x, y, width, headingHeight,
                        false, Align.left, true);
                graphics.drawText(ForgeLobbyLabels.status(room), descriptionFont, foreground,
                        x, y + 2 * headingHeight, width, headingHeight, false, Align.left, false);
                if (room.description() != null && !room.description().trim().isEmpty()) {
                    graphics.drawText(room.description(), descriptionFont, foreground.alphaColor(0.85f),
                            x, y + headingHeight, width, headingHeight, true, Align.left, false);
                }
            }
        });
        list.setHeight(Math.min(rowHeight * rooms.size(), FOptionPane.getMaxDisplayObjHeight()));
        dialog.show();
    }

    private static void showRoomDetails(final Room room, final List<Room> rooms, final Consumer<String> join) {
        final Locale locale = Locale.forLanguageTag(FModel.getPreferences().getPref(FPref.UI_LANGUAGE).replace('_', '-'));
        final List<String> options = room.canJoin()
                ? List.of(label("lblForgeLobbyJoin"), label("lblCopy"), label("lblBack"))
                : List.of(label("lblCopy"), label("lblBack"));
        FOptionPane.showOptionDialog(ForgeLobbyLabels.roomDetails(room, locale), label("lblForgeLobbyDetailsTitle"),
                null, options, options.size() - 1, result -> {
                    if (room.canJoin() && result == 0) {
                        join.accept(room.connectionAddress());
                    } else if (result == (room.canJoin() ? 1 : 0)) {
                        GuiBase.getInterface().copyToClipboard(room.connectionAddress());
                        showRoomDetails(room, rooms, join);
                    } else if (result == options.size() - 1) {
                        showRooms(rooms, join);
                    }
                });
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
        final Announcement room = hosting.preview();
        final String summary = ForgeLobbyLabels.publication(room);
        final FTextField directory = new FTextField(ForgeLobbyClient.directoryUrl());
        final FTextField address = new FTextField(suggestedAddress);
        final FTextField description = new FTextField(ForgeLobbyLabels.defaultDescription(room));
        final FComboBox<Language> language = new FComboBox<>(Language.values());
        language.setSelectedItem(Language.forLocale(FModel.getPreferences().getPref(FPref.UI_LANGUAGE)));

        final FContainer fields = new FContainer() {
            private final FLabel[] labels = {
                add(new FLabel.Builder().text(label("lblForgeLobbyDirectoryField")).build()),
                add(new FLabel.Builder().text(label("lblForgeLobbyPublicHost")).build()),
                add(new FLabel.Builder().text(label("lblForgeLobbyLanguage")).build()),
                add(new FLabel.Builder().text(label("lblForgeLobbyDescription")).build())
            };
            private final FTextField[] inputs = {add(directory), add(address), add(language), add(description)};

            @Override
            protected void doLayout(final float width, final float height) {
                final float padding = Utils.scale(8);
                final float labelWidth = width * 0.42f;
                final float rowHeight = height / inputs.length;
                for (int i = 0; i < inputs.length; i++) {
                    final float y = rowHeight * i;
                    labels[i].setBounds(padding, y, labelWidth - 2 * padding, rowHeight);
                    inputs[i].setBounds(labelWidth, y + (rowHeight - inputs[i].getHeight()) / 2,
                            width - labelWidth - padding, inputs[i].getHeight());
                }
            }
        };
        fields.setHeight(4 * (directory.getHeight() + Utils.scale(6)));
        new FOptionPane(summary, null, label("lblForgeLobbyPublish"), null, fields,
                List.of(label("lblOK"), label("lblCancel")), 1, null) {
            @Override
            public void setResult(final int result) {
                if (result != 0 || hosting != service.hosting() || service.isPublishing() || service.isListed()) {
                    super.setResult(result);
                    return;
                }
                final String input = address.getText().trim();
                final String host = input.startsWith("[") && input.endsWith("]") ? input.substring(1, input.length() - 1) : input;
                if (host.trim().isEmpty()) {
                    setMessage(summary + "\n" + label("lblForgeLobbyInvalidFields"));
                    return;
                }
                if (directory.getText().trim().isEmpty()) {
                    setMessage(summary + "\n" + label("lblForgeLobbyInvalidDirectoryUrl"));
                    return;
                }
                final String note = description.getText().trim();
                if (note.length() > ForgeLobbyLabels.MAX_DESCRIPTION_LENGTH) {
                    setMessage(summary + "\n" + label("lblForgeLobbyDescriptionTooLong"));
                    return;
                }
                final ForgeLobbyClient api;
                try {
                    api = ForgeLobbyDirectoryService.selectDirectory(directory.getText());
                } catch (final IllegalArgumentException e) {
                    setMessage(summary + "\n" + label("lblForgeLobbyInvalidDirectoryUrl"));
                    return;
                }
                super.setResult(result);
                service.publish(hosting, api, host, language.getSelectedItem(), note, () -> {
                    onPublished.run();
                    FOptionPane.showMessageDialog(label("lblForgeLobbyPublished"), label("lblForgeLobbyTitle"));
                }, () -> FOptionPane.showErrorDialog(label("lblForgeLobbyPublishError"), label("lblForgeLobbyTitle")));
            }
        }.show();
    }

    private static String label(final String key) {
        return Forge.getLocalizer().getMessage(key);
    }
}
