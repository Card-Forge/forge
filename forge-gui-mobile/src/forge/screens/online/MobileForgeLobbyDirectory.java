package forge.screens.online;

import com.badlogic.gdx.utils.Align;

import forge.Forge;
import forge.Graphics;
import forge.assets.FSkinColor;
import forge.assets.FSkinFont;
import forge.gamemodes.net.ForgeLobbyClient;
import forge.gamemodes.net.ForgeLobbyDirectoryService;
import forge.gamemodes.net.ForgeLobbyDirectoryService.RegisteredLobby;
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

    private static FComboBox<RegisteredLobby> lobbyChoices(final List<RegisteredLobby> lobbies, final FTextField directory) {
        final FComboBox<RegisteredLobby> choices = new FComboBox<>(lobbies);
        if (!lobbies.isEmpty() && directory.getText().isEmpty()) {
            directory.setText(lobbies.get(0).url());
        }
        choices.setSelectedItem(lobbies.stream().filter(lobby -> lobby.url().equals(directory.getText()))
                .findFirst().orElse(null));
        choices.setChangedHandler(e -> {
            final RegisteredLobby lobby = choices.getSelectedItem();
            if (lobby != null) {
                directory.setText(lobby.url());
            }
        });
        return choices;
    }

    private static void chooseDirectory(final List<RegisteredLobby> lobbies, final Consumer<ForgeLobbyClient> action) {
        final FTextField directory = new FTextField(ForgeLobbyClient.directoryUrl());
        final FComboBox<RegisteredLobby> choices = lobbyChoices(lobbies, directory);
        final float rowHeight = directory.getHeight() + Utils.scale(6);
        final FContainer fields = new FContainer() {
            @Override
            protected void doLayout(final float width, final float height) {
                final float margin = Utils.scale(8);
                if (!lobbies.isEmpty()) {
                    choices.setBounds(margin, 0, width - 2 * margin, choices.getHeight());
                }
                directory.setBounds(margin, lobbies.isEmpty() ? 0 : rowHeight, width - 2 * margin, directory.getHeight());
            }
        };
        choices.setVisible(!lobbies.isEmpty());
        fields.add(choices);
        fields.add(directory);
        fields.setHeight(lobbies.isEmpty() ? rowHeight : 2 * rowHeight);

        final String prompt = label("lblForgeLobbyChooseRegistered");
        new FOptionPane(prompt, null, label("lblForgeLobbyTitle"), null, fields,
                List.of(label("lblForgeLobbyFind"), label("lblCancel")), 0, null) {
            @Override
            public void setResult(final int result) {
                if (result != 0) {
                    super.setResult(result);
                    return;
                }
                final ForgeLobbyClient api;
                try {
                    api = ForgeLobbyDirectoryService.selectDirectory(directory.getText());
                    if (api == null) {
                        throw new IllegalArgumentException();
                    }
                } catch (final IllegalArgumentException e) {
                    setMessage(label("lblForgeLobbyInvalidDirectoryUrl") + "\n" + prompt);
                    revalidate(true);
                    return;
                }
                super.setResult(result);
                action.accept(api);
            }
        }.show();
    }

    static void showJoin(final Consumer<String> join) {
        final FTextField address = new FTextField();
        final String prompt = label("lblEnterServerAddress");
        new FOptionPane(prompt, null, label("lblJoinGame"), null, address,
                List.of(label("lblForgeLobbyDirectJoin"), label("lblForgeLobbyTitle"), label("lblCancel")), 0, null) {
            @Override
            public void setResult(final int result) {
                final String url = address.getText().trim();
                if (result == 0 && url.isEmpty()) {
                    setMessage(label("lblEnterServerAddress"));
                    address.startEdit();
                    return;
                }
                super.setResult(result);
                if (result == 0) {
                    join.accept(url);
                } else if (result == 1) {
                    browse(join);
                }
            }
        }.show();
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
        directory.loadRegisteredLobbies(lobbies -> chooseDirectory(lobbies, load));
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
        service.loadRegisteredLobbies(lobbies -> {
            if (service.hosting() == hosting) {
                showPublicationForm(suggestedAddress, onChanged, service, hosting, lobbies);
            }
        });
    }

    private static void showPublicationForm(final String suggestedAddress, final Runnable onChanged,
                                            final ForgeLobbyDirectoryService service,
                                            final ForgeLobbyDirectoryService.Hosting hosting,
                                            final List<RegisteredLobby> lobbies) {
        final Announcement room = hosting.preview();
        final String summary = ForgeLobbyLabels.publication(room);
        final FTextField directory = new FTextField(ForgeLobbyClient.directoryUrl());
        final Announcement listed = service.listedDetails();
        final FTextField address = new FTextField(listed == null ? suggestedAddress : listed.address());
        final FTextField description = new FTextField(listed == null ? ForgeLobbyLabels.defaultDescription(room)
                : listed.description());
        final FComboBox<Language> language = new FComboBox<>(Language.values());
        language.setSelectedItem(listed == null ? Language.forLocale(FModel.getPreferences().getPref(FPref.UI_LANGUAGE))
                : Language.forCode(listed.language()));

        final FContainer fields = new FContainer() {
            private final FLabel[] labels = {
                add(new FLabel.Builder().text(label("lblForgeLobbyDirectoryField")).build()),
                add(new FLabel.Builder().text(label("lblForgeLobbyPublicHost")).build()),
                add(new FLabel.Builder().text(label("lblForgeLobbyLanguage")).build()),
                add(new FLabel.Builder().text(label("lblForgeLobbyDescription")).build())
            };
            private final FTextField[] inputs = {add(directory), add(address), add(language), add(description)};
            private final FComboBox<RegisteredLobby> choices = add(lobbyChoices(lobbies, directory));

            {
                choices.setVisible(!lobbies.isEmpty());
            }

            @Override
            protected void doLayout(final float width, final float height) {
                final float padding = Utils.scale(8);
                final float labelWidth = width * 0.42f;
                final float rowHeight = height / (inputs.length + (lobbies.isEmpty() ? 0 : 1));
                for (int i = 0; i < inputs.length; i++) {
                    final float y = rowHeight * (i == 0 || lobbies.isEmpty() ? i : i + 1);
                    labels[i].setBounds(padding, y, labelWidth - 2 * padding, rowHeight);
                    inputs[i].setBounds(labelWidth, y + (rowHeight - inputs[i].getHeight()) / 2,
                            width - labelWidth - padding, inputs[i].getHeight());
                }
                if (!lobbies.isEmpty()) {
                    choices.setBounds(labelWidth, rowHeight, width - labelWidth - padding, choices.getHeight());
                }
            }
        };
        fields.setHeight((lobbies.isEmpty() ? 4 : 5) * (directory.getHeight() + Utils.scale(6)));
        final List<String> options = listed == null ? List.of(label("lblForgeLobbyPublish"), label("lblCancel"))
                : List.of(label("lblForgeLobbyUpdate"), label("lblRemove"), label("lblCancel"));
        new FOptionPane(summary, null, label("lblForgeLobbyPublish"), null, fields, options, 0, null) {
            @Override
            public void setResult(final int result) {
                if (listed != null && result == 1) {
                    super.setResult(result);
                    if (hosting == service.hosting()) {
                        service.unpublish();
                        onChanged.run();
                    }
                    return;
                }
                if (result != 0) {
                    super.setResult(result);
                    return;
                }
                if (hosting != service.hosting()) {
                    showError("lblForgeLobbyHostRequired");
                    return;
                }
                if (service.isPublishing() || service.listedDetails() != listed) {
                    showError("lblForgeLobbyAlreadyPublishing");
                    return;
                }
                final String input = address.getText().trim();
                final String host = input.startsWith("[") && input.endsWith("]") ? input.substring(1, input.length() - 1) : input;
                if (host.trim().isEmpty()) {
                    showError("lblForgeLobbyInvalidFields");
                    return;
                }
                if (directory.getText().trim().isEmpty()) {
                    showError("lblForgeLobbyChooseUrl");
                    return;
                }
                final String note = description.getText().trim();
                if (note.length() > ForgeLobbyLabels.MAX_DESCRIPTION_LENGTH) {
                    showError("lblForgeLobbyDescriptionTooLong");
                    return;
                }
                final ForgeLobbyClient api;
                try {
                    api = ForgeLobbyDirectoryService.selectDirectory(directory.getText());
                } catch (final IllegalArgumentException e) {
                    showError("lblForgeLobbyInvalidDirectoryUrl");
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

            private void showError(final String key) {
                setMessage(label(key) + "\n\n" + summary);
                revalidate(true);
            }
        }.show();
    }

    private static String label(final String key) {
        return Forge.getLocalizer().getMessage(key);
    }
}
