package forge.screens.home.settings;

import forge.MulliganDefs;
import forge.Singletons;
import forge.StaticData;
import forge.ai.AiProfileUtil;
import forge.control.FControl.CloseAction;
import forge.download.AutoUpdater;
import forge.game.GameLogVerbosity;
import forge.gamemodes.net.server.FServerManager;
import forge.gui.GuiBase;
import forge.gui.GuiUtils;
import forge.gui.UiCommand;
import forge.gui.download.CdnUuidCache;
import forge.gui.framework.FScreen;
import forge.gui.framework.ICDoc;
import forge.gui.util.FontCharacters;
import forge.localinstance.properties.ForgeConstants;
import forge.localinstance.properties.ForgeNetPreferences;
import forge.localinstance.properties.ForgeProfileProperties;
import forge.localinstance.properties.ForgePreferences;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.localinstance.properties.IPreferences;
import forge.menus.LayoutMenu;
import forge.model.FModel;
import forge.player.GamePlayerUtil;
import forge.screens.deckeditor.CDeckEditorUI;
import forge.screens.deckeditor.controllers.CEditorTokenViewer;
import forge.screens.home.quest.DialogChooseSets;
import forge.screens.home.welcome.WelcomeWizardDialog;
import forge.sound.MusicPlaylist;
import forge.sound.SoundSystem;
import forge.toolbox.FComboBox;
import forge.toolbox.FComboBoxPanel;
import forge.toolbox.FLabel;
import forge.toolbox.FOptionPane;
import forge.util.FileUtil;
import forge.util.Localizer;
import forge.view.arcane.PlayArea;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ItemEvent;
import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * Controls the preferences submenu in the home UI.
 *
 * <br><br><i>(C at beginning of class name denotes a control class.)</i>
 *
 */
public enum CSubmenuPreferences implements ICDoc {
    /** */
    SINGLETON_INSTANCE;
    final Localizer localizer = Localizer.getInstance();


    private VSubmenuPreferences view;
    private ForgePreferences prefs;
    private ForgeNetPreferences netPrefs;
    private boolean updating;

    private final List<Pair<JCheckBox, FPref>> lstControls = new ArrayList<>();

    @Override
    public void register() {
    }

    /* (non-Javadoc)
     * @see forge.gui.control.home.IControlSubmenu#update()
     */
    @SuppressWarnings("serial")
    @Override
    public void initialize() {

        this.view = VSubmenuPreferences.SINGLETON_INSTANCE;
        this.prefs = FModel.getPreferences();
        this.netPrefs = FModel.getNetPreferences();

        // This updates variable right now and is not standard
        view.getCbDevMode().addItemListener(arg0 -> {
            if (updating) { return; }
            // prevent changing DEV_MODE while network game running
            if (FServerManager.getInstance().isMatchActive()) {
                System.out.println(localizer.getMessage("CantChangeDevModeWhileNetworkMath"));
                return;
            }

            final boolean toggle = view.getCbDevMode().isSelected();
            prefs.setPref(FPref.DEV_MODE_ENABLED, String.valueOf(toggle));
            ForgePreferences.DEV_MODE = toggle;
            prefs.save();
        });

        // This updates background track immediately and is not standard
        view.getCbEnableMusic().addItemListener(arg0 -> {
            if (updating) { return; }

            final boolean toggle = view.getCbEnableMusic().isSelected();
            prefs.setPref(FPref.UI_ENABLE_MUSIC, String.valueOf(toggle));
            prefs.save();
            SoundSystem.instance.changeBackgroundTrack();
        });

        lstControls.clear(); // just in case
        lstControls.add(Pair.of(view.getCbAnte(), FPref.UI_ANTE));
        lstControls.add(Pair.of(view.getCbAnteMatchRarity(), FPref.UI_ANTE_MATCH_RARITY));
        lstControls.add(Pair.of(view.getCbAnteIncludeBasicLands(), FPref.UI_ANTE_INCLUDE_BASIC_LANDS));
        lstControls.add(Pair.of(view.getCbManaBurn(), FPref.LEGACY_MANABURN));
        lstControls.add(Pair.of(view.getCbOrderCombatants(), FPref.LEGACY_ORDER_COMBATANTS));
        lstControls.add(Pair.of(view.getCbScaleLarger(), FPref.UI_SCALE_LARGER));
        lstControls.add(Pair.of(view.getCbRenderBlackCardBorders(), FPref.UI_RENDER_BLACK_BORDERS));
        lstControls.add(Pair.of(view.getCbShowActionableHighlights(), FPref.UI_SHOW_ACTIONABLE_HIGHLIGHTS));
        lstControls.add(Pair.of(view.getCbShowAutoTapPreview(), FPref.UI_SHOW_AUTOTAP_PREVIEW));
        lstControls.add(Pair.of(view.getCbShowLinkedExileCards(), FPref.UI_SHOW_LINKED_EXILE_CARDS));
        lstControls.add(Pair.of(view.getCbLargeCardViewers(), FPref.UI_LARGE_CARD_VIEWERS));
        lstControls.add(Pair.of(view.getCbSmallDeckViewer(), FPref.UI_SMALL_DECK_VIEWER));
        lstControls.add(Pair.of(view.getCbRandomArtInPools(), FPref.UI_RANDOM_ART_IN_POOLS));
        lstControls.add(Pair.of(view.getCbEnforceDeckLegality(), FPref.ENFORCE_DECK_LEGALITY));
        lstControls.add(Pair.of(view.getCbPerformanceMode(), FPref.PERFORMANCE_MODE));
        //lstControls.add(Pair.of(view.getCbExperimentalRestore(), FPref.MATCH_EXPERIMENTAL_RESTORE));
        lstControls.add(Pair.of(view.getCbOrderHand(), FPref.UI_ORDER_HAND));
        lstControls.add(Pair.of(view.getCbFilteredHands(), FPref.FILTERED_HANDS));
        lstControls.add(Pair.of(view.getCbCloneImgSource(), FPref.UI_CLONE_MODE_SOURCE));
        lstControls.add(Pair.of(view.getCbRemoveSmall(), FPref.DECKGEN_NOSMALL));
        lstControls.add(Pair.of(view.getCbCardBased(), FPref.DECKGEN_CARDBASED));
        lstControls.add(Pair.of(view.getCbRemoveArtifacts(), FPref.DECKGEN_ARTIFACTS));
        lstControls.add(Pair.of(view.getCbSingletons(), FPref.DECKGEN_SINGLETONS));
        lstControls.add(Pair.of(view.getCbEnableAICheats(), FPref.UI_ENABLE_AI_CHEATS));
        lstControls.add(Pair.of(view.getCbAiFlatMonteCarlo(), FPref.MATCH_AI_FLAT_MONTE_CARLO));
        lstControls.add(Pair.of(view.getCbEnableUnknownCards(), FPref.UI_LOAD_UNKNOWN_CARDS));
        lstControls.add(Pair.of(view.getCbAllowCustomCardsDeckConformance(), FPref.ALLOW_CUSTOM_CARDS_IN_DECKS_CONFORMANCE));
        lstControls.add(Pair.of(view.getCbImageFetcher(), FPref.UI_ENABLE_ONLINE_IMAGE_FETCHER));
        lstControls.add(Pair.of(view.getCbDisableCardImages(), FPref.UI_DISABLE_CARD_IMAGES));
        lstControls.add(Pair.of(view.getCbDisplayFoil(), FPref.UI_OVERLAY_FOIL_EFFECT));
        lstControls.add(Pair.of(view.getCbRandomFoil(), FPref.UI_RANDOM_FOIL));
        lstControls.add(Pair.of(view.getCbEnableSounds(), FPref.UI_ENABLE_SOUNDS));
        lstControls.add(Pair.of(view.getCbAltSoundSystem(), FPref.UI_ALT_SOUND_SYSTEM));
        lstControls.add(Pair.of(view.getCbSROptimize(), FPref.UI_SCREENREADER_OPTIMIZE));
        lstControls.add(Pair.of(view.getCbUiForTouchScreen(), FPref.UI_TOUCHSCREEN_OPTIMIZE));
        lstControls.add(Pair.of(view.getCbTimedTargOverlay(), FPref.UI_TIMED_TARGETING_OVERLAY_UPDATES));
        lstControls.add(Pair.of(view.getCbCompactMainMenu(), FPref.UI_COMPACT_MAIN_MENU));
        lstControls.add(Pair.of(view.getCbUseSentry(), FPref.USE_SENTRY));
        lstControls.add(Pair.of(view.getCbCheckSnapshot(), FPref.CHECK_SNAPSHOT_AT_STARTUP));
        lstControls.add(Pair.of(view.getCbPauseWhileMinimized(), FPref.UI_PAUSE_WHILE_MINIMIZED));
        lstControls.add(Pair.of(view.getCbWorkshopSyntax(), FPref.DEV_WORKSHOP_SYNTAX));

        lstControls.add(Pair.of(view.getCbCompactPrompt(), FPref.UI_COMPACT_PROMPT));
        lstControls.add(Pair.of(view.getCbHideReminderText(), FPref.UI_HIDE_REMINDER_TEXT));
        lstControls.add(Pair.of(view.getCbCardTextUseSansSerif(), FPref.UI_CARD_IMAGE_RENDER_USE_SANS_SERIF_FONT));
        lstControls.add(Pair.of(view.getCbCardTextHideReminder(), FPref.UI_CARD_IMAGE_RENDER_HIDE_REMINDER_TEXT));
        lstControls.add(Pair.of(view.getCbOpenPacksIndiv(), FPref.UI_OPEN_PACKS_INDIV));
        lstControls.add(Pair.of(view.getCbTokensInSeparateRow(), FPref.UI_TOKENS_IN_SEPARATE_ROW));
        lstControls.add(Pair.of(view.getCbSeparateCombatStacks(), FPref.UI_SEPARATE_COMBAT_STACKS));
        lstControls.add(Pair.of(view.getCbManaLostPrompt(), FPref.UI_MANA_LOST_PROMPT));
        lstControls.add(Pair.of(view.getCbAutoClosePlanarDiceResult(), FPref.UI_AUTO_CLOSE_PLANAR_DICE_RESULT));
        lstControls.add(Pair.of(view.getCbEscapeEndsTurn(), FPref.UI_ALLOW_ESC_TO_END_TURN));
        lstControls.add(Pair.of(view.getCbDetailedPaymentDesc(), FPref.UI_DETAILED_SPELLDESC_IN_PROMPT));
        lstControls.add(Pair.of(view.getCbGrayText(), FPref.UI_GRAY_INACTIVE_TEXT));
        lstControls.add(Pair.of(view.getCbShowStormCount(), FPref.UI_SHOW_STORM_COUNT_IN_PROMPT));
        lstControls.add(Pair.of(view.getCbRemindOnPriority(), FPref.UI_REMIND_ON_PRIORITY));

        lstControls.add(Pair.of(view.getCbFilterLandsByColorId(), FPref.UI_FILTER_LANDS_BY_COLOR_IDENTITY));
        lstControls.add(Pair.of(view.getCbLoadCardsLazily(), FPref.LOAD_CARD_SCRIPTS_LAZILY));
        lstControls.add(Pair.of(view.getCbLoadArchivedFormats(), FPref.LOAD_ARCHIVED_FORMATS));
        lstControls.add(Pair.of(view.getCbSmartCardArtSelectionOpt(), FPref.UI_SMART_CARD_ART));
        lstControls.add(Pair.of(view.getCbShowDraftRanking(), FPref.UI_OVERLAY_DRAFT_RANKING));
        lstControls.add(Pair.of(view.getCbAiPicker(), FPref.UI_ENABLE_AI_PICKER));

        for (final Pair<JCheckBox, FPref> kv : lstControls) {
          kv.getKey().addItemListener(arg0 -> {
              if (updating) { return; }

              prefs.setPref(kv.getValue(), String.valueOf(kv.getKey().isSelected()));
              prefs.save();
          });
        }

        view.getCbSmartCardArtSelectionOpt().addItemListener(e -> {
            if (updating) { return; }
            boolean isEnabled = e.getStateChange() == ItemEvent.SELECTED;
            FModel.getMagicDb().setEnableSmartCardArtSelection(isEnabled);
        });

        view.getCbAllowCustomCardsDeckConformance().addItemListener(e ->
                StaticData.instance().setAllowCustomCardsInDecksConformance(view.getCbAllowCustomCardsDeckConformance().isSelected()));

        updateExcludedSetsButton();
        view.getBtnExcludedSets().setCommand((UiCommand) CSubmenuPreferences.this::chooseExcludedSets);

        view.getBtnReset().setCommand((UiCommand) CSubmenuPreferences.this::resetForgeSettingsToDefault);

        view.getBtnReplayWelcomeWizard().setCommand((UiCommand) WelcomeWizardDialog::replay);

        view.getBtnDeleteEditorUI().setCommand((UiCommand) CSubmenuPreferences.this::resetDeckEditorLayout);

        view.getBtnDeleteWorkshopUI().setCommand((UiCommand) CSubmenuPreferences.this::resetWorkshopLayout);

        view.getBtnDeleteMatchUI().setCommand((UiCommand) CSubmenuPreferences.this::resetMatchScreenLayout);

        view.getBtnUserProfileUI().setCommand((UiCommand) CSubmenuPreferences.this::openUserProfileDirectory);

        view.getBtnDeckDirectoryUI().setCommand((UiCommand) CSubmenuPreferences.this::changeDeckDirectory);

        view.getBtnClearImageCache().setCommand((UiCommand) CSubmenuPreferences.this::clearImageCache);

        view.getBtnTokenPreviewer().setCommand((UiCommand) CSubmenuPreferences.this::openTokenPreviewer);

        view.getBtnContentDirectoryUI().setCommand((UiCommand) CSubmenuPreferences.this::openContentDirectory);
        view.getCbCheckSnapshot().addItemListener(e -> {
            Singletons.getView().getNavigationBar().setUpdaterVisibility();
            prefs.save();
        });

        initializeGameLogVerbosityComboBox();
        initializeCloseActionComboBox();
        initializeDefaultFontSizeComboBox();
        initializeFontFamilyComboBox(view.getCbpFontFamilyComboBoxPanel(), FPref.UI_FONT_FAMILY);
        initializeFontFamilyComboBox(view.getCbpCardTextFontFamilyComboBoxPanel(), FPref.UI_CARD_IMAGE_RENDER_FONT_FAMILY);
        initializeCardArtFormatComboBox();
        initializeCardArtPreference();
        initializeCardDownloadLanguageComboBox();
        initializeAutoUpdaterComboBox();
        initializeServerUPnPComboBox();
        initializeMulliganRuleComboBox();
        initializeAiProfilesComboBox();
        initializeAiSideboardingModeComboBox();
        initializeAiTimeoutComboBox();
        initializeSoundSetsComboBox();
        initializeMusicSetsComboBox();
        initializeStackAdditionsComboBox();
        initializeLandPlayedComboBox();
        initializeColorIdentityCombobox();
        initializeSwitchStatesCombobox();
        initializeAutoDecisionModeComboBox();
        initializeStackGroupPermanentsComboBox();
        initializeMaxStackDepthComboBox();
        initializeCounterDisplayTypeComboBox();
        initializeCounterDisplayLocationComboBox();
        initializeGraveyardOrderingComboBox();
        initializeUndoModeComboBox();
        initializePlayerNameButton();
        initializeServerPortButton();
        initializeAfkTimeoutButton();
        initializeDefaultLanguageComboBox();
        initializeActionableHighlightColorField();

        disableLazyLoading();
    }

    private void initializeActionableHighlightColorField() {
        final forge.toolbox.FTextField field = view.getTxtActionableHighlightColor();
        field.setText(prefs.getPref(FPref.UI_ACTIONABLE_HIGHLIGHT_COLOR));
        field.addFocusListener(new java.awt.event.FocusAdapter() {
            @Override public void focusLost(java.awt.event.FocusEvent e) { saveActionableHighlightColor(field); }
        });
        field.addActionListener(e -> saveActionableHighlightColor(field));
    }

    private void saveActionableHighlightColor(forge.toolbox.FTextField field) {
        if (updating) return;
        String normalized = normalizeHexColor(field.getText());
        if (normalized == null) {
            // Invalid input: revert the field to the persisted value rather than silently keeping garbage.
            field.setText(prefs.getPref(FPref.UI_ACTIONABLE_HIGHLIGHT_COLOR));
            return;
        }
        field.setText(normalized);
        prefs.setPref(FPref.UI_ACTIONABLE_HIGHLIGHT_COLOR, normalized);
        prefs.save();
    }

    /** Accepts a case-insensitive 6-char RGB hex; returns it uppercased, or
     *  null when input isn't 6 hex characters. */
    private static String normalizeHexColor(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.length() != 6 || !s.matches("[0-9A-Fa-f]{6}")) return null;
        return s.toUpperCase();
    }

    /* (non-Javadoc)
     * @see forge.gui.control.home.IControlSubmenu#update()
     */
    @Override
    public void update() {
        updating = true; //prevent itemStateChanged causing prefs to be saved or other logic occurring while updating values

        this.view = VSubmenuPreferences.SINGLETON_INSTANCE;
        this.prefs = FModel.getPreferences();

        setPlayerNameButtonText();
        view.getCbDevMode().setSelected(ForgePreferences.DEV_MODE);
        view.getCbEnableMusic().setSelected(prefs.getPrefBoolean(FPref.UI_ENABLE_MUSIC));

        for(final Pair<JCheckBox, FPref> kv: lstControls) {
            kv.getKey().setSelected(prefs.getPrefBoolean(kv.getValue()));
        }
        view.getTxtActionableHighlightColor().setText(prefs.getPref(FPref.UI_ACTIONABLE_HIGHLIGHT_COLOR));
        // The welcome wizard can change these after the screen was built
        initializeStackGroupPermanentsComboBox();
        initializeUndoModeComboBox();
        initializeDefaultLanguageComboBox();
        view.getCbpCardDownloadLangComboBoxPanel().setSelectedItem(savedCardDownloadLanguageLabel());
        view.reloadShortcuts();

        SwingUtilities.invokeLater(() -> view.getCbRemoveSmall().requestFocusInWindow());

        updating = false;
    }

    private void resetForgeSettingsToDefault() {
        final String userPrompt =localizer.getMessage("AresetForgeSettingsToDefault");
        if (FOptionPane.showConfirmDialog(userPrompt, localizer.getMessage("TresetForgeSettingsToDefault"))) {
            final ForgePreferences prefs = FModel.getPreferences();
            prefs.reset();
            netPrefs.reset();
            prefs.save();
            netPrefs.save();
            update();
            Singletons.getControl().restartForge();
        }
    }

    private void updateExcludedSetsButton() {
        view.getBtnExcludedSets().setText(localizer.getMessage("lblExcludedSetsCount", FModel.getExcludedEditionCodes().size()));
    }

    private void chooseExcludedSets() {
        DialogChooseSets.forExcludedSets(this::updateExcludedSetsButton);
    }

    private void resetDeckEditorLayout() {
        final String userPrompt =localizer.getMessage("AresetDeckEditorLayout");
        if (FOptionPane.showConfirmDialog(userPrompt, localizer.getMessage("TresetDeckEditorLayout"))) {
            if (FScreen.DECK_EDITOR_CONSTRUCTED.deleteLayoutFile()) {
                FOptionPane.showMessageDialog(localizer.getMessage("OKresetDeckEditorLayout"));
            }
        }
    }

    private void resetWorkshopLayout() {
        final String userPrompt =localizer.getMessage("AresetWorkshopLayout");
        if (FOptionPane.showConfirmDialog(userPrompt, localizer.getMessage("TresetWorkshopLayout"))) {
            if (FScreen.WORKSHOP_SCREEN.deleteLayoutFile()) {
                FOptionPane.showMessageDialog(localizer.getMessage("OKresetWorkshopLayout"));
            }
        }
    }

    private void resetMatchScreenLayout() {
        final String userPrompt =localizer.getMessage("AresetMatchScreenLayout");
        if (FOptionPane.showConfirmDialog(userPrompt, localizer.getMessage("TresetMatchScreenLayout"))) {
            if (FScreen.deleteMatchLayoutFile()) {
                FOptionPane.showMessageDialog(localizer.getMessage("OKresetMatchScreenLayout"));
            }
        }
    }

    private void openUserProfileDirectory() {
        try {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(new File(ForgeConstants.USER_DIR));
            }
        } catch(final Exception e) {
            System.out.println("Unable to open Directory: " + e.toString());
        }
    }

    private void changeDeckDirectory() {
        final JFileChooser chooser = new JFileChooser(ForgeConstants.DECK_BASE_DIR);
        chooser.setDialogTitle(localizer.getMessage("lblChooseDeckDirectory"));
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        chooser.setAcceptAllFileFilterUsed(false);

        if (chooser.showOpenDialog(null) != JFileChooser.APPROVE_OPTION) {
            return;
        }

        final File selectedDir = chooser.getSelectedFile();
        if (selectedDir == null) {
            return;
        }

        final File oldDeckDir = new File(ForgeConstants.DECK_BASE_DIR);
        final File newDeckDir = selectedDir.getAbsoluteFile();

        final boolean isSameDeckDirectory = isSameDirectory(oldDeckDir, newDeckDir);
        try {
            if (!isSameDeckDirectory && isNestedDeckDirectory(oldDeckDir, newDeckDir)) {
                FOptionPane.showErrorDialog(
                    localizer.getMessage("lblDeckDirectoryNestedError"),
                    localizer.getMessage("lblChooseDeckDirectory")
                );
                return;
            }
        } catch (final IOException e) {
            FOptionPane.showErrorDialog(
                localizer.getMessage("lblDeckMigrationFailed", e.getMessage()),
                localizer.getMessage("lblError")
            );
            return;
        }

        try {
            ensureWritableDirectory(newDeckDir);
        } catch (final IOException e) {
            FOptionPane.showErrorDialog(
                localizer.getMessage("lblDeckDirectoryNotWritable"),
                localizer.getMessage("lblError")
            );
            return;
        }

        if (!isSameDeckDirectory) {
            final boolean hasDeckFilesToCopy;
            try {
                hasDeckFilesToCopy = containsFiles(oldDeckDir, true);
            } catch (final IOException e) {
                FOptionPane.showErrorDialog(
					localizer.getMessage("lblDeckMigrationFailed", e.getMessage()),
                    localizer.getMessage("lblError")
				);
                return;
            }

            if (
				hasDeckFilesToCopy &&
                FOptionPane.showConfirmDialog(
                    localizer.getMessage("lblMigrateDecksPrompt", oldDeckDir.getAbsolutePath(), newDeckDir.getAbsolutePath()),
					localizer.getMessage("lblMigrateDecksTitle"),
					localizer.getMessage("lblYes"),
					localizer.getMessage("lblNo"),
					false
	            )
			) {
                final AtomicInteger copiedFiles = new AtomicInteger();
                final AtomicInteger skippedFiles = new AtomicInteger();
                try {
                    copyDeckDirectory(oldDeckDir, newDeckDir, copiedFiles, skippedFiles);
                } catch (final IOException | RuntimeException e) {
                    FOptionPane.showErrorDialog(localizer.getMessage("lblDeckMigrationFailed", e.getMessage()),
                            localizer.getMessage("lblError"));
                    return;
                }

                final String deckDir = getDirectoryPath(newDeckDir);
                ForgeProfileProperties.setDecksDir(deckDir);
                FOptionPane.showMessageDialog(
                    localizer.getMessage(
						"lblDeckDirectoryChangeRestartMigrated",
						deckDir,
                        String.valueOf(copiedFiles.get()),
						String.valueOf(skippedFiles.get())
					),
                    localizer.getMessage("lblRestartRequired"));
                return;
            }
        }

        final String deckDir = getDirectoryPath(newDeckDir);
        ForgeProfileProperties.setDecksDir(deckDir);
        FOptionPane.showMessageDialog(
			localizer.getMessage("lblDeckDirectoryChangeRestart", deckDir),
            localizer.getMessage("lblRestartRequired")
		);
    }

    private static String getDirectoryPath(final File dir) {
        String deckDir = dir.getAbsolutePath();
        if (!deckDir.endsWith(File.separator)) {
            deckDir += File.separator;
        }
        return deckDir;
    }

    private static void ensureWritableDirectory(final File dir) throws IOException {
        final Path path = dir.toPath();
        Files.createDirectories(path);

        if (!Files.isDirectory(path)) {
            throw new IOException(dir.getAbsolutePath());
        }

        final Path testFile = Files.createTempFile(path, "forge-deck-dir-test-", ".tmp");
        Files.deleteIfExists(testFile);
    }

    private static boolean containsFiles(final File dir, final boolean recursive) throws IOException {
        if (!dir.isDirectory()) {
            return false;
        }
        if (!recursive) {
            final File[] files = dir.listFiles(File::isFile);
            return files != null && files.length > 0;
        }
        try (Stream<Path> paths = Files.walk(dir.toPath())) {
            return paths.anyMatch(Files::isRegularFile);
        }
    }

    private static boolean isSameDirectory(final File oldDeckDir, final File newDeckDir) {
        try {
            return oldDeckDir.getCanonicalFile().equals(newDeckDir.getCanonicalFile());
        } catch (final IOException e) {
            return oldDeckDir.getAbsoluteFile().equals(newDeckDir.getAbsoluteFile());
        }
    }

    private static boolean isNestedDeckDirectory(final File oldDeckDir, final File newDeckDir) throws IOException {
        final Path oldPath = oldDeckDir.getCanonicalFile().toPath();
        final Path newPath = newDeckDir.getCanonicalFile().toPath();
        return !oldPath.equals(newPath) && (oldPath.startsWith(newPath) || newPath.startsWith(oldPath));
    }

    private static void copyDeckDirectory(
        final File oldDeckDir,
        final File newDeckDir,
        final AtomicInteger copiedFiles,
        final AtomicInteger skippedFiles
    ) throws IOException {
        final Path sourcePath = oldDeckDir.toPath();
        final Path targetPath = newDeckDir.toPath();

        Files.walkFileTree(sourcePath, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(final Path dir, final BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(targetPath.resolve(sourcePath.relativize(dir)));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(final Path file, final BasicFileAttributes attrs) throws IOException {
                final Path targetFile = targetPath.resolve(sourcePath.relativize(file));
                if (Files.exists(targetFile)) {
                    skippedFiles.incrementAndGet();
                    return FileVisitResult.CONTINUE;
                }
                Files.createDirectories(targetFile.getParent());
                Files.copy(file, targetFile);
                copiedFiles.incrementAndGet();
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private void clearImageCache() {
        try {
            GuiBase.getInterface().clearImageCache();
        } catch(final Exception e) {
            System.out.println("Unable to clear cache: " + e.toString());
        }
    }

    private void openTokenPreviewer() {
        Singletons.getControl().setCurrentScreen(FScreen.TOKEN_VIEWER);
        CDeckEditorUI.SINGLETON_INSTANCE.setEditorController(
                new CEditorTokenViewer(CDeckEditorUI.SINGLETON_INSTANCE.getCDetailPicture()));
    }

    private void openContentDirectory() {
        try {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(new File(ForgeConstants.CACHE_DIR));
            }
        } catch(final Exception e) {
            System.out.println("Unable to open Directory: " + e.toString());
        }
    }

    private void initializeGameLogVerbosityComboBox() {
        final FPref userSetting = FPref.DEV_LOG_ENTRY_TYPE;
        final FComboBoxPanel<GameLogVerbosity> panel = this.view.getGameLogVerbosityComboBoxPanel();
        final FComboBox<GameLogVerbosity> comboBox = createComboBox(GameLogVerbosity.values(), userSetting);
        final GameLogVerbosity selectedItem = GameLogVerbosity.fromString(this.prefs.getPref(userSetting));
        panel.setComboBox(comboBox, selectedItem);

        view.getBtnCustomLogSettings().setCommand(
                (UiCommand) LayoutMenu::showCustomLogCategoriesDialog);
        view.getBtnCustomLogSettings().setEnabled(selectedItem == GameLogVerbosity.CUSTOM);
        comboBox.addItemListener(e -> {
            view.getBtnCustomLogSettings().setEnabled(
                    comboBox.getSelectedItem() == GameLogVerbosity.CUSTOM);
        });
    }

    private void initializeCloseActionComboBox() {
        final FComboBoxPanel<CloseAction> panel = this.view.getCloseActionComboBoxPanel();
        final FComboBox<CloseAction> comboBox = new FComboBox<>(CloseAction.values());
        comboBox.addItemListener(e -> Singletons.getControl().setCloseAction(comboBox.getSelectedItem()));
        panel.setComboBox(comboBox, Singletons.getControl().getCloseAction());
    }

    private void initializeDefaultLanguageComboBox() {
        final String[] choices = ForgeConstants.getAvailableLanguages().toArray(new String[0]);
        final FPref userSetting = FPref.UI_LANGUAGE;
        final FComboBoxPanel<String> panel = this.view.getCbpDefaultLanguageComboBoxPanel();
        final FComboBox<String> comboBox = createComboBox(choices, userSetting);
        final String selectedItem = this.prefs.getPref(userSetting);
        panel.setComboBox(comboBox, selectedItem);
    }

    private void initializeAutoUpdaterComboBox() {
        // TODO: Ideally we would filter out update paths based on the type of Forge people have
        final String[] updatePaths = AutoUpdater.updateChannels;
        final FPref updatePreference = FPref.AUTO_UPDATE;
        final FComboBoxPanel<String> panel = this.view.getCbpAutoUpdater();
        final FComboBox<String> comboBox = createComboBox(updatePaths, updatePreference);
        final String selectedItem = this.prefs.getPref(updatePreference);
        panel.setComboBox(comboBox, selectedItem);
    }

    private void initializeCardDownloadLanguageComboBox() {
        final Map<String, String> cardLangMapping = ForgeConstants.getScryfallCardLanguageMapping();
        final String[] localizedOptions = cardLangMapping.keySet().toArray(new String[0]);

        final FPref cardLangPreference = FPref.UI_CARD_DOWNLOAD_LANG;

        final FComboBoxPanel<String> panel = this.view.getCbpCardDownloadLangComboBoxPanel();
        final FComboBox<String> comboBox = createLocalizedComboBox(localizedOptions, cardLangPreference, cardLangMapping);
        comboBox.addItemListener(e -> applyPreferredLanguageAvailability());

        panel.setComboBox(comboBox, savedCardDownloadLanguageLabel());

        final JCheckBox cbPreferLang = this.view.getCbPreferLangForUniqueCards();
        cbPreferLang.setSelected(this.prefs.getPrefBoolean(FPref.UI_PREFER_LANG_FOR_UNIQUE_CARDS));
        cbPreferLang.addItemListener(e -> {
            this.prefs.setPref(FPref.UI_PREFER_LANG_FOR_UNIQUE_CARDS, String.valueOf(cbPreferLang.isSelected()));
            this.prefs.save();
            applyPreferredLanguageAvailability();
        });

        applyPreferredLanguageAvailability();
    }

    private String savedCardDownloadLanguageLabel() {
        final String savedCode = this.prefs.getPref(FPref.UI_CARD_DOWNLOAD_LANG);
        return ForgeConstants.getScryfallCardLanguageMapping().entrySet().stream()
                .filter(entry -> entry.getValue().equals(savedCode))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElse("English");
    }

    private void applyPreferredLanguageAvailability() {
        String langCode = this.prefs.getPref(FPref.UI_CARD_DOWNLOAD_LANG);
        boolean preferForUnique = this.prefs.getPrefBoolean(FPref.UI_PREFER_LANG_FOR_UNIQUE_CARDS);
        if (!preferForUnique || langCode == null || langCode.isEmpty() || "en".equalsIgnoreCase(langCode)) {
            FModel.getMagicDb().setPreferredLanguageAvailability(null);
        } else {
            FModel.getMagicDb().setPreferredLanguageAvailability((setCode, cn) -> CdnUuidCache.isAvailableInLanguage(setCode, cn, langCode));
        }
    }

    private void initializeServerUPnPComboBox() {
        // Step 1: Define the localized strings and mappings
        final Map<String, String> upnpPreferenceMapping = ForgeConstants.getUPnPPreferenceMapping();
        final String[] localizedOptions = upnpPreferenceMapping.keySet().toArray(new String[0]); // Localized strings

        // Step 2: Get the preference key
        final ForgeNetPreferences.FNetPref uPnPPreference = ForgeNetPreferences.FNetPref.UPnP;

        // Step 3: Create the combo box with localized strings
        final FComboBoxPanel<String> panel = this.view.getCbpServerUPnPOption();
        final FComboBox<String> comboBox = createLocalizedComboBox(localizedOptions, uPnPPreference, upnpPreferenceMapping);

        // Step 4: Pre-select the localized value based on the saved internal value
        final String savedInternalValue = this.netPrefs.getPref(uPnPPreference);
        final String selectedLocalizedValue = upnpPreferenceMapping.entrySet()
                .stream()
                .filter(entry -> entry.getValue().equals(savedInternalValue))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElse(localizer.getMessage("lblAsk")); // Default value

        panel.setComboBox(comboBox, selectedLocalizedValue);
    }


    private void initializeMulliganRuleComboBox() {
        final String [] choices = MulliganDefs.getMulliganRuleNames();
        final FPref userSetting = FPref.MULLIGAN_RULE;
        final FComboBoxPanel<String> panel = this.view.getCbpMulliganRule();
        final FComboBox<String> comboBox = createComboBox(choices, userSetting);
        final String selectedItem = this.prefs.getPref(userSetting);
        comboBox.addItemListener(e -> StaticData.instance().setMulliganRule(MulliganDefs.GetRuleByName(prefs.getPref(FPref.MULLIGAN_RULE))));
        panel.setComboBox(comboBox, selectedItem);
    }

    private void initializeDefaultFontSizeComboBox() {
        final String [] choices = {"10", "11", "12", "13", "14", "15", "16", "17", "18"};
        final FPref userSetting = FPref.UI_DEFAULT_FONT_SIZE;
        final FComboBoxPanel<String> panel = this.view.getCbpDefaultFontSizeComboBoxPanel();
        final FComboBox<String> comboBox = createComboBox(choices, userSetting);
        final String selectedItem = this.prefs.getPref(userSetting);
        panel.setComboBox(comboBox, selectedItem);
    }

    private void initializeFontFamilyComboBox(final FComboBoxPanel<String> panel, final FPref userSetting) {
        final String defaultLabel = localizer.getMessage("lblDefault");
        final Map<String, String> mapping = new LinkedHashMap<>();
        mapping.put(defaultLabel, "");
        for (final String family : GuiUtils.getInstalledFontFamilies()) {
            mapping.put(family, family);
        }
        final FComboBox<String> comboBox = new FComboBox<>(mapping.keySet().toArray(new String[0]));
        comboBox.putClientProperty("JComboBox.isTableCellEditor", Boolean.TRUE); //arrow keys move through the list without choosing each font they pass
        comboBox.addItemListener(e -> {
            if (e.getStateChange() != ItemEvent.SELECTED) {
                return;
            }
            final String family = mapping.get(comboBox.getSelectedItem());
            final String saved = this.prefs.getPref(userSetting);
            if (family.equals(saved)) {
                return; //also the selection put back after a cancel
            }
            final String warning = family.isEmpty() ? null : FontCharacters.getMissingWarning(this.prefs.getPref(FPref.UI_LANGUAGE),
                    FileUtil::readFile, new Font(family, Font.PLAIN, 1)::canDisplay);
            if (warning != null && !FOptionPane.showConfirmDialog(warning, family, localizer.getMessage("lblApplyAnyway"), localizer.getMessage("lblCancel"), false)) {
                SwingUtilities.invokeLater(() -> comboBox.setSelectedItem(mapping.containsKey(saved) ? saved : defaultLabel));
                return;
            }
            this.prefs.setPref(userSetting, family);
            this.prefs.save();
        });
        final String saved = this.prefs.getPref(userSetting);
        panel.setComboBox(comboBox, mapping.containsKey(saved) ? saved : defaultLabel);
    }

    private void initializeCardArtFormatComboBox() {
        final String [] choices = {"Full", "Crop"};
        final FPref userSetting = FPref.UI_CARD_ART_FORMAT;
        final FComboBoxPanel<String> panel = this.view.getCbpCardArtFormatComboBoxPanel();
        final FComboBox<String> comboBox = createComboBox(choices, userSetting);
        final String selectedItem = this.prefs.getPref(userSetting);
        panel.setComboBox(comboBox, selectedItem);
    }

    private void initializeAiProfilesComboBox() {
        final FPref userSetting = FPref.UI_CURRENT_AI_PROFILE;
        final FComboBoxPanel<String> panel = this.view.getAiProfilesComboBoxPanel();
        final FComboBox<String> comboBox = createComboBox(AiProfileUtil.getProfilesArray(), userSetting);
        final String selectedItem = this.prefs.getPref(userSetting);
        panel.setComboBox(comboBox, selectedItem);
    }

    private void initializeAiSideboardingModeComboBox() {
        final FPref userSetting = FPref.MATCH_AI_SIDEBOARDING_MODE;
        final FComboBoxPanel<String> panel = this.view.getAiSideboardingModeComboBoxPanel();
        final FComboBox<String> comboBox = createComboBox(new String[] {"Off", "AI", "Human For AI"}, userSetting);
        final String selectedItem = this.prefs.getPref(userSetting);
        panel.setComboBox(comboBox, selectedItem);
        comboBox.addActionListener(actionEvent -> AiProfileUtil.setAiSideboardingMode(AiProfileUtil.AISideboardingMode.normalizedValueOf(comboBox.getSelectedItem())));
    }

    private void initializeAiTimeoutComboBox() {
        final FPref userSetting = FPref.MATCH_AI_TIMEOUT;
        final FComboBoxPanel<String> panel = this.view.getAiTimeoutComboBox();
        final FComboBox<String> comboBox = createComboBox(new String[] {"5", "10", "60", "120", "240", "300", "600"}, userSetting);
        final String selectedItem = this.prefs.getPref(userSetting);
        panel.setComboBox(comboBox, selectedItem);
    }

    private void initializeSoundSetsComboBox() {
        final FPref userSetting = FPref.UI_CURRENT_SOUND_SET;
        final FComboBoxPanel<String> panel = this.view.getSoundSetsComboBoxPanel();
        final FComboBox<String> comboBox = createComboBox(SoundSystem.instance.getAvailableSoundSets(), userSetting);
        final String selectedItem = this.prefs.getPref(userSetting);
        panel.setComboBox(comboBox, selectedItem);
        comboBox.addActionListener(actionEvent -> SoundSystem.instance.invalidateSoundCache());
    }

    private void initializeMusicSetsComboBox() {
        final FPref userSetting = FPref.UI_CURRENT_MUSIC_SET;
        final FComboBoxPanel<String> panel = this.view.getMusicSetsComboBoxPanel();
        final FComboBox<String> comboBox = createComboBox(SoundSystem.getAvailableMusicSets(), userSetting);
        final String selectedItem = this.prefs.getPref(userSetting);
        panel.setComboBox(comboBox, selectedItem);
        comboBox.addActionListener(actionEvent -> {
            MusicPlaylist.invalidateMusicPlaylist();
            SoundSystem.instance.changeBackgroundTrack();
        });
    }

    private void initializeCardArtPreference() {
        final String latestOpt = Localizer.getInstance().getMessage("latestArtOpt");
        final String originalOpt = Localizer.getInstance().getMessage("originalArtOpt");
        final String originalBlackOpt = Localizer.getInstance().getMessage("originalBlackBorderArtOpt");
        final String [] choices = {latestOpt, originalOpt, originalBlackOpt};
        final FPref uiPreferredArt = FPref.UI_PREFERRED_ART;

        final FComboBoxPanel<String> panel = this.view.getCbpCardArtPreference();
        final FComboBox<String> comboBox = new FComboBox<>(choices);
        comboBox.addItemListener(e -> {
            String artPreference = comboBox.getSelectedItem();
            if (artPreference == null)
                artPreference = latestOpt;  // default, just in case
            boolean latestArt = artPreference.equalsIgnoreCase(latestOpt);
            boolean blackBorder = artPreference.equalsIgnoreCase(originalBlackOpt);
            boolean coreExpFilter = FModel.getMagicDb().isCoreExpansionOnlyFilterSet();
            FModel.getMagicDb().setCardArtPreference(latestArt, coreExpFilter, blackBorder);
            String preferenceOpt = FModel.getMagicDb().getCardArtPreferenceName();
            CSubmenuPreferences.this.prefs.setPref(uiPreferredArt, preferenceOpt);
            CSubmenuPreferences.this.prefs.save();
        });
        final String selectedItem = FModel.getMagicDb().cardArtPreferenceIsLatest() ? latestOpt
                : (FModel.getMagicDb().cardArtPreferenceIsBlackBorder() ? originalBlackOpt : originalOpt);
        panel.setComboBox(comboBox, selectedItem);

        final JCheckBox coreExpFilter = this.view.getCbCardArtCoreExpansionsOnlyOpt();
        boolean selected = FModel.getMagicDb().isCoreExpansionOnlyFilterSet();
        coreExpFilter.setSelected(selected);
        coreExpFilter.addItemListener(e -> {
            boolean latestArt = FModel.getMagicDb().cardArtPreferenceIsLatest();
            boolean blackBorder = FModel.getMagicDb().cardArtPreferenceIsBlackBorder();
            boolean coreExpFilter1 = e.getStateChange() == ItemEvent.SELECTED;
            FModel.getMagicDb().setCardArtPreference(latestArt, coreExpFilter1, blackBorder);
            String preferenceOpt = FModel.getMagicDb().getCardArtPreferenceName();
            CSubmenuPreferences.this.prefs.setPref(uiPreferredArt, preferenceOpt);
            CSubmenuPreferences.this.prefs.save();
        });
    }

    private void initializeStackAdditionsComboBox() {
        final String[] elems = {ForgeConstants.STACK_EFFECT_NOTIFICATION_NEVER, ForgeConstants.STACK_EFFECT_NOTIFICATION_ALWAYS,
                ForgeConstants.STACK_EFFECT_NOTIFICATION_AI_AND_TRIGGERED};
        final FPref userSetting = FPref.UI_STACK_EFFECT_NOTIFICATION_POLICY;
        final FComboBoxPanel<String> panel = this.view.getCbpStackAdditionsComboBoxPanel();
        final FComboBox<String> comboBox = createComboBox(elems, userSetting);
        final String selectedItem = this.prefs.getPref(userSetting);
        panel.setComboBox(comboBox, selectedItem);
    }

    private void initializeLandPlayedComboBox() {
        final String[] elems = {ForgeConstants.LAND_PLAYED_NOTIFICATION_NEVER, ForgeConstants.LAND_PLAYED_NOTIFICATION_ALWAYS,
                ForgeConstants.LAND_PLAYED_NOTIFICATION_ALWAYS_FOR_NONBASIC_LANDS, ForgeConstants.LAND_PLAYED_NOTIFICATION_AI,
                ForgeConstants.LAND_PLAYED_NOTIFICATION_AI_FOR_NONBASIC_LANDS};
        final FPref userSetting = FPref.UI_LAND_PLAYED_NOTIFICATION_POLICY;
        final FComboBoxPanel<String> panel = this.view.getCbpLandPlayedComboBoxPanel();
        final FComboBox<String> comboBox = createComboBox(elems, userSetting);
        final String selectedItem = this.prefs.getPref(userSetting);
        panel.setComboBox(comboBox, selectedItem);
    }

    private void initializeColorIdentityCombobox() {
        final String[] elems = {ForgeConstants.DISP_CURRENT_COLORS_NEVER, ForgeConstants.DISP_CURRENT_COLORS_CHANGED,
            ForgeConstants.DISP_CURRENT_COLORS_MULTICOLOR, ForgeConstants.DISP_CURRENT_COLORS_MULTI_OR_CHANGED,
            ForgeConstants.DISP_CURRENT_COLORS_ALWAYS};
        final FPref userSetting = FPref.UI_DISPLAY_CURRENT_COLORS;
        final FComboBoxPanel<String> panel = this.view.getDisplayColorIdentity();
        final FComboBox<String> comboBox = createComboBox(elems, userSetting);
        final String selectedItem = this.prefs.getPref(userSetting);
        panel.setComboBox(comboBox, selectedItem);
    }

    private void initializeSwitchStatesCombobox() {
        final String[] elems = {ForgeConstants.SWITCH_CARDSTATES_DECK_NEVER, ForgeConstants.SWITCH_CARDSTATES_DECK_HOVER, ForgeConstants.SWITCH_CARDSTATES_DECK_ALWAYS};
        final FPref userSetting = FPref.UI_SWITCH_STATES_DECKVIEW;
        final FComboBoxPanel<String> panel = this.view.getSwitchStates();
        final FComboBox<String> comboBox = createComboBox(elems, userSetting);
        final String selectedItem = this.prefs.getPref(userSetting);
        panel.setComboBox(comboBox, selectedItem);
    }

    private void initializeAutoDecisionModeComboBox() {
        final String[] elems = {
            ForgeConstants.AUTO_DECISION_PER_CARD,
            ForgeConstants.AUTO_DECISION_PER_ABILITY,
            ForgeConstants.AUTO_DECISION_PER_ABILITY_SESSION,
            ForgeConstants.AUTO_DECISION_PER_ABILITY_INSTALL,
        };
        final FPref userSetting = FPref.UI_AUTO_DECISION_MODE;
        final FComboBoxPanel<String> panel = this.view.getAutoDecisionModeComboBoxPanel();
        final FComboBox<String> comboBox = createComboBox(elems, userSetting);
        final String selectedItem = this.prefs.getPref(userSetting);
        panel.setComboBox(comboBox, selectedItem);
    }

    private void initializeUndoModeComboBox() {
        final String[] elems = {ForgeConstants.UNDO_MODE_OFF, ForgeConstants.UNDO_MODE_SINGLE, ForgeConstants.UNDO_MODE_FREE};
        final FPref userSetting = FPref.UI_UNDO_MODE;
        final FComboBoxPanel<String> panel = this.view.getCbpUndoMode();
        final FComboBox<String> comboBox = createComboBox(elems, userSetting);
        final String selectedItem = this.prefs.getPref(userSetting);
        panel.setComboBox(comboBox, selectedItem);
    }

    private void initializeGraveyardOrderingComboBox() {
        final String[] elems = {ForgeConstants.GRAVEYARD_ORDERING_NEVER, ForgeConstants.GRAVEYARD_ORDERING_OWN_CARDS,
                ForgeConstants.GRAVEYARD_ORDERING_ALWAYS};
        final FPref userSetting = FPref.UI_ALLOW_ORDER_GRAVEYARD_WHEN_NEEDED;
        final FComboBoxPanel<String> panel = this.view.getCbpGraveyardOrdering();
        final FComboBox<String> comboBox = createComboBox(elems, userSetting);
        final String selectedItem = this.prefs.getPref(userSetting);
        panel.setComboBox(comboBox, selectedItem);
    }

    private void initializeStackGroupPermanentsComboBox() {
        final Localizer localizer = Localizer.getInstance();
        final String[] keys = {"default", "stack", "group_creatures", "group_all"};
        final String[] labelKeys = {"lblGroupDefault", "lblGroupStack", "lblGroupCreatures", "lblGroupAll"};
        final Map<String, String> mapping = new LinkedHashMap<>();
        final String[] labels = new String[keys.length];
        for (int i = 0; i < keys.length; i++) {
            labels[i] = localizer.getMessage(labelKeys[i]);
            mapping.put(labels[i], keys[i]);
        }
        final FComboBoxPanel<String> panel = this.view.getCbpStackGroupPermanents();
        final FComboBox<String> comboBox = createLocalizedComboBox(labels, FPref.UI_GROUP_PERMANENTS, mapping);
        final String savedValue = this.prefs.getPref(FPref.UI_GROUP_PERMANENTS);
        final String selectedLabel = mapping.entrySet().stream()
                .filter(e -> e.getValue().equals(savedValue))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElse(labels[0]);
        panel.setComboBox(comboBox, selectedLabel);
    }

    private void initializeMaxStackDepthComboBox() {
        final Integer[] elems = new Integer[PlayArea.MAX_STACK_DEPTH - PlayArea.MIN_STACK_DEPTH + 1];
        for (int i = 0; i < elems.length; i++) {
            elems[i] = PlayArea.MIN_STACK_DEPTH + i;
        }
        final FPref userSetting = FPref.UI_MAX_STACK_DEPTH;
        final FComboBoxPanel<Integer> panel = this.view.getCbpMaxStackDepth();
        final FComboBox<Integer> comboBox = createComboBox(elems, userSetting);
        comboBox.setMaximumRowCount(elems.length);
        Integer selectedItem;
        try {
            selectedItem = Integer.valueOf(this.prefs.getPref(userSetting));
        } catch (NumberFormatException e) {
            selectedItem = 4;
        }
        panel.setComboBox(comboBox, selectedItem);
    }

    private void initializeCounterDisplayTypeComboBox() {

        final String[] elements = new String[ForgeConstants.CounterDisplayType.values().length];

        ForgeConstants.CounterDisplayType[] values = ForgeConstants.CounterDisplayType.values();
        for (int i = 0; i < values.length; i++) {
            elements[i] = values[i].getName();
        }

        final FPref userSetting = FPref.UI_CARD_COUNTER_DISPLAY_TYPE;
        final FComboBoxPanel<String> panel = this.view.getCounterDisplayTypeComboBoxPanel();

        final FComboBox<String> comboBox = createComboBox(elements, userSetting);
        final String selectedItem = this.prefs.getPref(userSetting);

        panel.setComboBox(comboBox, selectedItem);

    }

    private void initializeCounterDisplayLocationComboBox() {

        final String[] elements = new String[ForgeConstants.CounterDisplayLocation.values().length];

        ForgeConstants.CounterDisplayLocation[] values = ForgeConstants.CounterDisplayLocation.values();
        for (int i = 0; i < values.length; i++) {
            elements[i] = values[i].getName();
        }

        final FPref userSetting = FPref.UI_CARD_COUNTER_DISPLAY_LOCATION;
        final FComboBoxPanel<String> panel = this.view.getCounterDisplayLocationComboBoxPanel();

        final FComboBox<String> comboBox = createComboBox(elements, userSetting);
        final String selectedItem = this.prefs.getPref(userSetting);

        panel.setComboBox(comboBox, selectedItem);

    }

    private <E> FComboBox<E> createComboBox(final E[] items, final IPreferences.IPref setting) {
        final FComboBox<E> comboBox = new FComboBox<>(items);
        addComboBoxListener(comboBox, setting);
        return comboBox;
    }

    private <E> FComboBox<E> createLocalizedComboBox(
            final E[] localizedItems,
            final IPreferences.IPref setting,
            final Map<E, String> mapping) {

        //Step 1: Create the combo box
        final FComboBox<E> comboBox = new FComboBox<>(localizedItems);

        //Step 2: Add a listener using the localized to internal mappings to save internal values based on localized selection
        addLocalizedComboBoxListener(comboBox, setting, mapping);

        return comboBox;
    }


    private <E> void addComboBoxListener(final FComboBox<E> comboBox, final IPreferences.IPref setting) {
        comboBox.addItemListener(e -> {
            final E selectedType = comboBox.getSelectedItem();
            if (setting instanceof ForgePreferences.FPref) {
                // Cast setting to ForgePreferences.FPref
                CSubmenuPreferences.this.prefs.setPref((ForgePreferences.FPref) setting, selectedType.toString());
            } else if (setting instanceof ForgeNetPreferences.FNetPref) {
                // Cast setting to ForgeNetPreferences.FNetPref
                CSubmenuPreferences.this.netPrefs.setPref((ForgeNetPreferences.FNetPref) setting, selectedType.toString());
            }
            CSubmenuPreferences.this.prefs.save();
        });
    }

    private <E> void addLocalizedComboBoxListener(
            final FComboBox<E> comboBox,
            final IPreferences.IPref setting,
            final Map<E, String> mapping) {

        comboBox.addItemListener(e -> {
            if (e.getStateChange() == ItemEvent.SELECTED) {
                final E selectedLocalized = comboBox.getSelectedItem(); // Localized string
                final String internalValue = mapping.get(selectedLocalized); // Map localized string to internal value

                // Save the mapped internal value to the correct preferences
                if (setting instanceof ForgePreferences.FPref) {
                    CSubmenuPreferences.this.prefs.setPref((ForgePreferences.FPref) setting, internalValue);
                    CSubmenuPreferences.this.prefs.save();
                } else if (setting instanceof ForgeNetPreferences.FNetPref) {
                    CSubmenuPreferences.this.netPrefs.setPref((ForgeNetPreferences.FNetPref) setting, internalValue);
                    CSubmenuPreferences.this.netPrefs.save();
                }
            }
        });
    }

    private void initializeServerPortButton() {
        final FLabel btn = view.getBtnServerPort();
        setServerPortButtonText();
        btn.setCommand(getServerPortButtonCommand());
    }
    private void setServerPortButtonText() {
        final FLabel btn = view.getBtnServerPort();
        final int port = netPrefs.getPrefInt(ForgeNetPreferences.FNetPref.NET_PORT);
        btn.setText(Integer.toString(port));
    }

    private void initializePlayerNameButton() {
        final FLabel btn = view.getBtnPlayerName();
        setPlayerNameButtonText();
        btn.setCommand(getPlayerNameButtonCommand());
    }

    private void disableLazyLoading() {
        view.getCbLoadCardsLazily().setSelected(false);
        view.getCbLoadCardsLazily().setEnabled(false);
        prefs.save();
    }

    private void setPlayerNameButtonText() {
        final FLabel btn = view.getBtnPlayerName();
        final String name = prefs.getPref(FPref.PLAYER_NAME);
        btn.setText(StringUtils.isBlank(name) ? localizer.getMessage("lblHuman") : name);
    }

    @SuppressWarnings("serial")
    private UiCommand getPlayerNameButtonCommand() {
        return () -> {
            GamePlayerUtil.setPlayerName();
            setPlayerNameButtonText();
        };
    }

    private UiCommand getServerPortButtonCommand() {
        return () -> {
            GamePlayerUtil.setServerPort();
            setServerPortButtonText();
        };
    }

    private void initializeAfkTimeoutButton() {
        final FLabel btn = view.getBtnAfkTimeout();
        setAfkTimeoutButtonText();
        btn.setCommand(getAfkTimeoutButtonCommand());
    }
    private void setAfkTimeoutButtonText() {
        final FLabel btn = view.getBtnAfkTimeout();
        final int minutes = netPrefs.getPrefInt(ForgeNetPreferences.FNetPref.NET_AFK_TIMEOUT);
        if (minutes <= 0) {
            btn.setText(localizer.getMessage("lblAfkTimeoutDisabled"));
        } else {
            btn.setText(minutes + ":00");
        }
    }
    private UiCommand getAfkTimeoutButtonCommand() {
        return () -> {
            GamePlayerUtil.setAfkTimeout();
            setAfkTimeoutButtonText();
        };
    }
}
