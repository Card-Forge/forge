package forge.adventure.scene;

import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.InputEvent;
import com.badlogic.gdx.scenes.scene2d.InputListener;
import com.badlogic.gdx.scenes.scene2d.ui.*;
import com.badlogic.gdx.scenes.scene2d.utils.ChangeListener;
import com.badlogic.gdx.scenes.scene2d.utils.ClickListener;
import com.badlogic.gdx.utils.Align;
import com.badlogic.gdx.utils.Array;
import com.github.tommyettinger.textra.TextraButton;
import com.github.tommyettinger.textra.TextraLabel;
import forge.Forge;
import forge.adventure.data.RewardData;
import forge.adventure.stage.GameStage;
import forge.adventure.util.AdventureBackgroundDownloader;
import forge.adventure.util.Config;
import forge.adventure.util.Controls;
import forge.assets.FSkinTexture;
import forge.gui.GuiBase;
import forge.localinstance.properties.ForgePreferences;
import forge.model.FModel;
import forge.util.Localizer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

/**
 * Scene to handle settings of adventure mode
 */
public class SettingsScene extends UIScene {
    private final Table settingGroup;
    private boolean rebuildOnEnter;
    private Slider worldScale;
    TextraButton backButton;
    TextraButton newPlane;
    ScrollPane scrollPane;

    SelectBox<String> selectSourcePlane;
    TextField newPlaneName;
    Dialog createNewPlane, copyPlane, errorDialog, restartDialog;

    private void copyNewPlane() {
        Localizer localizer = Forge.getLocalizer();
        String plane = selectSourcePlane.getSelected();
        Path source = Paths.get(Config.instance().getPlanePath(plane));
        Path destination = Paths.get(Config.instance().getPlanePath("<user>" + newPlaneName.getText()));
        AtomicBoolean somethingWentWrong = new AtomicBoolean(false);
        try (Stream<Path> stream = Files.walk(source)) {
            Files.createDirectories(destination);
            stream.forEach(s -> {
                try {
                    Files.copy(s, destination.resolve(source.relativize(s)), REPLACE_EXISTING);
                } catch (IOException e) {
                    somethingWentWrong.set(true);
                }
            });
        } catch (IOException e) {
            somethingWentWrong.set(true);
        }
        if (somethingWentWrong.get()) {
            if (errorDialog == null) {
                errorDialog = createGenericDialog("Something went wrong", "Copy was not successful check your access right\n and if the folder is in use",
                        localizer.getMessage("lblOK"), localizer.getMessage("lblAbort"), this::removeDialog, this::removeDialog);
            }
            showDialog(errorDialog);
        } else {
            if (copyPlane == null) {
                copyPlane = createGenericDialog("Copied plane", "New plane " + newPlaneName.getText() +
                                " was created\nYou can now start the editor to change the plane\n" +
                                "or edit it manually from the folder\n" + Config.instance().getPlanePath("<user>" + newPlaneName.getText()),
                        localizer.getMessage("lblOK"), localizer.getMessage("lblAbort"), this::removeDialog, this::removeDialog);
            }
            Config.instance().getSettingData().plane = "<user>" + newPlaneName.getText();
            Config.instance().saveSettings();
            Forge.getLocalizer().loadAdventureBundle(Config.instance().getPlanePath(Config.instance().getSettingData().plane) + "languages/");
            showDialog(copyPlane);
        }
    }

    private void createNewPlane() {
        if (createNewPlane == null) {
            createNewPlane = createGenericDialog("Create your own Plane", "Select a plane to copy",
                    Forge.getLocalizer().getMessage("lblOK"),
                    Forge.getLocalizer().getMessage("lblAbort"), () -> {
                        this.copyNewPlane();
                        removeDialog();
                    }, this::removeDialog);
            createNewPlane.getContentTable().row();
            createNewPlane.getContentTable().add(selectSourcePlane);
            createNewPlane.getContentTable().row();
            createNewPlane.text("Set new plane name");
            createNewPlane.getContentTable().row();
            createNewPlane.getContentTable().add(newPlaneName);
            newPlaneName.setText(selectSourcePlane.getSelected() + "_copy");
        }
        showDialog(createNewPlane);
    }

    private SettingsScene() {
        super(Forge.isLandscapeMode() ? "ui/settings.json" : "ui/settings_portrait.json");

        settingGroup = new Table();
        selectSourcePlane = Controls.newComboBox();
        newPlaneName = Controls.newTextField("");
        selectSourcePlane.setItems(Config.instance().getAllAdventures());
        fillSettings();

        backButton = ui.findActor("return");
        ui.onButtonPress("return", SettingsScene.this::back);
        ui.onButtonPress("general", () -> {
            rebuildOnEnter = true;
            Forge.switchScene(GeneralSettingsScene.instance());
        });

        scrollPane = ui.findActor("settings");
        scrollPane.setActor(settingGroup);
        addToSelectable(settingGroup);
    }

    @Override
    public void enter() {
        // General Settings can change preferences that rows here also show
        if (rebuildOnEnter) {
            rebuildOnEnter = false;
            fillSettings();
        }
        worldScale.setValue(worldScalePercent());
        super.enter();
    }

    private void fillSettings() {
        Localizer localizer = Forge.getLocalizer();
        settingGroup.clear();
        SelectBox plane = Controls.newComboBox(Config.instance().getAllAdventures(), Config.instance().getSettingData().plane, o -> {
            Config.instance().getSettingData().plane = (String) o;
            Config.instance().saveSettings();
            Forge.getLocalizer().loadAdventureBundle(Config.instance().getPlanePath((String) o) + "languages/");
            return null;
        });
        plane.addListener(new ChangeListener() {
            @Override
            public void changed(ChangeEvent changeEvent, Actor actor) {
                restartForge();
            }
        });
        /*newPlane = Controls.newTextButton("Create own plane");
        newPlane.addListener(new ClickListener() {
            @Override
            public void clicked(InputEvent event, float x, float y) {
                createNewPlane();
            }
        });*/
        addLabel(localizer.getMessage("lblWorld") + " (" + localizer.getMessage("lblRestartRequired") + ")");
        settingGroup.add(plane).align(Align.right).pad(2);
        //addLabel(localizer.getMessage("lblCreate") + localizer.getMessage("lblWorld"));
        settingGroup.add(newPlane).align(Align.right).pad(2);

        // one step per whole-number magnification, so each step changes the size and the pixel font stays sharp
        float scale = Scene.getDefaultUIScale();
        Array<Integer> steps = new Array<>();
        // below about a third of the default size the pixel font is too small to read
        for (int magnification = Math.max(1, (int) Math.ceil(scale * 0.35f)); magnification < scale; magnification++)
            steps.add(Math.round(magnification * 100 / scale));
        steps.add(100);
        int saved = Config.instance().getSettingData().uiScaling;
        int current = saved <= 0 ? 100 : saved;
        int index = steps.size - 1;
        for (int i = 0; i < steps.size; i++)
            if (Math.abs(steps.get(i) - current) < Math.abs(steps.get(index) - current))
                index = i;
        Slider scaling = Controls.newSlider(0, steps.size - 1, 1, false);
        scaling.setValue(index);
        scaling.setDisabled(steps.size == 1);
        TextraLabel percent = Controls.newTextraLabel(steps.get(index) + "%");
        scaling.addListener(new ChangeListener() {
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                int chosen = steps.get((int) scaling.getValue());
                percent.setText(chosen + "%");
                // applied when the drag ends, so the bar does not move under the pointer
                if (scaling.isDragging())
                    return;
                Config.instance().getSettingData().uiScaling = chosen == 100 ? 0 : chosen;
                Config.instance().saveSettings();
                ui.fitToUICanvas();
            }
        });
        addSliderRow(localizer.getMessage("lblUIScaling"), scaling, percent);

        int smallest = (int) Math.ceil(100 / GameStage.maximumScrollDistance / 5) * 5;
        int largest = (int) (100 / GameStage.minimumScrollDistance / 5) * 5;
        worldScale = Controls.newSlider(smallest, largest, 5, false);
        worldScale.setValue(worldScalePercent());
        TextraLabel worldPercent = Controls.newTextraLabel((int) worldScale.getValue() + "%");
        worldScale.addListener(new ChangeListener() {
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                worldPercent.setText((int) worldScale.getValue() + "%");
                // also fired when enter() shows a mouse-wheel zoom, which must not be rounded to a step
                if (worldScale.isDragging() || worldScale.getValue() == worldScalePercent())
                    return;
                Config.instance().getSettingData().worldZoom = 100f / worldScale.getValue();
                Config.instance().saveSettings();
            }
        });
        addSliderRow(localizer.getMessage("lblWorldScale"), worldScale, worldPercent);

        addSettingField(localizer.getMessage("lblDay") + " | " + localizer.getMessage("lblNight") + " " + localizer.getMessage("lblBackgroundImage"), Config.instance().getSettingData().dayNightBG, new ChangeListener() {
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                boolean value = ((CheckBox) actor).isChecked();
                Config.instance().getSettingData().dayNightBG = value;
                Config.instance().saveSettings();
                if (value) {
                    updateBG(true);
                }
            }
        });
        String off = localizer.getMessage("lblOff");
        String planeDefault = localizer.getMessage("lblPlaneDefault");
        String customSource = localizer.getMessage("lblCustomSource");
        boolean useCustomSource = Config.instance().isUsingCustomBattleBackgroundSource();
        String configuredSource = Config.instance().getCustomBattleBackgroundSource();
        SelectBox<String> backgroundSource = Controls.newComboBox();
        backgroundSource.setItems(off, planeDefault, customSource);
        backgroundSource.setSelected(!Config.instance().isExtraBattleBackgroundsEnabled()
                ? off : useCustomSource ? customSource : planeDefault);
        TextField backgroundSourceUrl = Controls.newTextField(configuredSource == null ? "" : configuredSource);
        addLabel(localizer.getMessage("lblBattleBackgrounds", Config.instance().getPlane()));
        settingGroup.add(backgroundSource).align(Align.right).pad(2);
        Cell<TextraLabel> backgroundUrlLabelCell = addLabel(localizer.getMessage("lblBattleBackgroundIndexUrl"));
        TextraLabel backgroundUrlLabel = backgroundUrlLabelCell.getActor();
        Cell<TextField> backgroundUrlCell = settingGroup.add(backgroundSourceUrl).align(Align.right).pad(2);
        // the hidden field still counts towards the list's width, and its default width is too wide for portrait
        if (!Forge.isLandscapeMode())
            backgroundUrlCell.width(120);
        Runnable updateBackgroundUrlVisibility = () -> {
            boolean custom = customSource.equals(backgroundSource.getSelected());
            backgroundUrlLabel.setVisible(custom);
            backgroundSourceUrl.setVisible(custom);
            backgroundUrlLabelCell.height(custom ? Value.prefHeight : Value.zero)
                    .padTop(custom ? 2 : 0).padBottom(custom ? 2 : 0)
                    .spaceTop(custom ? 5 : 0).spaceBottom(custom ? 5 : 0);
            backgroundUrlCell.height(custom ? Value.prefHeight : Value.zero)
                    .padTop(custom ? 2 : 0).padBottom(custom ? 2 : 0)
                    .spaceTop(custom ? 5 : 0).spaceBottom(custom ? 5 : 0);
            settingGroup.invalidateHierarchy();
        };
        updateBackgroundUrlVisibility.run();
        backgroundSource.addListener(new ChangeListener() {
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                boolean custom = customSource.equals(((SelectBox<?>) actor).getSelected());
                boolean enabled = !off.equals(backgroundSource.getSelected());
                updateBackgroundUrlVisibility.run();
                Config.instance().setExtraBattleBackgroundsEnabled(enabled);
                if (enabled) {
                    Config.instance().setUseCustomBattleBackgroundSource(custom);
                }
                Config.instance().saveSettings();
                AdventureBackgroundDownloader.cancel();
                FSkinTexture.invalidateAdventureTextures();
            }
        });
        backgroundSourceUrl.addListener(new ChangeListener() {
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                if (customSource.equals(backgroundSource.getSelected())) {
                    Config.instance().setBattleBackgroundSource(((TextField) actor).getText());
                    Config.instance().saveSettings();
                    AdventureBackgroundDownloader.cancel();
                }
            }
        });
        addSettingField(localizer.getMessage("lblDisableWinLose"), Config.instance().getSettingData().disableWinLose, new ChangeListener() {
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                Config.instance().getSettingData().disableWinLose = ((CheckBox) actor).isChecked();
                Config.instance().saveSettings();
            }
        });
        addSettingField(localizer.getMessage("lblDisableNotForSaleOverlay"),
                Config.instance().getSettingData().disableNotForSale, new ChangeListener() {
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                Config.instance().getSettingData().disableNotForSale = ((CheckBox) actor).isChecked();
                Config.instance().saveSettings();
            }
        });
        addSettingField(localizer.getMessage("lblShowShopOverlay"), Config.instance().getSettingData().showShopOverlay, new ChangeListener() {
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                Config.instance().getSettingData().showShopOverlay = ((CheckBox) actor).isChecked();
                Config.instance().saveSettings();
            }
        });
        addSettingField(localizer.getMessage("lblUseAllCardVariants"), Config.instance().getSettingData().useAllCardVariants, new ChangeListener() {
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                Config.instance().getSettingData().useAllCardVariants = ((CheckBox) actor).isChecked();
                Config.instance().saveSettings();
                RewardData.invalidateCardPool();
            }
        });
        addSettingField(localizer.getMessage("lblPreferEraMatchedTokenArt"), Config.instance().getSettingData().preferEraMatchedTokenArt, new ChangeListener() {
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                boolean enabled = ((CheckBox) actor).isChecked();
                Config.instance().getSettingData().preferEraMatchedTokenArt = enabled;
                forge.model.FModel.getMagicDb().getAllTokens().setPreferEraMatchedArt(enabled);
                Config.instance().saveSettings();
            }
        });
        TextraButton excludedSets = Controls.newTextButton(String.valueOf(FModel.getExcludedEditionCodes().size()));
        excludedSets.addListener(new ClickListener() {
            @Override
            public void clicked(InputEvent event, float x, float y) {
                Forge.switchScene(ExcludedSetsScene.getInstance(
                    () -> excludedSets.setText(String.valueOf(FModel.getExcludedEditionCodes().size()))));
            }
        });
        addLabel(localizer.getMessage("lblExcludedSets"));
        settingGroup.add(excludedSets).align(Align.right).pad(2);
        addSettingField(localizer.getMessage("lblGenerateLDADecks"), Config.instance().getSettingData().generateLDADecks, new ChangeListener() {
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                Config.instance().getSettingData().generateLDADecks = ((CheckBox) actor).isChecked();
                Config.instance().saveSettings();
            }
        });
        addSettingField(localizer.getMessage("lbldisableCrackedItems"), Config.instance().getSettingData().disableCrackedItems, new ChangeListener() {
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                Config.instance().getSettingData().disableCrackedItems = ((CheckBox) actor).isChecked();
                Config.instance().saveSettings();
            }
        });
        addSettingField(localizer.getMessage("lblBindEquipmentLoadoutsToDecks"), Config.instance().getSettingData().bindEquipmentLoadoutsToDecks, new ChangeListener() {
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                Config.instance().getSettingData().bindEquipmentLoadoutsToDecks = ((CheckBox) actor).isChecked();
                Config.instance().saveSettings();
            }
        });
        addSettingField(localizer.getMessage("lblDrawChevronsToHiddenEnemiesInClearQuest"), Config.instance().getSettingData().drawChevronsToHiddenEnemiesInClearQuest, new ChangeListener() {
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                Config.instance().getSettingData().drawChevronsToHiddenEnemiesInClearQuest = ((CheckBox) actor).isChecked();
                Config.instance().saveSettings();
            }
        });
        CheckBox cbAnte = addCheckBox(localizer.getMessage("cbAnte"), ForgePreferences.FPref.UI_ANTE);
        CheckBox cbAnteMatchRarity = addCheckBox(localizer.getMessage("cbAnteMatchRarity"), ForgePreferences.FPref.UI_ANTE_MATCH_RARITY);
        CheckBox cbAnteIncludeBasicLands = addCheckBox(localizer.getMessage("cbAnteIncludeBasicLands"), ForgePreferences.FPref.UI_ANTE_INCLUDE_BASIC_LANDS);
        boolean anteEnabled = FModel.getPreferences().getPrefBoolean(ForgePreferences.FPref.UI_ANTE);
        cbAnteMatchRarity.setDisabled(!anteEnabled);
        cbAnteIncludeBasicLands.setDisabled(!anteEnabled);
        cbAnte.addListener(new ChangeListener() {
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                boolean enabled = ((CheckBox) actor).isChecked();
                cbAnteMatchRarity.setDisabled(!enabled);
                cbAnteIncludeBasicLands.setDisabled(!enabled);
                RewardData.invalidateCardPool();
            }
        });
        addCheckBox(localizer.getMessage("lblPromptAutoSell"), ForgePreferences.FPref.PROMPT_FOR_AUTOSELL);
        addCheckBox(localizer.getMessage("lblAutoSellVariantsCommander"), ForgePreferences.FPref.ADV_COMMANDER_AUTOSELL_VARIANT);
        addCheckBox(localizer.getMessage("lblShowCardPriceRewardScreen"), ForgePreferences.FPref.ADV_DISPLAY_PRICE_IN_REWARD_SCREEN);
        addCheckBox(localizer.getMessage("lblVibrateOnEnemyEncounter"), ForgePreferences.FPref.UI_VIBRATE_ON_ENEMY_ENCOUNTER);
        addCheckBox(localizer.getMessage("lblVibrateOnAdventureReward"), ForgePreferences.FPref.UI_VIBRATE_ON_ADVENTURE_REWARD);
        addCheckBox(localizer.getMessage("lblVibrateOnShopAction"), ForgePreferences.FPref.UI_VIBRATE_ON_SHOP_ACTION);

        settingGroup.row();
    }


    public boolean back() {
        GuiBase.setAdventureCacheDirectory(Config.instance().getCachePrefix());
        FSkinTexture.invalidateAdventureTextures();
        AdventureBackgroundDownloader.start();
        Forge.switchToLast();
        return true;
    }

    private void addInputField(String name, ForgePreferences.FPref pref) {
        TextField box = Controls.newTextField("");
        box.setText(FModel.getPreferences().getPref(pref));
        box.addListener(new ChangeListener() {
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                FModel.getPreferences().setPref(pref, ((TextField) actor).getText());
                FModel.getPreferences().save();
            }
        });

        addLabel(name);
        settingGroup.add(box).align(Align.right);
    }

    private CheckBox addCheckBox(String name, ForgePreferences.FPref pref) {
        return addCheckBox(name, pref, null);
    }

    private CheckBox addCheckBox(String name, ForgePreferences.FPref pref, Runnable runnable) {
        CheckBox box = Controls.newCheckBox("");
        box.setChecked(FModel.getPreferences().getPrefBoolean(pref));
        box.addListener(new ChangeListener() {
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                FModel.getPreferences().setPref(pref, ((CheckBox) actor).isChecked());
                FModel.getPreferences().save();
                if (runnable != null)
                    runnable.run();
            }
        });

        addLabel(name);
        settingGroup.add(box).align(Align.right);
        return box;
    }

    private CheckBox addSettingField(String name, boolean value, ChangeListener change) {
        CheckBox box = Controls.newCheckBox("");
        box.setChecked(value);
        box.addListener(change);
        addLabel(name);
        settingGroup.add(box).align(Align.right);
        return box;
    }

    private void addSettingField(String name, int value, ChangeListener change) {
        TextField text = Controls.newTextField(String.valueOf(value));
        text.setTextFieldFilter((textField, c) -> Character.isDigit(c));
        text.addListener(change);
        addLabel(name);
        settingGroup.add(text).align(Align.right);
    }

    private static int worldScalePercent() {
        return Math.round(100 / GameStage.getWorldZoom() / 5) * 5;
    }

    private void addSliderRow(String name, Slider slider, TextraLabel value) {
        // a vertical drift would let the settings pane take the drag over, ending it before the button is released
        slider.addListener(new InputListener() {
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, int button) {
                event.stop();
                return false;
            }
        });
        addLabel(name);
        Table row = new Table();
        row.add(slider).width(90);
        row.add(value).padLeft(4).width(28);
        settingGroup.add(row).align(Align.right).pad(2);
    }

    Cell<TextraLabel> addLabel(String name) {
        TextraLabel label = Controls.newTextraLabel(name);
        label.setWrap(true);
        settingGroup.row().space(5);
        int w = Forge.isLandscapeMode() ? 160 : 80;
        return settingGroup.add(label).align(Align.left).pad(2, 2, 2, 5).width(w).expand();
    }

    private void restartForge() {
        Localizer localizer = Forge.getLocalizer();
        if (restartDialog == null) {
            restartDialog = createGenericDialog("",
                    localizer.getMessage("lblAreYouSureYouWishRestartForge"),
                    localizer.getMessage("lblOK"),
                    localizer.getMessage("lblAbort"), () -> {
                        Forge.restart(true);
                        removeDialog();
                    }, this::removeDialog);
        }
        showDialog(restartDialog);
    }

    private static SettingsScene object;

    public static SettingsScene instance() {
        if (object == null)
            object = new SettingsScene();
        return object;
    }


    @Override
    public void dispose() {
        if (stage != null)
            stage.dispose();
    }

}
