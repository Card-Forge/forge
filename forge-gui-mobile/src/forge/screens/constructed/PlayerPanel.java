package forge.screens.constructed;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import org.apache.commons.lang3.StringUtils;

import com.badlogic.gdx.utils.Align;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;

import forge.Forge;
import forge.Graphics;
import forge.ai.AIOption;
import forge.assets.FSkin;
import forge.assets.FSkinFont;
import forge.assets.FSkinImage;
import forge.assets.FTextureRegionImage;
import forge.card.CardSleeveImage;
import forge.deck.CommanderOptions;
import forge.deck.CommanderPicks;
import forge.deck.Deck;
import forge.deck.DeckFormat;
import forge.deck.DeckProxy;
import forge.deck.DeckType;
import forge.deck.FDeckChooser;
import forge.deck.FVanguardChooser;
import forge.game.GameType;
import forge.gamemodes.match.GameLobby;
import forge.gamemodes.match.LobbySlot;
import forge.gamemodes.match.LobbySlotType;
import forge.gamemodes.net.event.UpdateLobbyPlayerEvent;
import forge.item.PaperCard;
import forge.itemmanager.CardManager;
import forge.itemmanager.DeckManager;
import forge.localinstance.properties.ForgePreferences;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.toolbox.FComboBox;
import forge.toolbox.FContainer;
import forge.toolbox.FEvent;
import forge.toolbox.FEvent.FEventHandler;
import forge.toolbox.FLabel;
import forge.toolbox.FList;
import forge.toolbox.FOptionPane;
import forge.toolbox.FTextField;
import forge.toolbox.FToggleSwitch;
import forge.toolbox.GuiChoose;
import forge.util.Lang;
import forge.util.NameGenerator;
import forge.util.SleeveArt;
import forge.util.CardTranslation;
import forge.util.TextUtil;
import forge.util.Utils;

public class PlayerPanel extends FContainer {
    private static final ForgePreferences prefs = FModel.getPreferences();
    private static final float PADDING = Utils.scale(5);
    private static final FSkinFont LABEL_FONT = FSkinFont.get(14);

    private final LobbyScreen screen;
    private final int index;
    private final boolean allowNetworking;
    private boolean mayEdit = true;
    private boolean isReady, mayControl, mayRemove, useAiSimulation;
    private LobbySlotType type = LobbySlotType.LOCAL;

    private final FLabel nameRandomiser;
    private final FLabel avatarLabel = new FLabel.Builder().opaque(true).iconScaleFactor(0.99f).selectable().alphaComposite(1).iconInBackground(true).build();
    private final FLabel sleeveLabel = new FLabel.Builder().opaque(true).iconScaleFactor(0.99f).selectable().alphaComposite(1).iconInBackground(true).build();
    private int avatarIndex, sleeveIndex;
    private String sleeveArtKey = "";
    private int sleeveArtOffset = Deck.DEFAULT_SLEEVE_OFFSET;
    private final FTextField txtPlayerName = new FTextField(Forge.getLocalizer().getMessage("lblPlayerName"));
    private final FToggleSwitch humanAiSwitch;
    private final FToggleSwitch devModeSwitch;

    private FComboBox<Object> cbTeam = new FComboBox<>();
    private FComboBox<Object> cbArchenemyTeam = new FComboBox<>();

    private final FLabel btnDeck            = new FLabel.ButtonBuilder().text(Forge.getLocalizer().getMessage("lblLoadingDeck")).build();
    private final FLabel btnSchemeDeck      = new FLabel.ButtonBuilder().text(Forge.getLocalizer().getMessage("lblSchemeDeckRandomGenerated")).build();
    private final FLabel btnCommanderDeck   = new FLabel.ButtonBuilder().text(Forge.getLocalizer().getMessage("lblCommanderDeckRandomGenerated")).build();
    private final FLabel btnOathbreakDeck   = new FLabel.ButtonBuilder().text(Forge.getLocalizer().getMessage("lblOathbreakerDeckRandomGenerated")).build();
    private final FLabel btnTinyLeadersDeck = new FLabel.ButtonBuilder().text(Forge.getLocalizer().getMessage("lblTinyLeadersDeckRandomGenerated")).build();
    private final FLabel btnDuelCommanderDeck = new FLabel.ButtonBuilder().text(Forge.getLocalizer().getMessage("lblDuelCommanderDeckRandomGenerated")).build();
    private final FLabel btnTinyLeadersRebornDeck = new FLabel.ButtonBuilder().text(Forge.getLocalizer().getMessage("lblTinyLeadersRebornDeckRandomGenerated")).build();
    private final FLabel btnBrawlDeck       = new FLabel.ButtonBuilder().text(Forge.getLocalizer().getMessage("lblBrawlDeckRandomGenerated")).build();
    private final FLabel btnPlanarDeck      = new FLabel.ButtonBuilder().text(Forge.getLocalizer().getMessage("lblPlanarDeckRandomGenerated")).build();
    private final FLabel btnVanguardAvatar  = new FLabel.ButtonBuilder().text(Forge.getLocalizer().getMessage("lblVanguardAvatarRandom")).build();
    private final FLabel btnCommanderPick   = new FLabel.ButtonBuilder().text("").build();

    // Commander variant: the chosen commander deck, who may lead it, and the commander(s) picked
    // instead of its default (null = the default). The pick applies to the next match only.
    private Deck commanderBase;
    private List<CommanderOptions.Option> commanderOptions = Collections.emptyList();
    private boolean hasCommanderChoices;
    private List<PaperCard> commanderPick;

    private final FDeckChooser deckChooser, lstSchemeDecks, lstCommanderDecks, lstOathbreakerDecks, lstTinyLeadersDecks, lstDuelCommanderDecks, lstTinyLeadersRebornDecks, lstBrawlDecks, lstPlanarDecks;
    private final FVanguardChooser lstVanguardAvatars;

    public PlayerPanel(final LobbyScreen screen0, final int index0, final LobbySlot slot, final boolean mayEdit0, final boolean mayControl0) {
        super();
        screen = screen0;
        allowNetworking = screen.getLobby().isAllowNetworking();
        if (allowNetworking) {
            humanAiSwitch = new FToggleSwitch(Forge.getLocalizer().getMessage("lblNotReady"), Forge.getLocalizer().getMessage("lblReady"));
        }
        else {
            humanAiSwitch = new FToggleSwitch(Forge.getLocalizer().getMessage("lblHuman"), Forge.getLocalizer().getMessage("lblAI"));
        }
        index = index0;
        populateTeamsComboBoxes();
        setTeam(slot.getTeam());
        setIsArchenemy(slot.isArchenemy());
        setType(slot.getType());
        setPlayerName(slot.getName());
        setAvatarIndex(slot.getAvatarIndex());
        setSleeveIndex(slot.getSleeveIndex());

        devModeSwitch = new FToggleSwitch(Forge.getLocalizer().getMessage("lblNormal"), Forge.getLocalizer().getMessage("lblDevMode"));
        devModeSwitch.setVisible(isNetworkHost());

        cbTeam.setEnabled(true);

        btnDeck.setEnabled(false); //disable deck button until done loading decks

        boolean isAi = isAi();
        deckChooser = new FDeckChooser(GameType.Constructed, isAi, new FEventHandler() {
            @Override
            public void handleEvent(FEvent e) {
                btnDeck.setEnabled(mayEdit);
                btnDeck.setText(deckChooser.getSelectedDeckType().toString() + ":" + (Forge.isLandscapeMode() ? " " : "\n") +
                        Lang.joinHomogenous(((DeckManager)e.getSource()).getSelectedItems(), DeckProxy::getName));
                if (allowNetworking && btnDeck.isEnabled() && humanAiSwitch.isToggled()) { //if its ready but changed the deck, update it
                    screen.updateMyDeck(index);
                }
            }
        });
        lstCommanderDecks = new FDeckChooser(GameType.Commander, isAi, new FEventHandler() {
            @Override
            public void handleEvent(FEvent e) {
                final DeckProxy selected = ((DeckManager) e.getSource()).getSelectedItem();
                refreshCommanderOptions(selected == null ? null : selected.getDeck());
                if( ((DeckManager)e.getSource()).getSelectedItem() != null) {
                    btnCommanderDeck.setText(Forge.getLocalizer().getMessage("lblCommanderDeck")
                            + ":" + (Forge.isLandscapeMode() ? " " : "\n") + ((DeckManager) e.getSource()).getSelectedItem().getName());
                    lstCommanderDecks.saveState();
                    if (allowNetworking && btnCommanderDeck.isEnabled() && humanAiSwitch.isToggled()) {
                        screen.updateMyDeck(index);
                    }
                }else{
                    btnCommanderDeck.setText(Forge.getLocalizer().getMessage("lblCommanderDeck"));
                }
            }
        });
        lstOathbreakerDecks = new FDeckChooser(GameType.Oathbreaker, isAi, new FEventHandler() {
            @Override
            public void handleEvent(FEvent e) {
                if( ((DeckManager)e.getSource()).getSelectedItem() != null) {
                    btnOathbreakDeck.setText(Forge.getLocalizer().getMessage("lblOathbreakerDeck")
                            + ":" + (Forge.isLandscapeMode() ? " " : "\n") + ((DeckManager) e.getSource()).getSelectedItem().getName());
                    lstOathbreakerDecks.saveState();
                    if (allowNetworking && btnOathbreakDeck.isEnabled() && humanAiSwitch.isToggled()) {
                        screen.updateMyDeck(index);
                    }
                }else{
                    btnOathbreakDeck.setText(Forge.getLocalizer().getMessage("lblOathbreakerDeck"));
                }
            }
        });
        lstTinyLeadersDecks = new FDeckChooser(GameType.TinyLeaders, isAi, new FEventHandler() {
            @Override
            public void handleEvent(FEvent e) {
                if( ((DeckManager)e.getSource()).getSelectedItem() != null) {
                    btnTinyLeadersDeck.setText(Forge.getLocalizer().getMessage("lblTinyLeadersDeck")
                            + ":" + (Forge.isLandscapeMode() ? " " : "\n") + ((DeckManager) e.getSource()).getSelectedItem().getName());
                    lstTinyLeadersDecks.saveState();
                    if (allowNetworking && btnTinyLeadersDeck.isEnabled() && humanAiSwitch.isToggled()) {
                        screen.updateMyDeck(index);
                    }
                }else{
                    btnTinyLeadersDeck.setText(Forge.getLocalizer().getMessage("lblTinyLeadersDeck"));
                }
            }
        });
        lstDuelCommanderDecks = new FDeckChooser(GameType.DuelCommander, isAi, new FEventHandler() {
            @Override
            public void handleEvent(FEvent e) {
                if( ((DeckManager)e.getSource()).getSelectedItem() != null) {
                    btnDuelCommanderDeck.setText(Forge.getLocalizer().getMessage("lblDuelCommanderDeck")
                            + ":" + (Forge.isLandscapeMode() ? " " : "\n") + ((DeckManager) e.getSource()).getSelectedItem().getName());
                    lstDuelCommanderDecks.saveState();
                    if (allowNetworking && btnDuelCommanderDeck.isEnabled() && humanAiSwitch.isToggled()) {
                        screen.updateMyDeck(index);
                    }
                }else{
                    btnDuelCommanderDeck.setText(Forge.getLocalizer().getMessage("lblDuelCommanderDeck"));
                }
            }
        });
        lstTinyLeadersRebornDecks = new FDeckChooser(GameType.TinyLeadersReborn, isAi, new FEventHandler() {
            @Override
            public void handleEvent(FEvent e) {
                if( ((DeckManager)e.getSource()).getSelectedItem() != null) {
                    btnTinyLeadersRebornDeck.setText(Forge.getLocalizer().getMessage("lblTinyLeadersRebornDeck")
                            + ":" + (Forge.isLandscapeMode() ? " " : "\n") + ((DeckManager) e.getSource()).getSelectedItem().getName());
                    if (index < 2 && !allowNetworking) {
                        lstTinyLeadersRebornDecks.saveState();
                    }
                }else{
                    btnTinyLeadersRebornDeck.setText(Forge.getLocalizer().getMessage("lblTinyLeadersRebornDeck"));
                }
            }
        });
        lstBrawlDecks = new FDeckChooser(GameType.Brawl, isAi, new FEventHandler() {
            @Override
            public void handleEvent(FEvent e) {
                if( ((DeckManager)e.getSource()).getSelectedItem() != null) {
                    btnBrawlDeck.setText(Forge.getLocalizer().getMessage("lblBrawlDeck")
                            + ":" + (Forge.isLandscapeMode() ? " " : "\n") + ((DeckManager) e.getSource()).getSelectedItem().getName());
                    lstBrawlDecks.saveState();
                    if (allowNetworking && btnBrawlDeck.isEnabled() && humanAiSwitch.isToggled()) {
                        screen.updateMyDeck(index);
                    }
                }else{
                    btnBrawlDeck.setText(Forge.getLocalizer().getMessage("lblBrawlDeck"));
                }
            }
        });
        lstSchemeDecks = new FDeckChooser(GameType.Archenemy, isAi, e -> {
            if( ((DeckManager)e.getSource()).getSelectedItem() != null){
                btnSchemeDeck.setText(Forge.getLocalizer().getMessage("lblSchemeDeck")
                        + ":" + (Forge.isLandscapeMode() ? " " : "\n") + ((DeckManager)e.getSource()).getSelectedItem().getName());
                if (allowNetworking && btnSchemeDeck.isEnabled() && humanAiSwitch.isToggled()) {
                    screen.updateMyDeck(index);
                }
            }else{
                btnSchemeDeck.setText(Forge.getLocalizer().getMessage("lblSchemeDeck"));
            }
        });
        lstPlanarDecks = new FDeckChooser(GameType.Planechase, isAi, e -> {
            if( ((DeckManager)e.getSource()).getSelectedItem() != null){
                btnPlanarDeck.setText(Forge.getLocalizer().getMessage("lblPlanarDeck")
                        + ":" + (Forge.isLandscapeMode() ? " " : "\n") + ((DeckManager)e.getSource()).getSelectedItem().getName());
                if (allowNetworking && btnPlanarDeck.isEnabled() && humanAiSwitch.isToggled()) {
                    screen.updateMyDeck(index);
                }
            }else{
                btnPlanarDeck.setText(Forge.getLocalizer().getMessage("lblPlanarDeck"));
            }
        });
        lstVanguardAvatars = new FVanguardChooser(isAi, e -> {
            btnVanguardAvatar.setText(Forge.getLocalizer().getMessage("lblVanguard")
                    + ":" + (Forge.isLandscapeMode() ? " " : "\n") + ((CardManager)e.getSource()).getSelectedItem().getDisplayName());
            if (allowNetworking && btnVanguardAvatar.isEnabled() && humanAiSwitch.isToggled()) {
                screen.updateMyDeck(index);
            }
        });

        createAvatar();
        add(avatarLabel);

        createSleeve();
        add(sleeveLabel);

        createNameEditor();
        add(newLabel(Forge.getLocalizer().getMessage("lblName") + ":"));
        add(txtPlayerName);

        nameRandomiser = createNameRandomizer();
        add(nameRandomiser);

        humanAiSwitch.setChangedHandler(humanAiSwitched);
        add(humanAiSwitch);

        add(newLabel(Forge.getLocalizer().getMessage("lblTeam") + ":"));
        cbTeam.setChangedHandler(teamChangedHandler);
        cbArchenemyTeam.setChangedHandler(teamChangedHandler);
        add(cbTeam);
        add(cbArchenemyTeam);

        if (isNetworkHost()) {
            devModeSwitch.setChangedHandler(devModeSwitched);
            add(devModeSwitch);
        }
        add(btnDeck);
        btnDeck.setCommand(e -> {
            deckChooser.setHeaderCaption(Forge.getLocalizer().getMessage("lblSelectDeckFor").replace("%s", txtPlayerName.getText()));
            Forge.openScreen(deckChooser);
        });
        add(btnCommanderDeck);
        btnCommanderDeck.setCommand(e -> {
            lstCommanderDecks.setHeaderCaption(Forge.getLocalizer().getMessage("lblSelectCommanderDeckFor").replace("%s", txtPlayerName.getText()));
            Forge.openScreen(lstCommanderDecks);
        });
        add(btnCommanderPick);
        btnCommanderPick.setCommand(e -> chooseCommander());
        add(btnOathbreakDeck);
        btnOathbreakDeck.setCommand(e -> {
            lstOathbreakerDecks.setHeaderCaption(Forge.getLocalizer().getMessage("lblSelectOathbreakerDeckFor").replace("%s", txtPlayerName.getText()));
            Forge.openScreen(lstOathbreakerDecks);
        });
        add(btnTinyLeadersDeck);
        btnTinyLeadersDeck.setCommand(e -> {
            lstTinyLeadersDecks.setHeaderCaption(Forge.getLocalizer().getMessage("lblSelectTinyLeadersDeckFor").replace("%s", txtPlayerName.getText()));
            Forge.openScreen(lstTinyLeadersDecks);
        });
        add(btnDuelCommanderDeck);
        btnDuelCommanderDeck.setCommand(e -> {
            lstDuelCommanderDecks.setHeaderCaption(Forge.getLocalizer().getMessage("lblSelectDuelCommanderDeckFor").replace("%s", txtPlayerName.getText()));
            Forge.openScreen(lstDuelCommanderDecks);
        });
        add(btnTinyLeadersRebornDeck);
        btnTinyLeadersRebornDeck.setCommand(e -> {
            lstTinyLeadersRebornDecks.setHeaderCaption(Forge.getLocalizer().getMessage("lblSelectTinyLeadersRebornDeckFor").replace("%s", txtPlayerName.getText()));
            Forge.openScreen(lstTinyLeadersRebornDecks);
        });
        add(btnBrawlDeck);
        btnBrawlDeck.setCommand(e -> {
            lstBrawlDecks.setHeaderCaption(Forge.getLocalizer().getMessage("lblSelectBrawlDeckFor").replace("%s", txtPlayerName.getText()));
            Forge.openScreen(lstBrawlDecks);
        });
        add(btnSchemeDeck);
        btnSchemeDeck.setCommand(e -> {
            lstSchemeDecks.setHeaderCaption(Forge.getLocalizer().getMessage("lblSelectSchemeDeckFor").replace("%s", txtPlayerName.getText()));
            Forge.openScreen(lstSchemeDecks);
        });
        add(btnPlanarDeck);
        btnPlanarDeck.setCommand(e -> {
            lstPlanarDecks.setHeaderCaption(Forge.getLocalizer().getMessage("lblSelectPlanarDeckFor").replace("%s", txtPlayerName.getText()));
            Forge.openScreen(lstPlanarDecks);
        });
        add(btnVanguardAvatar);
        btnVanguardAvatar.setCommand(e -> {
            lstVanguardAvatars.setHeaderCaption(Forge.getLocalizer().getMessage("lblSelectVanguardFor").replace("%s", txtPlayerName.getText()));
            Forge.openScreen(lstVanguardAvatars);
        });

        if (mayEdit == mayEdit0) {
            updateVariantControlsVisibility();
        }
        else {
            setMayEdit(false);
        }
        setMayControl(mayControl0);
    }

    public void initialize(FPref savedStateSetting, FPref savedStateSettingCommander, FPref savedStateSettingOathbreaker, FPref savedStateSettingTinyLeader, FPref savedStateSettingBrawl, DeckType defaultDeckType) {
        //order by last variant..
        final GameLobby lobby = screen.getLobby();
        if (lobby.hasVariant(GameType.Commander)) {
            lstCommanderDecks.initialize(savedStateSettingCommander, DeckType.COMMANDER_DECK);
            lstOathbreakerDecks.initialize(savedStateSettingOathbreaker, DeckType.OATHBREAKER_DECK);
            lstTinyLeadersDecks.initialize(savedStateSettingTinyLeader, DeckType.TINY_LEADERS_DECK);
            lstDuelCommanderDecks.initialize(savedStateSettingCommander, DeckType.CUSTOM_DECK);
            lstBrawlDecks.initialize(savedStateSettingBrawl, DeckType.BRAWL_DECK);
            deckChooser.initialize(savedStateSetting, defaultDeckType);
        } else if (lobby.hasVariant(GameType.Oathbreaker)) {
            lstOathbreakerDecks.initialize(savedStateSettingOathbreaker, DeckType.OATHBREAKER_DECK);
            lstCommanderDecks.initialize(savedStateSettingCommander, DeckType.COMMANDER_DECK);
            lstTinyLeadersDecks.initialize(savedStateSettingTinyLeader, DeckType.TINY_LEADERS_DECK);
            lstDuelCommanderDecks.initialize(savedStateSettingCommander, DeckType.CUSTOM_DECK);
            lstBrawlDecks.initialize(savedStateSettingBrawl, DeckType.BRAWL_DECK);
            deckChooser.initialize(savedStateSetting, defaultDeckType);
        } else if (lobby.hasVariant(GameType.TinyLeaders)) {
            lstTinyLeadersDecks.initialize(savedStateSettingTinyLeader, DeckType.TINY_LEADERS_DECK);
            lstDuelCommanderDecks.initialize(savedStateSettingCommander, DeckType.CUSTOM_DECK);
            lstOathbreakerDecks.initialize(savedStateSettingOathbreaker, DeckType.OATHBREAKER_DECK);
            lstCommanderDecks.initialize(savedStateSettingCommander, DeckType.COMMANDER_DECK);
            lstBrawlDecks.initialize(savedStateSettingBrawl, DeckType.BRAWL_DECK);
            deckChooser.initialize(savedStateSetting, defaultDeckType);
        } else if (lobby.hasVariant(GameType.DuelCommander)) {
            lstDuelCommanderDecks.initialize(savedStateSettingCommander, DeckType.CUSTOM_DECK);
            lstTinyLeadersDecks.initialize(savedStateSettingTinyLeader, DeckType.TINY_LEADERS_DECK);
            lstOathbreakerDecks.initialize(savedStateSettingOathbreaker, DeckType.OATHBREAKER_DECK);
            lstCommanderDecks.initialize(savedStateSettingCommander, DeckType.COMMANDER_DECK);
            lstBrawlDecks.initialize(savedStateSettingBrawl, DeckType.BRAWL_DECK);
            deckChooser.initialize(savedStateSetting, defaultDeckType);
        } else if (lobby.hasVariant(GameType.Brawl)) {
            lstBrawlDecks.initialize(savedStateSettingBrawl, DeckType.BRAWL_DECK);
            lstTinyLeadersDecks.initialize(savedStateSettingTinyLeader, DeckType.TINY_LEADERS_DECK);
            lstDuelCommanderDecks.initialize(savedStateSettingCommander, DeckType.CUSTOM_DECK);
            lstOathbreakerDecks.initialize(savedStateSettingOathbreaker, DeckType.OATHBREAKER_DECK);
            lstCommanderDecks.initialize(savedStateSettingCommander, DeckType.COMMANDER_DECK);
            deckChooser.initialize(savedStateSetting, defaultDeckType);
        } else {
            deckChooser.initialize(savedStateSetting, defaultDeckType);
            lstCommanderDecks.initialize(savedStateSettingCommander, DeckType.COMMANDER_DECK);
            lstOathbreakerDecks.initialize(savedStateSettingOathbreaker, DeckType.OATHBREAKER_DECK);
            lstTinyLeadersDecks.initialize(savedStateSettingTinyLeader, DeckType.TINY_LEADERS_DECK);
            lstDuelCommanderDecks.initialize(savedStateSettingCommander, DeckType.CUSTOM_DECK);
            lstBrawlDecks.initialize(savedStateSettingBrawl, DeckType.BRAWL_DECK);
        }
        FPref tlrDeckState = index == 0 ? FPref.TLR_P1_DECK_STATE : index == 1 ? FPref.TLR_P2_DECK_STATE : null;
        lstTinyLeadersRebornDecks.initialize(tlrDeckState, DeckType.CUSTOM_DECK);
        lstPlanarDecks.initialize(null, DeckType.RANDOM_DECK);
        lstSchemeDecks.initialize(null, DeckType.RANDOM_DECK);
    }

    @Override
    protected void doLayout(float width, float height) {
        float x = PADDING;
        float y = PADDING;
        float fieldHeight = txtPlayerName.getHeight();
        float avatarSize = 2 * fieldHeight + PADDING;
        float sleeveSize = 2 * fieldHeight + PADDING;
        float sleeveSizeW = (sleeveSize/4)*3;
        float dy = fieldHeight + PADDING;

        avatarLabel.setBounds(x, y, avatarSize, avatarSize);
        x += avatarSize + PADDING;
        sleeveLabel.setBounds(x, y, sleeveSizeW, sleeveSize);
        x += sleeveSizeW + PADDING;
        float w = width - x - fieldHeight - 2 * PADDING;
        txtPlayerName.setBounds(x, y, w, fieldHeight); //add space for card back
        x += w + PADDING;
        nameRandomiser.setBounds(x, y, fieldHeight, fieldHeight);

        if (Forge.isLandscapeMode()){
            y += dy;
            humanAiSwitch.setSize(humanAiSwitch.getAutoSizeWidth(fieldHeight), fieldHeight);
            x = width - humanAiSwitch.getWidth() - PADDING;
            humanAiSwitch.setPosition(x, y);
            w = x - (avatarSize+sleeveSizeW+PADDING) - 3 * PADDING;
            x = (avatarSize+sleeveSizeW+PADDING) + 2 * PADDING;
            if (cbArchenemyTeam.isVisible()) {
                cbArchenemyTeam.setBounds(x, y, w, fieldHeight);
            }
            else {
                cbTeam.setBounds(x, y, w, fieldHeight);
            }
        } else {
            y += dy;
            w = x - (avatarSize+sleeveSizeW+PADDING) - 3 * PADDING;
            x = (avatarSize+sleeveSizeW+PADDING) + 2 * PADDING;
            if (cbArchenemyTeam.isVisible()) {
                cbArchenemyTeam.setBounds(x, y, w, fieldHeight);
            }
            else {
                cbTeam.setBounds(x, y, w, fieldHeight);
            }
            y += dy;

            humanAiSwitch.setSize(humanAiSwitch.getAutoSizeWidth(fieldHeight), fieldHeight);
            x = width - humanAiSwitch.getWidth() - PADDING;
            humanAiSwitch.setPosition(x, y);
        }

        if (devModeSwitch.isVisible()) {
            if(Forge.isLandscapeMode())
                y += dy;
            devModeSwitch.setSize(devModeSwitch.getAutoSizeWidth(fieldHeight), fieldHeight);
            devModeSwitch.setPosition(0, y);
        }

        if (Forge.isLandscapeMode()) {
            y += dy;
            x = PADDING;
            w = width - 2 * PADDING;
        } else {
            if (devModeSwitch.isVisible()) {
                y += dy;
                x = PADDING;
                w = width - 2 * PADDING;
            } else {
                x = PADDING;
                w = (width - 2 * PADDING) - humanAiSwitch.getWidth();
            }
        }

        if (btnCommanderDeck.isVisible()) {
            btnCommanderDeck.setBounds(x, y, w, fieldHeight);
            y += dy;
            if (btnCommanderPick.isVisible()) {
                btnCommanderPick.setBounds(x, y, w, fieldHeight);
                y += dy;
            }
        }
        else if (btnOathbreakDeck.isVisible()) {
            btnOathbreakDeck.setBounds(x, y, w, fieldHeight);
            y += dy;
        }
        else if (btnTinyLeadersDeck.isVisible()) {
            btnTinyLeadersDeck.setBounds(x, y, w, fieldHeight);
            y += dy;
        }
        else if (btnDuelCommanderDeck.isVisible()) {
            btnDuelCommanderDeck.setBounds(x, y, w, fieldHeight);
            y += dy;
        }
        else if (btnTinyLeadersRebornDeck.isVisible()) {
            btnTinyLeadersRebornDeck.setBounds(x, y, w, fieldHeight);
            y += dy;
        }
        else if (btnBrawlDeck.isVisible()) {
            btnBrawlDeck.setBounds(x, y, w, fieldHeight);
            y += dy;
        }
        else if (btnDeck.isVisible()) {
            btnDeck.setBounds(x, y, w, fieldHeight);
            y += dy;
        }
        if (btnSchemeDeck.isVisible()) {
            btnSchemeDeck.setBounds(x, y, w, fieldHeight);
            y += dy;
        }
        if (btnPlanarDeck.isVisible()) {
            btnPlanarDeck.setBounds(x, y, w, fieldHeight);
            y += dy;
        }
        if (btnVanguardAvatar.isVisible()) {
            btnVanguardAvatar.setBounds(x, y, w, fieldHeight);
        }
    }

    public float getPreferredHeight() {
        int rows = 3;
        if (!btnDeck.isVisible()) {
            if(Forge.isLandscapeMode())
                rows--;
        }
        if (btnCommanderDeck.isVisible() || btnOathbreakDeck.isVisible() || btnTinyLeadersDeck.isVisible() || btnDuelCommanderDeck.isVisible() || btnTinyLeadersRebornDeck.isVisible() || btnBrawlDeck.isVisible()) {
            if(Forge.isLandscapeMode())
                rows++;
        }
        if (btnCommanderPick.isVisible()) {
            rows++;
        }
        if (btnSchemeDeck.isVisible()) {
            rows++;
        }
        if (btnPlanarDeck.isVisible()) {
            rows++;
        }
        if (btnVanguardAvatar.isVisible()) {
            rows++;
        }
        if (devModeSwitch.isVisible()) {
            rows++;
        }
        return rows * (txtPlayerName.getHeight() + PADDING) + PADDING;
    }

    @Override
    protected void drawOverlay(Graphics g) {
        float y = getHeight() - FList.LINE_THICKNESS / 2;
        g.drawLine(FList.LINE_THICKNESS, FList.getLineColor(), 0, y, getWidth(), y);
    }

    private final FEventHandler humanAiSwitched = new FEventHandler() {
        @Override
        public void handleEvent(FEvent e) {
            boolean toggled = humanAiSwitch.isToggled();
            if (allowNetworking) {
                if (isOpenAiSlotToggle()) {
                    LobbySlotType newType = toggled ? LobbySlotType.AI : LobbySlotType.OPEN;
                    if (newType == LobbySlotType.AI && getPlayerName().isEmpty()) {
                        setPlayerName(NameGenerator.getRandomName("Any", "Any", screen.getPlayerNames()));
                    }

                    screen.updateType(index, newType);
                } else {
                    setIsReady(toggled);
                    screen.setReady(index, toggled);
                }
            }
            else {
                type = toggled ? LobbySlotType.AI : LobbySlotType.LOCAL;
                onIsAiChanged(toggled);

                LobbySlot slot = screen.getLobby().getSlot(index);
                slot.setType(type);
                screen.update(index,type);

                //update may edit in-case it changed as a result of the AI change
                setMayEdit(screen.getLobby().mayEdit(index));
                setAvatarIndex(slot.getAvatarIndex());
                final Deck slotDeck = slot.getDeck();
                setSleeve(slot.getSleeveIndex(),
                        slotDeck == null ? "" : slotDeck.getSleeveArtKey(),
                        slotDeck == null ? Deck.DEFAULT_SLEEVE_OFFSET : slotDeck.getSleeveArtOffset());
                setPlayerName(slot.getName());
            }
        }
    };

    private boolean isOpenAiSlotToggle() {
        return allowNetworking && index > 0 && mayControl
                && (type == LobbySlotType.OPEN || type == LobbySlotType.AI);
    }

    private void refreshSlotToggle() {
        if (isOpenAiSlotToggle()) {
            humanAiSwitch.setOffText(Forge.getLocalizer().getMessage("lblOpen"));
            humanAiSwitch.setOnText(Forge.getLocalizer().getMessage("lblAI"));
            humanAiSwitch.setEnabled(mayControl);
        } else if (allowNetworking) {
            humanAiSwitch.setOffText(Forge.getLocalizer().getMessage("lblNotReady"));
            humanAiSwitch.setOnText(Forge.getLocalizer().getMessage("lblReady"));
            humanAiSwitch.setEnabled(mayEdit);
        } else {
            humanAiSwitch.setOffText(Forge.getLocalizer().getMessage("lblHuman"));
            humanAiSwitch.setOnText(Forge.getLocalizer().getMessage("lblAI"));
            humanAiSwitch.setEnabled(mayEdit);
        }
    }

    private final FEventHandler devModeSwitched = new FEventHandler() {
        @Override
        public void handleEvent(FEvent e) {
            boolean toggled = devModeSwitch.isToggled();
            prefs.setPref(FPref.DEV_MODE_ENABLED, String.valueOf(toggled));
            ForgePreferences.DEV_MODE = toggled;

            // ensure that preferences panel reflects the change
            prefs.save();

            screen.setDevMode(index);
        }
    };

    private void onIsAiChanged(boolean isAi) {
        deckChooser.setIsAi(isAi);
        lstCommanderDecks.setIsAi(isAi);
        lstTinyLeadersDecks.setIsAi(isAi);
        lstDuelCommanderDecks.setIsAi(isAi);
        lstTinyLeadersRebornDecks.setIsAi(isAi);
        lstBrawlDecks.setIsAi(isAi);
        lstPlanarDecks.setIsAi(isAi);
        lstSchemeDecks.setIsAi(isAi);
        lstVanguardAvatars.setIsAi(isAi);
    }

    //Listens to name text fields and gives the appropriate player focus.
    //Also saves the name preference when leaving player one's text field. */
    private FEventHandler nameChangedHandler = new FEventHandler() {
        @Override
        public void handleEvent(FEvent e) {
            final Object source = e.getSource();
            if (source instanceof FTextField) { // the text box
                FTextField nField = (FTextField)source;
                String newName = nField.getText().trim();
                if (index == 0 && !StringUtils.isBlank(newName)
                        && StringUtils.isAlphanumericSpace(newName) && prefs.getPref(FPref.PLAYER_NAME) != newName) {
                    prefs.setPref(FPref.PLAYER_NAME, newName);
                    prefs.save();
                    screen.getLobby().applyToSlot(index, UpdateLobbyPlayerEvent.nameUpdate(newName));
                    if (allowNetworking) {
                        screen.firePlayerChangeListener(index);
                    }
                }
            }
        }
    };

    private FEventHandler avatarCommand = new FEventHandler() {
        @Override
        public void handleEvent(FEvent e) {
            AvatarSelector.show(getPlayerName(), avatarIndex, screen.getUsedAvatars(), result -> {
                setAvatarIndex(result);

                if (index < 2) {
                    screen.updateAvatar(index, result);
                    screen.updateAvatarPrefs();
                }
                if (allowNetworking) {
                    screen.firePlayerChangeListener(index);
                }
            });
        }
    };

    private FEventHandler sleeveCommand = new FEventHandler() {
        @Override
        public void handleEvent(FEvent e) {
            final String builtIn = Forge.getLocalizer().getMessage("lblBuiltInSleeve");
            final String cardArt = Forge.getLocalizer().getMessage("lblUseCardArtSleeve");
            GuiChoose.oneOrNone(Forge.getLocalizer().getMessage("lblSelectSleeveForPlayer", getPlayerName()),
                    Arrays.asList(builtIn, cardArt), choice -> {
                if (choice == null) {
                    return;
                }
                if (choice.equals(cardArt)) {
                    selectCardArtSleeve();
                    return;
                }
                SleeveSelector.show(getPlayerName(), sleeveIndex, screen.getUsedSleeves(), result -> {
                    setSleeveIndex(result);
                    persistSleeveToDeck("", Deck.DEFAULT_SLEEVE_OFFSET);

                    if (index < 2) {
                        screen.updateSleeve(index, result);
                        screen.updateSleevePrefs();
                    }
                    if (allowNetworking) {
                        screen.firePlayerChangeListener(index);
                    }
                });
            });
        }
    };

    /** Picks a card then a printing; applies its art as this player's sleeve and saves it. */
    private void selectCardArtSleeve() {
        final List<PaperCard> unique = new ArrayList<>(FModel.getMagicDb().getCommonCards().getUniqueCards());
        GuiChoose.oneOrNone(Forge.getLocalizer().getMessage("lblSelectCardForSleeve"), unique, card -> {
            if (card == null) {
                return;
            }
            final List<PaperCard> prints = FModel.getMagicDb().getCommonCards().getAllCardsNoAlt(card.getName());
            if (prints.size() <= 1) {
                applyCardArtSleeve(card);
            } else {
                GuiChoose.oneOrNone(Forge.getLocalizer().getMessage("lblSelectCardForSleeve"), prints,
                        print -> applyCardArtSleeve(print == null ? card : print));
            }
        });
    }

    private void applyCardArtSleeve(final PaperCard card) {
        final String key = card.getImageKey(false);
        // mobile has no crop-drag UI; reuse any framing already saved for this art, else centre
        final LinkedHashMap<String, Integer> library = SleeveArt.parseLibrary(
                FModel.getPreferences().getPref(ForgePreferences.FPref.UI_SLEEVE_ART_LIBRARY));
        final int offset = library.getOrDefault(key, SleeveArt.DEFAULT_OFFSET);
        setSleeveArtKey(key);
        sleeveArtOffset = offset;
        sleeveLabel.setIcon(new CardSleeveImage(key, offset));

        if (!library.containsKey(key)) {
            library.put(key, offset);
            FModel.getPreferences().setPref(ForgePreferences.FPref.UI_SLEEVE_ART_LIBRARY, SleeveArt.formatLibrary(library));
            FModel.getPreferences().save();
        }
        persistSleeveToDeck(key, offset);
        if (allowNetworking) {
            screen.firePlayerChangeListener(index);
        }
    }

    /** Applies a sleeve from slot data: built-in index, then card-art key (with its icon) if present. */
    public void setSleeve(final int index, final String artKey, final int artOffset) {
        setSleeveIndex(index);
        if (artKey != null && !artKey.isEmpty()) {
            setSleeveArtKey(artKey);
            sleeveArtOffset = artOffset;
            refreshSleeveIcon();
        }
    }

    public void setDeckSelectorButtonText(String text) {
        if (!Forge.isLandscapeMode())
            text = TextUtil.fastReplace(text, ": ", ":\n");
        if (btnDeck.isVisible())
            btnDeck.setText(text);

        if (btnCommanderDeck.isVisible())
            btnCommanderDeck.setText(text);

        if (btnOathbreakDeck.isVisible())
            btnOathbreakDeck.setText(text);

        if (btnTinyLeadersDeck.isVisible())
            btnTinyLeadersDeck.setText(text);

        if (btnDuelCommanderDeck.isVisible())
            btnDuelCommanderDeck.setText(text);

        if (btnTinyLeadersRebornDeck.isVisible())
            btnTinyLeadersRebornDeck.setText(text);

        if (btnBrawlDeck.isVisible())
            btnBrawlDeck.setText(text);
    }

    public void setVanguarAvatarName(String text) {
        if (!Forge.isLandscapeMode())
            text = TextUtil.fastReplace(text, ": ", ":\n");
        btnVanguardAvatar.setText(text);
    }

    public void setSchemeDeckName(String text) {
        if (!Forge.isLandscapeMode())
            text = TextUtil.fastReplace(text, ": ", ":\n");
        btnSchemeDeck.setText(text);
    }

    public void setPlanarDeckName(String text) {
        if (!Forge.isLandscapeMode())
            text = TextUtil.fastReplace(text, ": ", ":\n");
        btnPlanarDeck.setText(text);
    }

    public void updateVariantControlsVisibility() {
        boolean isCommanderApplied = false;
        boolean isOathbreakerApplied = false;
        boolean isTinyLeadersApplied = false;
        boolean isDuelCommanderApplied = false;
        boolean isTinyLeadersRebornApplied = false;
        boolean isBrawlApplied = false;
        boolean isPlanechaseApplied = false;
        boolean isVanguardApplied = false;
        boolean isArchenemyApplied = false;
        boolean archenemyVisiblity = false;
        boolean isDeckBuildingAllowed = mayEdit;
        boolean replacedbasicdeck = false;

        for (GameType variant : screen.getLobby().getAppliedVariants()) {
            switch (variant) {
            case Archenemy:
                isArchenemyApplied = true;
                if (isArchenemy()) {
                    archenemyVisiblity = true;
                }
                break;
            case ArchenemyRumble:
                archenemyVisiblity = true;
                break;
            case Commander:
                isCommanderApplied = true;
                isDeckBuildingAllowed = false; //Commander deck replaces basic deck, so hide that
                replacedbasicdeck = true;
                break;
            case Oathbreaker:
                isOathbreakerApplied = true;
                isDeckBuildingAllowed = false; //Oathbreaker deck replaces basic deck, so hide that
                replacedbasicdeck = true;
                break;
            case TinyLeaders:
                isTinyLeadersApplied = true;
                isDeckBuildingAllowed = false; //Tiny Leaders deck replaces basic deck, so hide that
                replacedbasicdeck = true;
                break;
            case DuelCommander:
                isDuelCommanderApplied = true;
                isDeckBuildingAllowed = false; //Duel Commander deck replaces basic deck, so hide that
                replacedbasicdeck = true;
                break;
            case TinyLeadersReborn:
                isTinyLeadersRebornApplied = true;
                isDeckBuildingAllowed = false; //Tiny Leaders: Reborn deck replaces basic deck, so hide that
                replacedbasicdeck = true;
                break;
            case Brawl:
                isBrawlApplied = true;
                isDeckBuildingAllowed = false; //Tiny Leaders deck replaces basic deck, so hide that
                replacedbasicdeck = true;
                break;
            case Planechase:
                isPlanechaseApplied = true;
                break;
            case Vanguard:
                isVanguardApplied = true;
                break;
            default:
                if (variant.isAutoGenerated()) {
                    isDeckBuildingAllowed = false;
                    replacedbasicdeck = true;
                }
                break;
            }
        }

        if(allowNetworking) {
            if (replacedbasicdeck) {
                btnDeck.setVisible(false);
            } else {
                btnDeck.setVisible(true);
                btnDeck.setEnabled(mayEdit);
            }
            if (isCommanderApplied) {
                btnCommanderDeck.setVisible(true);
                btnCommanderDeck.setEnabled(mayEdit);
            } else {
                btnCommanderDeck.setVisible(false);
            }
            if (isOathbreakerApplied) {
                btnOathbreakDeck.setVisible(true);
                btnOathbreakDeck.setEnabled(mayEdit);
            } else {
                btnOathbreakDeck.setVisible(false);
            }
            if (isTinyLeadersApplied) {
                btnTinyLeadersDeck.setVisible(true);
                btnTinyLeadersDeck.setEnabled(mayEdit);
            } else {
                btnTinyLeadersDeck.setVisible(false);
            }
            if (isDuelCommanderApplied) {
                btnDuelCommanderDeck.setVisible(true);
                btnDuelCommanderDeck.setEnabled(mayEdit);
            } else {
                btnDuelCommanderDeck.setVisible(false);
            }
            if (isTinyLeadersRebornApplied) {
                btnTinyLeadersRebornDeck.setVisible(true);
                btnTinyLeadersRebornDeck.setEnabled(mayEdit);
            } else {
                btnTinyLeadersRebornDeck.setVisible(false);
            }
            if (isBrawlApplied) {
                btnBrawlDeck.setVisible(true);
                btnBrawlDeck.setEnabled(mayEdit);
            } else {
                btnBrawlDeck.setVisible(false);
            }
            if (archenemyVisiblity) {
                btnSchemeDeck.setVisible(true);
                btnSchemeDeck.setEnabled(mayEdit);
            } else {
                btnSchemeDeck.setVisible(false);
            }
            if (!isArchenemyApplied) {
                cbTeam.setVisible(true);
                cbTeam.setEnabled(mayEdit && !screen.hasVariant(GameType.TwoHeadedGiant));
                cbArchenemyTeam.setVisible(false);
            } else {
                cbTeam.setVisible(false);
                cbArchenemyTeam.setVisible(true);
                cbArchenemyTeam.setEnabled(mayEdit);
            }
            if (isPlanechaseApplied) {
                btnPlanarDeck.setVisible(true);
                btnPlanarDeck.setEnabled(mayEdit);
            } else {
                btnPlanarDeck.setVisible(false);
            }
            if (isVanguardApplied) {
                btnVanguardAvatar.setVisible(true);
                btnVanguardAvatar.setEnabled(mayEdit);
            } else {
                btnVanguardAvatar.setVisible(false);
            }
        } else {
            btnDeck.setVisible(isDeckBuildingAllowed);
            btnCommanderDeck.setVisible(isCommanderApplied && mayEdit);
            btnOathbreakDeck.setVisible(isOathbreakerApplied && mayEdit);
            btnTinyLeadersDeck.setVisible(isTinyLeadersApplied && mayEdit);
            btnDuelCommanderDeck.setVisible(isDuelCommanderApplied && mayEdit);
            btnTinyLeadersRebornDeck.setVisible(isTinyLeadersRebornApplied && mayEdit);
            btnBrawlDeck.setVisible(isBrawlApplied && mayEdit);

            btnSchemeDeck.setVisible(archenemyVisiblity && mayEdit);

            cbTeam.setVisible(!isArchenemyApplied);
            cbArchenemyTeam.setVisible(isArchenemyApplied);

            btnPlanarDeck.setVisible(isPlanechaseApplied && mayEdit);
            btnVanguardAvatar.setVisible(isVanguardApplied && mayEdit);
        }

        // The commander can be picked for local humans and AI players alike
        btnCommanderPick.setVisible(isCommanderApplied && mayEdit && hasCommanderChoices
                && (type == LobbySlotType.LOCAL || type == LobbySlotType.AI));
    }

    /** Works out who may lead a newly chosen commander deck; an earlier pick is kept only for the same deck. */
    private void refreshCommanderOptions(final Deck deck) {
        final boolean sameDeck = deck != null && commanderBase != null && deck.getName().equals(commanderBase.getName());
        commanderBase = deck;
        commanderOptions = deck == null ? Collections.emptyList() : CommanderOptions.getOptions(deck, DeckFormat.Commander);
        hasCommanderChoices = deck != null && !commanderOptions.isEmpty()
                && CommanderPicks.hasChoices(deck, commanderOptions, DeckFormat.Commander);
        if (commanderPick != null && !(sameDeck && CommanderPicks.isValidPick(deck, commanderPick, DeckFormat.Commander))) {
            commanderPick = null;
        }
        updateCommanderPickButton();
    }

    private void updateCommanderPickButton() {
        btnCommanderPick.setText(commanderBase == null ? "" : Forge.getLocalizer().getMessage("lblCommanderPick")
                + ":" + (Forge.isLandscapeMode() ? " " : "\n") + CommanderPicks.describeCurrent(commanderBase, commanderPick));
        final boolean wasVisible = btnCommanderPick.isVisible();
        updateVariantControlsVisibility();
        if (wasVisible != btnCommanderPick.isVisible() && getHeight() > 0) {
            screen.getPlayersScroll().revalidate();
        }
    }

    private void chooseCommander() {
        final Deck base = commanderBase;
        if (base == null || commanderOptions.isEmpty()) {
            return;
        }
        final List<PaperCard> current = commanderPick != null ? commanderPick : base.getCommanders();
        final List<CommanderChoice<CommanderOptions.Option>> items = new ArrayList<>();
        for (final CommanderOptions.Option option : commanderOptions) {
            items.add(new CommanderChoice<>(option, CommanderPicks.describe(option), option.getCommanders().get(0)));
        }
        final CommanderChoice<CommanderOptions.Option> selected = items.get(CommanderPicks.indexOfCurrent(commanderOptions, current));
        GuiChoose.getChoices(Forge.getLocalizer().getMessage("lblChooseCommanderFor", getPlayerName()), 0, 1,
                items, Collections.singletonList(selected), null, result -> {
            if (result.isEmpty()) {
                return;
            }
            final CommanderOptions.Option option = result.get(0).getValue();
            if (option.getCommanders().size() == 1) {
                final PaperCard commander = option.getCommanders().get(0);
                final List<PaperCard> partners = CommanderOptions.getPartnerOptions(base, commander, DeckFormat.Commander);
                if (!partners.isEmpty()) {
                    choosePartner(base, option, commander, partners, current);
                    return;
                }
            }
            applyCommanderPick(base, option.getCommanders());
        });
    }

    private void choosePartner(final Deck base, final CommanderOptions.Option option, final PaperCard commander,
            final List<PaperCard> partners, final List<PaperCard> current) {
        // A null value stands for "No partner", left out when the commander needs a partner to cover the deck's colors
        final List<CommanderChoice<PaperCard>> items = new ArrayList<>();
        if (CommanderPicks.allowsNoPartner(base, option, DeckFormat.Commander)) {
            items.add(new CommanderChoice<>(null, Forge.getLocalizer().getMessage("lblNoPartner"), null));
        }
        final int offset = items.size();
        for (final PaperCard partner : partners) {
            items.add(new CommanderChoice<>(partner, CardTranslation.getTranslatedName(partner.getName()), partner));
        }
        final int currentPartner = CommanderPicks.indexOfCurrentPartner(partners, commander, current);
        final CommanderChoice<PaperCard> selected = items.get(currentPartner < 0 ? 0 : offset + currentPartner);
        GuiChoose.getChoices(Forge.getLocalizer().getMessage("lblChoosePartnerFor", CardTranslation.getTranslatedName(commander.getName())),
                0, 1, items, Collections.singletonList(selected), null, result -> {
            if (result.isEmpty()) {
                return;
            }
            final PaperCard partner = result.get(0).getValue();
            applyCommanderPick(base, partner == null ? Collections.singletonList(commander) : Arrays.asList(commander, partner));
        });
    }

    private void applyCommanderPick(final Deck base, final List<PaperCard> picked) {
        if (base != commanderBase) {
            return; // another deck was chosen while the picker was open
        }
        commanderPick = CommanderPicks.isSame(picked, base.getCommanders()) ? null : picked;
        updateCommanderPickButton();
        if (allowNetworking && humanAiSwitch.isToggled()) {
            screen.updateMyDeck(index);
        }
    }

    /** The commander(s) picked for this deck, or null to use the deck's own. */
    public List<PaperCard> getCommanderPick(final Deck deck) {
        if (commanderPick == null || deck == null || commanderBase == null || !deck.getName().equals(commanderBase.getName())) {
            return null;
        }
        return deck == commanderBase || CommanderPicks.isValidPick(deck, commanderPick, DeckFormat.Commander) ? commanderPick : null;
    }

    public boolean isNetworkHost() {
        return allowNetworking && index == 0;
    }

    public boolean isAi() {
        return type == LobbySlotType.AI;
    }

    public boolean isArchenemy() {
        return cbArchenemyTeam.getSelectedIndex() == 0;
    }
    public void setIsArchenemy(boolean isArchenemy0) {
        cbArchenemyTeam.setSelectedIndex(isArchenemy0 ? 0 : 1);
    }

    private void populateTeamsComboBoxes() {
        cbArchenemyTeam.addItem(Forge.getLocalizer().getMessage("lblArchenemy"));
        cbArchenemyTeam.addItem(Forge.getLocalizer().getMessage("lblHeroes"));

        for (int i = 1; i <= LobbyScreen.MAX_PLAYERS; i++) {
            cbTeam.addItem(Forge.getLocalizer().getMessage("lblTeam") + " " + i);
        }
        cbTeam.setEnabled(mayEdit);
    }

    // FComboBox fires its changed handler for programmatic selection too, so without these guards
    // every network lobby update that changes a team re-enters this handler on panels the local user
    // does not own. The wire listener drops the panel index and the server applies updates to the
    // sender's own slot, so such an echo rewrites the SENDER's team — clients end up stomping their
    // own seats with other players' choices until the whole lobby converges onto one team.
    private boolean applyingTeamFromNetwork;

    private FEventHandler teamChangedHandler = new FEventHandler() {
        @Override
        public void handleEvent(FEvent e) {
            if (applyingTeamFromNetwork || !mayEdit) {
                return; //programmatic sync, or a panel this client may not speak for
            }
            @SuppressWarnings("unchecked")
            FComboBox<Object> cb = (FComboBox<Object>)e.getSource();
            if (cb.getSelectedIndex() == -1) {
                return;
            }
            if (screen.hasVariant(GameType.Archenemy)) {
                String sel = (String) cb.getSelectedItem();
                if (sel.contains("Archenemy")) {
                    screen.lastArchenemy = index;
                    for (PlayerPanel pp : screen.getPlayerPanels()) {
                        int i = pp.index;
                        int team = i == screen.lastArchenemy ? 0 : 1;
                        pp.setArchenemyTeam(team);
                        pp.toggleIsPlayerArchenemy();
                    }
                }
            } else {
                screen.updatemyTeam(index, getTeam());
            }
        }
    };

    public void toggleIsPlayerArchenemy() {
        if (screen.hasVariant(GameType.Archenemy)) {
            setIsArchenemy(screen.lastArchenemy == index);
        }
        else {
            setIsArchenemy(screen.hasVariant(GameType.ArchenemyRumble));
        }
        screen.updateLayoutForVariants();
    }

    private FLabel createNameRandomizer() {
        final FLabel newNameBtn = new FLabel.Builder().iconInBackground(false)
                .icon(Forge.hdbuttons ? FSkinImage.HDEDIT : FSkinImage.EDIT).opaque(false).build();
        newNameBtn.setCommand(e -> getNewName(newName -> {
            if (newName == null) { return; }

            txtPlayerName.setText(newName);

            if (index == 0) {
                prefs.setPref(FPref.PLAYER_NAME, newName);
                prefs.save();
                screen.getLobby().applyToSlot(index, UpdateLobbyPlayerEvent.nameUpdate(newName));
            }
            if (allowNetworking) {
                screen.firePlayerChangeListener(index);
            }
        }));
        return newNameBtn;
    }

    private void createNameEditor() {
        String name;
        if (index == 0) {
            name = FModel.getPreferences().getPref(FPref.PLAYER_NAME);
            if (name.isEmpty()) {
                name = Forge.getLocalizer().getMessage("lblHuman");
            }
        }
        else {
            name = NameGenerator.getRandomName("Any", "Any", screen.getPlayerNames());
        }

        txtPlayerName.setText(name);
        txtPlayerName.setFont(LABEL_FONT);
        txtPlayerName.setChangedHandler(nameChangedHandler);
    }

    private void createAvatar() {
        String[] currentPrefs = prefs.getPref(FPref.UI_AVATARS).split(",");
        if (index < currentPrefs.length) {
            setAvatarIndex(Integer.parseInt(currentPrefs[index]));
        }
        else {
            setAvatarIndex(AvatarSelector.getRandomAvatar(screen.getUsedAvatars()));
        }
        avatarLabel.setCommand(avatarCommand);
    }

    private void createSleeve() {
        String[] currentPrefs = prefs.getPref(FPref.UI_SLEEVES).split(",");
        if (index < currentPrefs.length) {
            // card-art sleeve, if any, arrives via refreshSleeveFromDeck once a deck is selected
            setSleeve(Integer.parseInt(currentPrefs[index]), "", Deck.DEFAULT_SLEEVE_OFFSET);
        }
        else {
            setSleeveIndex(SleeveSelector.getRandomSleeves(screen.getUsedSleeves()));
        }
        sleeveLabel.setCommand(sleeveCommand);
    }

    /** Updates the sleeve display from a deck's stored card-art sleeve, or the built-in sleeve if it has none. */
    public void refreshSleeveFromDeck(final Deck deck) {
        final String artKey = deck == null ? "" : deck.getSleeveArtKey();
        if (artKey != null && !artKey.isEmpty()) {
            sleeveArtKey = artKey;
            sleeveArtOffset = deck.getSleeveArtOffset();
        } else {
            sleeveArtKey = "";
            sleeveArtOffset = Deck.DEFAULT_SLEEVE_OFFSET;
        }
        refreshSleeveIcon();
    }

    // Writes the chosen sleeve onto the currently selected deck and saves it (no-op for read-only decks)
    private void persistSleeveToDeck(final String key, final int offset) {
        final DeckProxy proxy = getDeckChooser().getLstDecks().getSelectedItem();
        if (proxy == null) {
            return;
        }
        final Deck deck = proxy.getDeck();
        if (deck == null) {
            return;
        }
        deck.setSleeveArtKey(key);
        deck.setSleeveArtOffset(offset);
        proxy.saveDeck();
        if (allowNetworking) {
            screen.updateDeckSleeve(index, deck);
        }
    }

    public void setAvatarIndex(int newAvatarIndex) {
        avatarIndex = newAvatarIndex;
        refreshAvatarIcon();
    }

    public void setSleeveIndex(int newSleeveIndex) {
        sleeveIndex = newSleeveIndex;
        sleeveArtKey = ""; // picking a built-in sleeve clears any card-art sleeve
        sleeveArtOffset = Deck.DEFAULT_SLEEVE_OFFSET;
        refreshSleeveIcon();
    }

    // An open seat renders no art, though it still holds indices for whoever takes it
    private void refreshAvatarIcon() {
        avatarLabel.setIcon(type == LobbySlotType.OPEN || avatarIndex == -1
                ? null : new FTextureRegionImage(FSkin.getAvatars().get(avatarIndex)));
    }

    private void refreshSleeveIcon() {
        if (type == LobbySlotType.OPEN) {
            sleeveLabel.setIcon(null);
        }
        else if (!sleeveArtKey.isEmpty()) {
            sleeveLabel.setIcon(new CardSleeveImage(sleeveArtKey, sleeveArtOffset));
        }
        else {
            sleeveLabel.setIcon(sleeveIndex == -1
                    ? null : new FTextureRegionImage(FSkin.getSleeves().get(sleeveIndex)));
        }
    }

    public int getAvatarIndex() {
        return avatarIndex;
    }

    public int getSleeveIndex() {
        return sleeveIndex;
    }

    public void setSleeveArtKey(String key) {
        sleeveArtKey = key == null ? "" : key;
    }

    public void setPlayerName(String string) {
        if (txtPlayerName.isEditing()) {
            return; //don't clobber (and cursor-reset) a name mid-typing; the commit re-syncs it
        }
        txtPlayerName.setText(string);
    }

    public String getPlayerName() {
        return txtPlayerName.getText();
    }

    public LobbySlotType getType() {
        return type;
    }
    public void setType(LobbySlotType type0) {
        if (type == type0) { return; }

        boolean wasAi = isAi();

        type = type0;

        switch (type) {
        case LOCAL:
            humanAiSwitch.setToggled(false);
            break;
        case AI:
            humanAiSwitch.setToggled(true);
            break;
        case OPEN:
            isReady = false;
            humanAiSwitch.setToggled(false);
            break;
        case REMOTE:
            humanAiSwitch.setToggled(isReady);
            break;
        }

        refreshSlotToggle();
        refreshAvatarIcon();
        refreshSleeveIcon();

        boolean isAi = isAi();
        if (isAi != wasAi && deckChooser != null) {
            onIsAiChanged(isAi);
        }
    }

    public Set<AIOption> getAiOptions() {
        return isSimulatedAi()
                ? ImmutableSet.of(AIOption.USE_FULL_SIMULATION)
                : Collections.emptySet();
    }
    private boolean isSimulatedAi() {
        return isAi() && useAiSimulation;
    }
    public void setUseAiSimulation(final boolean useAiSimulation0) {
        useAiSimulation = useAiSimulation0;
    }

    public int getTeam() {
        return screen.hasVariant(GameType.Archenemy)
                ? cbArchenemyTeam.getSelectedIndex()
                : cbTeam.getSelectedIndex();
    }
    public void setTeam(int team0) {
        applyingTeamFromNetwork = true;
        try {
            cbTeam.setSelectedIndex(team0);
        } finally {
            applyingTeamFromNetwork = false;
        }
    }

    public int getArchenemyTeam() {
        return cbTeam.getSelectedIndex();
    }
    public void setArchenemyTeam(int team0) {
        applyingTeamFromNetwork = true;
        try {
            cbTeam.setSelectedIndex(team0);
        } finally {
            applyingTeamFromNetwork = false;
        }
    }

    public boolean isReady() {
        return isReady;
    }
    public void setIsReady(boolean isReady0) {
        if (isReady == isReady0) { return; }
        isReady = isReady0;
        // humanAiSwitch doubles as the Open/AI selector for host-controlled opponent slots;
        // only drive it from the ready field when the switch is actually showing Ready/NotReady.
        if (allowNetworking && !isOpenAiSlotToggle()) {
            humanAiSwitch.setToggled(isReady);
        }
    }

    public void setMayEdit(boolean mayEdit0) {
        if (mayEdit == mayEdit0) { return; }
        mayEdit = mayEdit0;
        avatarLabel.setEnabled(mayEdit);
        sleeveLabel.setEnabled(mayEdit);
        txtPlayerName.setEnabled(mayEdit);
        nameRandomiser.setEnabled(mayEdit);
        refreshSlotToggle();
        cbTeam.setEnabled(mayEdit);
        if (devModeSwitch != null) {
            devModeSwitch.setEnabled(mayEdit);
        }
        if(allowNetworking) {
            btnDeck.setEnabled(mayEdit);
            btnCommanderDeck.setEnabled(mayEdit);
            btnOathbreakDeck.setEnabled(mayEdit);
            btnTinyLeadersDeck.setEnabled(mayEdit);
            btnDuelCommanderDeck.setEnabled(mayEdit);
            btnTinyLeadersRebornDeck.setEnabled(mayEdit);
            btnBrawlDeck.setEnabled(mayEdit);
            btnSchemeDeck.setEnabled(mayEdit);
            btnPlanarDeck.setEnabled(mayEdit);
            cbArchenemyTeam.setEnabled(mayEdit);
        }
        updateVariantControlsVisibility();

        //if panel has height already, ensure height updated to account for button visibility changes
        if (getHeight() > 0) {
            screen.getPlayersScroll().revalidate();
        }
    }

    public void setMayControl(boolean mayControl0) {
        if (mayControl == mayControl0) { return; }
        mayControl = mayControl0;
        refreshSlotToggle();
    }

    public void setMayRemove(boolean mayRemove0) {
        if (mayRemove == mayRemove0) { return; }
        mayRemove = mayRemove0;
    }

    public FDeckChooser getDeckChooser() {
        return deckChooser;
    }

    public FDeckChooser getCommanderDeckChooser() {
        return lstCommanderDecks;
    }

    public FDeckChooser getOathbreakerDeckChooser() {
        return lstOathbreakerDecks;
    }

    public FDeckChooser getTinyLeadersDeckChooser() {
        return lstTinyLeadersDecks;
    }

    public FDeckChooser getDuelCommanderDeckChooser() {
        return lstDuelCommanderDecks;
    }

    public FDeckChooser getTinyLeadersRebornDeckChooser() {
        return lstTinyLeadersRebornDecks;
    }

    public FDeckChooser getBrawlDeckChooser() {
        return lstBrawlDecks;
    }

    public Deck getDeck() {
        return deckChooser.getDeck();
    }

    public Deck getCommanderDeck() { return lstCommanderDecks.getDeck(); }

    public Deck getOathbreakerDeck() {
        return lstOathbreakerDecks.getDeck();
    }

    public Deck getTinyLeadersDeck() {
        return lstTinyLeadersDecks.getDeck();
    }

    public Deck getDuelCommanderDeck() {
        return lstDuelCommanderDecks.getDeck();
    }

    public Deck getTinyLeadersRebornDeck() {
        return lstTinyLeadersRebornDecks.getDeck();
    }

    public Deck getBrawlDeck() {
        return lstBrawlDecks.getDeck();
    }

    public Deck getSchemeDeck() {
        return lstSchemeDecks.getDeck();
    }

    public Deck getPlanarDeck() {
        return lstPlanarDecks.getDeck();
    }

    public PaperCard getVanguardAvatar() {
        return lstVanguardAvatars.getLstVanguards().getSelectedItem();
    }

    /** Adds a pre-styled FLabel component with the specified title. */
    private FLabel newLabel(String title) {
        return new FLabel.Builder().text(title).font(LABEL_FONT).align(Align.right).build();
    }
    
    private static final ImmutableList<String> genderOptions = ImmutableList.of(Forge.getLocalizer().getMessage("lblMale"), Forge.getLocalizer().getMessage("lblFemale"), Forge.getLocalizer().getMessage("lblAny"));
    private static final ImmutableList<String> typeOptions   = ImmutableList.of(Forge.getLocalizer().getMessage("lblFantasy"), Forge.getLocalizer().getMessage("lblGeneric"), Forge.getLocalizer().getMessage("lblAny"));
    private void getNewName(final Consumer<String> callback) {
        final String title = Forge.getLocalizer().getMessage("lblGetNewRandomName");
        final String message = Forge.getLocalizer().getMessage("lbltypeofName");
        final FSkinImage icon = FOptionPane.QUESTION_ICON;

        FOptionPane.showOptionDialog(message, title, icon, genderOptions, 2, genderIndex -> {
            if (genderIndex == null || genderIndex < 0) {
                callback.accept(null);
                return;
            }

            FOptionPane.showOptionDialog(message, title, icon, typeOptions, 2, typeIndex -> {
                if (typeIndex == null || typeIndex < 0) {
                    callback.accept(null);
                    return;
                }

                generateRandomName(genderOptions.get(genderIndex), typeOptions.get(typeIndex), screen.getPlayerNames(), title, callback);
            });
        });
    }

    private void generateRandomName(final String gender, final String type, final List<String> usedNames, final String title, final Consumer<String> callback) {
        final String newName = NameGenerator.getRandomName(gender, type, usedNames);
        String confirmMsg = Forge.getLocalizer().getMessage("lblconfirmName").replace("%s", newName);
        FOptionPane.showConfirmDialog(confirmMsg, title, Forge.getLocalizer().getMessage("lblUseThisName"), Forge.getLocalizer().getMessage("lblTryAgain"), true, result -> {
            if (result) {
                callback.accept(newName);
            }
            else {
                generateRandomName(gender, type, usedNames, title, callback);
            }
        });
    }

    public boolean isDevMode() {
        return devModeSwitch.isVisible() && devModeSwitch.isToggled();
    }
    public void setIsDevMode(final boolean isDevMode) {
        if (devModeSwitch.isVisible()) {
            devModeSwitch.setToggled(isDevMode);
        }
    }
}
