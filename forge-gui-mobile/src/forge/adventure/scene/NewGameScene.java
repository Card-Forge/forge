package forge.adventure.scene;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.InputEvent;
import com.badlogic.gdx.scenes.scene2d.Touchable;
import com.badlogic.gdx.scenes.scene2d.ui.Dialog;
import com.badlogic.gdx.scenes.scene2d.ui.Image;
import com.badlogic.gdx.scenes.scene2d.ui.ImageButton;
import com.badlogic.gdx.scenes.scene2d.ui.ScrollPane;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import com.badlogic.gdx.scenes.scene2d.ui.TextField;
import com.badlogic.gdx.scenes.scene2d.utils.ChangeListener;
import com.badlogic.gdx.scenes.scene2d.utils.ClickListener;
import com.badlogic.gdx.scenes.scene2d.utils.TextureRegionDrawable;
import com.badlogic.gdx.utils.Array;

import com.github.tommyettinger.textra.TextraButton;
import com.github.tommyettinger.textra.TextraLabel;
import com.github.tommyettinger.textra.TypingLabel;
import forge.Forge;
import forge.adventure.data.ModifierData;
import forge.adventure.data.DialogData;
import forge.adventure.data.DifficultyData;
import forge.adventure.data.HeroListData;
import forge.adventure.player.AdventurePlayer;
import forge.adventure.stage.WorldStage;
import forge.adventure.util.*;
import forge.adventure.world.WorldSave;
import forge.card.CardEdition;
import forge.card.ColorSet;
import forge.deck.DeckProxy;
import forge.localinstance.properties.ForgePreferences;
import forge.model.FModel;
import forge.player.GamePlayerUtil;
import forge.screens.TransitionScreen;
import forge.sound.SoundSystem;
import forge.util.Localizer;
import forge.util.NameGenerator;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;

/**
 * NewGame scene that contains the character creation
 */
public class NewGameScene extends MenuScene {

    TextField selectedName;
    ColorSet[] colorIds;
    CardEdition[] editionIds;
    private final Image avatarImage;
    private int avatarIndex = 0;
    private final Selector race;
    private final Selector colorId;
    private final Selector gender;
    private final Selector mode;
    private final Selector difficulty;
    private final Selector starterEdition;
    private final TextraLabel starterEditionLabel;
    private final Array<String> custom;
    private final TextraLabel colorLabel;
    private final ImageButton difficultyHelp;
    private DialogData difficultySummary;
    private final ImageButton modeHelp;
    private DialogData modeSummary;
    private final Random rand = new Random();
    private String originalEditionLabelText;
    private Array<String> originalEditionNames;

    private final Array<AdventureModes> modes = new Array<>();
    private final TextraButton modifiersButton;
    private final Map<String, String> chosenModifiers = new LinkedHashMap<>(); //Modifier names and their settings.

    private NewGameScene() {
        super(Forge.isLandscapeMode() ? "ui/new_game.json" : "ui/new_game_portrait.json");
        gender = ui.findActor("gender");
        selectedName = ui.findActor("nameField");
        generateName();
        avatarImage = ui.findActor("avatarPreview");
        mode = ui.findActor("mode");
        modeHelp = ui.findActor("modeHelp");
        colorLabel = ui.findActor("colorIdL");
        String colorIdLabel = colorLabel.storedText;
        String deckLabel = "[BLACK]" + Forge.getLocalizer().getMessage("lblDeck") + ":";
        custom = new Array<>();
        colorId = ui.findActor("colorId");
        String[] colorSet = Config.instance().colorIds();
        String[] colorIdNames = Config.instance().colorIdNames();
        colorIds = new ColorSet[colorSet.length];
        for (int i = 0; i < colorIds.length; i++)
            colorIds[i] = ColorSet.fromNames(colorSet[i].toCharArray());
        Array<String> colorNames = new Array<>(colorIds.length);
        for (String idName : colorIdNames)
            colorNames.add(UIActor.localize(idName));
        colorId.setTextList(colorNames);

        for (DifficultyData diff : Config.instance().getConfigData().difficulties)//check first difficulty if exists
        {
            if (diff.starterDecks != null) {
                modes.add(AdventureModes.Standard);
                AdventureModes.Standard.setSelectionName(colorIdLabel);
                AdventureModes.Standard.setModes(colorNames);
            }

            if (diff.constructedStarterDecks != null) {
                modes.add(AdventureModes.Constructed);
                AdventureModes.Constructed.setSelectionName(colorIdLabel);
                AdventureModes.Constructed.setModes(colorNames);
            }
            if (diff.pileDecks != null) {
                modes.add(AdventureModes.Pile);
                AdventureModes.Pile.setSelectionName(colorIdLabel);
                AdventureModes.Pile.setModes(colorNames);
            }
            if (diff.commanderDecks != null) {
                modes.add(AdventureModes.Commander);
                AdventureModes.Commander.setSelectionName(colorIdLabel);
                AdventureModes.Commander.setModes(colorNames);
            }
            break;
        }

        starterEdition = ui.findActor("starterEdition");
        starterEditionLabel = ui.findActor("starterEditionL");
        originalEditionLabelText = starterEditionLabel.storedText;
        String[] starterEditions = Config.instance().starterEditions();
        String[] starterEditionNames = Config.instance().starterEditionNames();
        editionIds = new CardEdition[starterEditions.length];
        for (int i = 0; i < editionIds.length; i++)
            editionIds[i] = FModel.getMagicDb().getEditions().get(starterEditions[i]);
        originalEditionNames = new Array<>(editionIds.length);
        for (String editionName : starterEditionNames)
            originalEditionNames.add(UIActor.localize(editionName));
        starterEdition.setTextList(originalEditionNames);

        // Precon mode: deck names in colorId, set filter in starterEdition
        if (Config.instance().hasPreconDecks()) {
            modes.add(AdventureModes.Precon);
            AdventureModes.Precon.setSelectionName(deckLabel);
            AdventureModes.Precon.setModes(Config.instance().filterPreconDecks(0));
        }

        if (Config.instance().hasCommanderPreconDecks()) {
            modes.add(AdventureModes.CommanderPrecon);
            AdventureModes.CommanderPrecon.setSelectionName(deckLabel);
            AdventureModes.CommanderPrecon.setModes(Config.instance().filterCommanderPreconDecks(0));
        }

        modes.add(AdventureModes.Chaos);
        AdventureModes.Chaos.setSelectionName(deckLabel);
        AdventureModes.Chaos.setModes(new Array<>(new String[]{Forge.getLocalizer().getMessage("lblRandomDeck")}));
        for (DeckProxy deckProxy : DeckProxy.getAllCustomStarterDecks())
            custom.add(deckProxy.getName().replace("[", "[[")); // Textra reads square brackets as markup
        if (!custom.isEmpty()) {
            modes.add(AdventureModes.Custom);
            AdventureModes.Custom.setSelectionName(deckLabel);
            AdventureModes.Custom.setModes(custom);
        }

        String[] modeNames = new String[modes.size];
        int constructedIndex = -1;

        for (int i = 0; i < modes.size; i++) {
            modeNames[i] = modes.get(i).getName();
            if (modes.get(i) == AdventureModes.Constructed) {
                constructedIndex = i;
            }
        }

        mode.setTextList(modeNames);
        mode.setCurrentIndex(constructedIndex != -1 ? constructedIndex : 0);

        AdventureModes initialMode = modes.get(mode.getCurrentIndex());
        updateModeSelectionState(initialMode);

        gender.setTextList(new String[]{Forge.getLocalizer().getMessage("lblMale") + "[%120][CYAN] \u2642",
                Forge.getLocalizer().getMessage("lblFemale") + "[%120][MAGENTA] \u2640"});
        gender.addListener(new ClickListener() {
            @Override
            public void clicked(InputEvent event, float x, float y) {
                nameTT = 0.8f;
                super.clicked(event, x, y);
            }
        });
        gender.addListener(event -> NewGameScene.this.updateAvatar());

        mode.addListener(new ChangeListener() {
            @Override
            public void changed(ChangeEvent changeEvent, Actor actor) {
                updateModeSelectionState(modes.get(mode.getCurrentIndex()));
            }
        });
        starterEdition.addListener(new ChangeListener() {
            @Override
            public void changed(ChangeEvent changeEvent, Actor actor) {
                AdventureModes smode = modes.get(mode.getCurrentIndex());
                if (smode == AdventureModes.Precon) {
                    colorId.setTextList(Config.instance().filterPreconDecks(starterEdition.getCurrentIndex()));
                } else if (smode == AdventureModes.CommanderPrecon) {
                    colorId.setTextList(Config.instance().filterCommanderPreconDecks(starterEdition.getCurrentIndex()));
                }
            }
        });
        race = ui.findActor("race");
        race.addListener(new ClickListener() {
            @Override
            public void clicked(InputEvent event, float x, float y) {
                avatarTT = 0.7f;
                super.clicked(event, x, y);
            }
        });
        race.addListener(event -> NewGameScene.this.updateAvatar());
        race.setTextList(HeroListData.instance().getRaces());
        difficulty = ui.findActor("difficulty");
        difficultyHelp = ui.findActor("difficultyHelp");

        Array<String> diffList = new Array<>(colorIds.length);
        int i = 0;
        int startingDifficulty = 0;
        for (DifficultyData diff : Config.instance().getConfigData().difficulties) {
            if (diff.startingDifficulty)
                startingDifficulty = i;
            diffList.add(Forge.getLocalizer().getMessageorUseDefault("lbl" + diff.name, diff.name));
            i++;
        }
        difficulty.setTextList(diffList);
        difficulty.setCurrentIndex(startingDifficulty);

        generateAvatar();
        gender.setCurrentIndex(rand.nextInt());
        colorId.setCurrentIndex(rand.nextInt());
        race.setCurrentIndex(rand.nextInt());
        ui.onButtonPress("back", NewGameScene.this::back);
        ui.onButtonPress("start", NewGameScene.this::start);
        ui.onButtonPress("leftAvatar", NewGameScene.this::leftAvatar);
        ui.onButtonPress("rightAvatar", NewGameScene.this::rightAvatar);
        difficultyHelp.addListener(new ClickListener() {
            public void clicked(InputEvent e, float x, float y) {
                showDifficultyHelp();
            }
        });
        modeHelp.addListener(new ClickListener() {
            public void clicked(InputEvent e, float x, float y) {
                showModeHelp();
            }
        });
        modifiersButton = ui.findActor("modifiers");
        ModifierData[] modifiers = Config.instance().getConfigData().modifiers;
        modifiersButton.setVisible(modifiers != null && modifiers.length > 0);
        ui.onButtonPress("modifiers", NewGameScene.this::showModifiers);
        updateModifiersButton();
    }

    // class field
    private RewardActor previewActor;

    private static NewGameScene object;

    public static NewGameScene instance() {
        if (object == null)
            object = new NewGameScene();
        return object;
    }

    float avatarT = 1f, avatarTT = 1f;
    float nameT = 1f, nameTT = 1f;

    @Override
    public void act(float delta) {
        super.act(delta);
        if (avatarT > avatarTT) {
            avatarTT += (delta / 0.5f);
            generateAvatar();
        } else {
            avatarTT = avatarT;
        }
        if (nameT > nameTT) {
            nameTT += (delta / 0.5f);
            generateName();
        } else {
            nameTT = nameT;
        }
    }

    private void generateAvatar() {
        avatarIndex = rand.nextInt();
        updateAvatar();
    }

    private void generateName() {
        //gender should be either Male or Female
        String val = gender.getCurrentIndex() > 0 ? "Female" : "Male";
        selectedName.setText(NameGenerator.getRandomName(val, "Any", ""));
    }

    private void updateModeSelectionState(AdventureModes selectedMode) {
        colorLabel.setText(selectedMode.getSelectionName());
        boolean showEdition = selectedMode.usesStarterEditionSelector();
        starterEdition.setVisible(showEdition);
        starterEditionLabel.setVisible(showEdition);

        if (selectedMode == AdventureModes.Precon) {
            starterEdition.setTextList(Config.instance().getPreconSetNames());
            starterEditionLabel.setText("[BLACK]" + Forge.getLocalizer().getMessageorUseDefault("lblEdition", "Edition") + ":");
            colorId.setTextList(Config.instance().filterPreconDecks(starterEdition.getCurrentIndex()));
        } else if (selectedMode == AdventureModes.CommanderPrecon) {
            starterEdition.setTextList(Config.instance().getCommanderPreconSetNames());
            starterEditionLabel.setText("[BLACK]" + Forge.getLocalizer().getMessageorUseDefault("lblEdition", "Edition") + ":");
            colorId.setTextList(Config.instance().filterCommanderPreconDecks(starterEdition.getCurrentIndex()));
        } else if (selectedMode == AdventureModes.Standard) {
            starterEditionLabel.setText(originalEditionLabelText);
            starterEdition.setTextList(originalEditionNames);
            colorId.setTextList(selectedMode.getModes());
        } else {
            colorId.setTextList(selectedMode.getModes());
        }
    }

    private ColorSet getStartingColor() {
        AdventureModes currentMode = modes.get(mode.getCurrentIndex());
        if (currentMode.usesFolderDeckPicker() || currentMode == AdventureModes.Chaos) {
            return ColorSet.fromNames("W".toCharArray());
        }
        if (currentMode == AdventureModes.Custom) {
            return colorIds[0];
        }
        int idx = colorId.getCurrentIndex();
        return colorIds[idx < colorIds.length ? idx : 0];
    }

    private CardEdition getStartingEdition() {
        AdventureModes currentMode = modes.get(mode.getCurrentIndex());
        if (currentMode == AdventureModes.Standard && editionIds.length > 0) {
            int idx = starterEdition.getCurrentIndex();
            return editionIds[idx < editionIds.length ? idx : 0];
        }
        return editionIds.length > 0 ? editionIds[0] : null;
    }

    boolean started = false;

    public boolean start() {
        if (started)
            return true;
        started = true;
        if (selectedName.getText().isEmpty()) {
            generateName();
        }
        Runnable runnable = () -> {
            started = false;
            //FModel.getPreferences().setPref(ForgePreferences.FPref.UI_ENABLE_MUSIC, false);
            WorldSave.generateNewWorld(selectedName.getText(),
                    gender.getCurrentIndex() == 0,
                    race.getCurrentIndex(),
                    avatarIndex,
                    getStartingColor(),
                    Config.instance().getConfigData().difficulties[difficulty.getCurrentIndex()],
                    modes.get(mode.getCurrentIndex()), colorId.getCurrentIndex(),
                    getStartingEdition(), 0);
            AdventurePlayer.current().setModifiers(chosenModifiers);
            GamePlayerUtil.getGuiPlayer().setName(selectedName.getText());
            SoundSystem.instance.changeBackgroundTrack();
            WorldStage.getInstance().enterSpawnPOI();
            if (AdventurePlayer.current().getQuests().stream().noneMatch(q -> q.getID() == 28)) {
                AdventurePlayer.current().addQuest("28", true); //Temporary link to Shandalar main questline
            }
            Forge.switchScene(GameScene.instance());
        };
        Forge.setTransitionScreen(new TransitionScreen(runnable, null, false, true, Forge.getLocalizer().getMessage("lblGeneratingWorld")));
        return true;
    }

    public boolean back() {
        Forge.switchScene(StartScene.instance());
        return true;
    }


    private void rightAvatar() {

        avatarIndex++;
        updateAvatar();
    }

    private void leftAvatar() {
        avatarIndex--;
        updateAvatar();
    }

    private boolean updateAvatar() {
        avatarImage.setDrawable(new TextureRegionDrawable(HeroListData.instance().getAvatar(race.getCurrentIndex(), gender.getCurrentIndex() != 0, avatarIndex)));
        return false;
    }


    @Override
    public void enter() {
        updateAvatar();
        if (Forge.createNewAdventureMap) {
            FModel.getPreferences().setPref(ForgePreferences.FPref.UI_ENABLE_MUSIC, false);
            WorldSave.generateNewWorld(selectedName.getText(),
                    gender.getCurrentIndex() == 0,
                    race.getCurrentIndex(),
                    avatarIndex,
                    getStartingColor(),
                    Config.instance().getConfigData().difficulties[difficulty.getCurrentIndex()],
                    modes.get(mode.getCurrentIndex()), colorId.getCurrentIndex(),
                    getStartingEdition(), 0);
            GamePlayerUtil.getGuiPlayer().setName(selectedName.getText());
            Forge.switchScene(GameScene.instance());
        }

        unselectActors();
        super.enter();
    }

    private void updateModifiersButton() {
        Localizer localizer = Forge.getLocalizer();
        String label = "[+ChallengeCoin] " + localizer.getMessage("lblModifiers");
        if (!chosenModifiers.isEmpty())
            label += " (" + chosenModifiers.size() + ")";
        modifiersButton.setText(label);
    }

    /** Edits a copy of the chosen modifiers, kept only when the player presses OK. */
    private void showModifiers() {
        Localizer localizer = Forge.getLocalizer();
        Map<String, String> edited = new LinkedHashMap<>(chosenModifiers);
        boolean portrait = stage.getHeight() > stage.getWidth();
        float width = Math.min(330, stage.getWidth() - 40);
        float textWidth = width - 79;
        Table rows = new Table();
        rows.top().padRight(9);
        for (ModifierData modifier : Config.instance().getConfigData().modifiers) {
            rows.add(divider()).colspan(3).growX().row();
            //A setting survives turning the modifier off and on again while the dialog is open.
            String[] value = {chosenModifiers.getOrDefault(modifier.name, modifier.defaultValue(getStartingColor()))};
            Actor setting = modifierSetting(modifier, value, edited);
            TextraButton toggle = Controls.newTextButton("");
            Runnable showState = () -> {
                boolean on = edited.containsKey(modifier.name);
                toggle.setStyle(Controls.getTextButtonStyle(on ? "goldframe" : "default"));
                toggle.setText(on ? "[GOLD]" + localizer.getMessage("lblOn") : localizer.getMessage("lblOff"));
                if (setting != null) {
                    setting.getColor().a = on ? 1f : 0.4f;
                    setting.setTouchable(on ? Touchable.enabled : Touchable.disabled);
                }
            };
            toggle.addListener(new ClickListener() {
                @Override
                public void clicked(InputEvent event, float x, float y) {
                    if (edited.containsKey(modifier.name))
                        edited.remove(modifier.name);
                    else
                        edited.put(modifier.name, value[0]);
                    showState.run();
                }
            });
            showState.run();
            Table text = new Table();
            text.defaults().left();
            text.add(Controls.newTextraLabel(modifier.name)).row();
            if (modifier.description != null)
                text.add(wrappedLabel("[#A9A5C2]" + modifier.description, textWidth)).width(textWidth).row();
            if (setting != null)
                text.add(setting).padTop(2).padBottom(4).row();
            rows.add(Controls.newTextraLabel(modifier.icon == null ? "" : "[+" + modifier.icon + "]")).width(20).padRight(4);
            rows.add(text).width(textWidth).left().padTop(2).padBottom(3);
            rows.add(toggle).width(36).height(18).padLeft(4).padRight(6).row();
        }
        Dialog dialog = Controls.newDialog("");
        dialog.setBackground(Controls.getSkin().getDrawable("TenPatchGold"));
        dialog.pad(6, 12, 6, 12);
        dialog.getButtonTable().padTop(4);
        dialog.getContentTable().defaults().left();
        dialog.getContentTable().add(Controls.newTextraLabel("[+ChallengeCoin] " + localizer.getMessage("lblModifiers"))).row();
        String intro = "[#A9A5C2]" + localizer.getMessage("lblModifiersIntro");
        dialog.getContentTable().add(portrait ? wrappedLabel(intro, width - 10) : Controls.newTextraLabel(intro)).width(width - 10).padTop(2).row();
        ScrollPane scroll = new ScrollPane(rows, RewardScene.thinScrollBarStyle());
        scroll.setScrollingDisabled(true, false);
        scroll.setFadeScrollBars(false);
        dialog.getContentTable().add(scroll).width(width).height(Math.min(rows.getPrefHeight(), stage.getHeight() - (portrait ? 170 : 116))).padTop(2).row();
        dialog.getContentTable().add(new RewardScene.MoreArrow(scroll)).center().padTop(4);
        dialog.getButtonTable().add(Controls.newTextButton(localizer.getMessage("lblCancel"), this::removeDialog, "goldframe")).width(70).height(24).padRight(8);
        dialog.getButtonTable().add(Controls.newTextButton(localizer.getMessage("lblOK"), () -> {
            chosenModifiers.clear();
            chosenModifiers.putAll(edited);
            updateModifiersButton();
            removeDialog();
        }, "goldframe")).width(70).height(24);
        showDialog(dialog);
        stage.setScrollFocus(scroll);
    }

    private static Image divider() {
        Image line = new Image(Controls.getSkin().newDrawable("white-pixel", new Color(1f, 1f, 1f, 0.12f)));
        line.setHeight(1);
        return line;
    }

    /** @return the control for a modifier's setting, or null when it has none */
    private Actor modifierSetting(ModifierData modifier, String[] value, Map<String, String> edited) {
        if (modifier.type == ModifierData.Type.RarityLimit) {
            Selector choice = new Selector();
            String[] names = new String[ModifierData.RARITIES.length];
            int current = 0;
            for (int i = 0; i < names.length; i++) {
                names[i] = ModifierData.RARITIES[i].name();
                if (names[i].equals(value[0]))
                    current = i;
            }
            choice.setTextList(names);
            choice.setCurrentIndex(current);
            choice.addListener(new ChangeListener() {
                @Override
                public void changed(ChangeEvent event, Actor actor) {
                    value[0] = names[choice.getCurrentIndex()];
                    if (edited.containsKey(modifier.name))
                        edited.put(modifier.name, value[0]);
                }
            });
            choice.setSize(120, 16);
            Table holder = new Table();
            holder.add(choice).width(120).height(16);
            return holder;
        }
        if (modifier.type == ModifierData.Type.ColorLimit) {
            Table colors = new Table();
            for (char color : "WUBRG".toCharArray()) {
                String colorName = String.valueOf(color);
                TextraButton toggle = Controls.newTextButton("[+" + colorName + "]");
                toggle.getColor().a = value[0].contains(colorName) ? 1f : 0.35f;
                toggle.addListener(new ClickListener() {
                    @Override
                    public void clicked(InputEvent event, float x, float y) {
                        value[0] = value[0].contains(colorName) ? value[0].replace(colorName, "")
                                : ColorSet.fromNames((value[0] + colorName).toCharArray()).toString();
                        toggle.getColor().a = value[0].contains(colorName) ? 1f : 0.35f;
                        if (edited.containsKey(modifier.name))
                            edited.put(modifier.name, value[0]);
                    }
                });
                colors.add(toggle).size(16).padRight(1);
            }
            return colors;
        }
        return null;
    }

    private static TypingLabel wrappedLabel(String text, float width) {
        TypingLabel label = Controls.newTypingLabel(text);
        label.skipToTheEnd();
        label.setWrap(true);
        label.setWidth(width);
        label.layout();
        return label;
    }

    private void showDifficultyHelp() {
        Localizer localizer = Forge.getLocalizer();
        DifficultyData selectedDifficulty = Config.instance().getConfigData().difficulties[difficulty.getCurrentIndex()];
        boolean enableGeneticAI = Config.instance().getConfigData().enableGeneticAI;
        String startingEquipment = selectedDifficulty.startItems == null || selectedDifficulty.startItems.length == 0
                ? localizer.getMessage("lblNone")
                : String.join(", ", selectedDifficulty.startItems);

        difficultySummary = new DialogData();
        difficultySummary.name = localizer.getMessage("lblSummary");
        switch (selectedDifficulty.name) {
            case "Easy":
                difficultySummary.text = localizer.getMessage("advDifficultySummaryEasy", selectedDifficulty.name, startingEquipment);
                break;
            case "Normal":
                difficultySummary.text = localizer.getMessage("advDifficultySummaryNormal", selectedDifficulty.name, startingEquipment);
                break;
            case "Hard":
                if (enableGeneticAI) {
                    difficultySummary.text = localizer.getMessage("advDifficultySummaryHardGenetic", selectedDifficulty.name, startingEquipment);
                } else {
                    difficultySummary.text = localizer.getMessage("advDifficultySummaryHard", selectedDifficulty.name, startingEquipment);
                }
                break;
            case "Insane":
                difficultySummary.text = localizer.getMessage("advDifficultySummaryInsane", selectedDifficulty.name, startingEquipment);
                break;
            default:
                difficultySummary.text = localizer.getMessage("advDifficultySummaryCustom");
                break;
        }


        DialogData dismiss = new DialogData();
        dismiss.name = localizer.getMessage("lblOK");

        DialogData matchImpacts = new DialogData();
        matchImpacts.text = localizer.getMessage("advDifficultyMatchImpacts", selectedDifficulty.name, selectedDifficulty.startingLife, (int) (selectedDifficulty.enemyLifeFactor * 100), (int) (selectedDifficulty.goldLoss * 100), (int) (selectedDifficulty.lifeLoss * 100));
        matchImpacts.name = localizer.getMessage("lblDuels");

        DialogData economyImpacts = new DialogData();
        economyImpacts.text = localizer.getMessage("advDifficultyEconomyImpacts", selectedDifficulty.name, selectedDifficulty.startingMoney, selectedDifficulty.startingShards, (int) (selectedDifficulty.sellFactor * 100), (int) (selectedDifficulty.shardSellRatio * 100), (int) (selectedDifficulty.rewardMaxFactor * 100));
        economyImpacts.name = localizer.getMessage("lblEconomy");

        difficultySummary.options = new DialogData[3];
        difficultySummary.options[0] = matchImpacts;
        difficultySummary.options[1] = economyImpacts;
        difficultySummary.options[2] = dismiss;
        matchImpacts.options = new DialogData[3];
        matchImpacts.options[0] = difficultySummary;
        matchImpacts.options[1] = economyImpacts;
        matchImpacts.options[2] = dismiss;
        economyImpacts.options = new DialogData[3];
        economyImpacts.options[0] = difficultySummary;
        economyImpacts.options[1] = matchImpacts;
        economyImpacts.options[2] = dismiss;

        loadDialog(difficultySummary);
    }

    private void showModeHelp() {

        Localizer localizer = Forge.getLocalizer();
        AdventureModes selectedMode = modes.get(mode.getCurrentIndex());
        DifficultyData selectedDifficulty = Config.instance().getConfigData().difficulties[difficulty.getCurrentIndex()];
        boolean enableGeneticAI = Config.instance().getConfigData().enableGeneticAI;

        modeSummary = new DialogData();
        modeSummary.name = localizer.getMessage("lblSummary");

        StringBuilder summaryText = new StringBuilder();
        switch (selectedMode) {
            case Standard:
                summaryText.append(localizer.getMessage("advModeStandardSummary"));
                switch (selectedDifficulty.name) {
                    case "Easy":
                        summaryText.append(localizer.getMessage("advDiffEasyStandard"));
                        break;
                    case "Normal":
                        summaryText.append(localizer.getMessage("advDiffNormalStandard"));
                        break;
                    case "Hard":
                        summaryText.append(localizer.getMessage("advDiffHardStandard"));
                        break;
                    case "Insane":
                        summaryText.append(localizer.getMessage("advDiffInsaneStandard"));
                        break;
                    default:
                        difficultySummary.text = localizer.getMessage("advCannotDetermineStarterDeck");
                        break;
                }
                break;
            case Constructed:
                summaryText.append(localizer.getMessage("advModeConstructedSummary"));
                switch (selectedDifficulty.name) {
                    case "Easy":
                        summaryText.append(localizer.getMessage("advDiffEasyConstructed"));
                        break;
                    case "Normal":
                        summaryText.append(localizer.getMessage("advDiffNormalConstructed"));
                        break;
                    case "Hard":
                        summaryText.append(localizer.getMessage("advDiffHardConstructed"));
                        break;
                    case "Insane":
                        summaryText.append(localizer.getMessage("advDiffInsaneConstructed"));
                        break;
                    default:
                        difficultySummary.text = localizer.getMessage("advCannotDetermineStarterDeck");
                        break;
                }
                break;
            case Pile:
                summaryText.append(localizer.getMessage("advModePileSummary"));
                switch (selectedDifficulty.name) {
                    case "Easy":
                        summaryText.append(localizer.getMessage("advDiffEasyPile"));
                        break;
                    case "Normal":
                        summaryText.append(localizer.getMessage("advDiffNormalPile"));
                        break;
                    case "Hard":
                        summaryText.append(localizer.getMessage("advDiffHardPile"));
                        summaryText.append(localizer.getMessage("advPileLessRareReward"));
                        break;
                    case "Insane":
                        summaryText.append(localizer.getMessage("advDiffInsanePile"));
                        summaryText.append(localizer.getMessage("advPileLessRareReward"));
                        break;
                    default:
                        difficultySummary.text = localizer.getMessage("advCannotDetermineStarterDeck");
                        break;
                }
                break;
            case Chaos:
                summaryText.append(localizer.getMessage("advModeChaosSummary"));
                break;
            case Custom:
                if (enableGeneticAI) {
                    summaryText.append(localizer.getMessage("advModeCustomGeneticSummary"));
                } else {
                    summaryText.append(localizer.getMessage("advModeCustomSummary"));
                }
                break;
            case Precon:
                summaryText.append(localizer.getMessage("advModePreconSummary"));
                break;
            case Commander:
                summaryText.append(localizer.getMessage("advModeCommanderSummary"));
                break;
            case CommanderPrecon:
                summaryText.append(localizer.getMessage("advModeCommanderPreconSummary"));
                break;
            default:
                summaryText.append(localizer.getMessage("advNoModeSummaryAvailable"));
                break;
        }

        DialogData dismiss = new DialogData();
        dismiss.name = localizer.getMessage("lblOK");
        modeSummary.text = summaryText.toString();
        modeSummary.options = new DialogData[1];
        modeSummary.options[0] = dismiss;
        loadDialog(modeSummary);
    }
}
