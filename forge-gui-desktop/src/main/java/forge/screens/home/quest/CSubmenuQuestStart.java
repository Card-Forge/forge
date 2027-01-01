package forge.screens.home.quest;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import forge.deck.Deck;
import forge.game.GameFormat;
import forge.gamemodes.quest.QuestController;
import forge.gamemodes.quest.QuestMode;
import forge.gamemodes.quest.QuestUtil;
import forge.gamemodes.quest.QuestWorld;
import forge.gamemodes.quest.StartingPoolPreferences;
import forge.gamemodes.quest.StartingPoolType;
import forge.gamemodes.quest.data.DeckConstructionRules;
import forge.gamemodes.quest.data.GameFormatQuest;
import forge.gui.UiCommand;
import forge.gui.framework.ICDoc;
import forge.model.FModel;
import forge.screens.home.CHomeUI;
import forge.toolbox.FOptionPane;
import forge.util.Localizer;

/**
 * Controls the quest data submenu in the home UI.
 *
 * <br><br><i>(C at beginning of class name denotes a control class.)</i>
 *
 */
@SuppressWarnings("serial")
public enum CSubmenuQuestStart implements ICDoc {
    SINGLETON_INSTANCE;

    private final VSubmenuQuestStart view = VSubmenuQuestStart.SINGLETON_INSTANCE;
    private final List<String> customFormatCodes = new ArrayList<>();
    private final List<String> customPrizeFormatCodes = new ArrayList<>();

    private List<Byte> preferredColors = new ArrayList<>();
    private StartingPoolPreferences.PoolType poolType = StartingPoolPreferences.PoolType.BALANCED;
    private boolean includeArtifacts = true;
    private int numberOfBoosters = 0;

    @Override
    public void register() {
    }

    /* (non-Javadoc)
     * @see forge.gui.control.home.IControlSubmenu#update()
     */
    @Override
    public void initialize() {
        view.getBtnEmbark().setCommand((UiCommand) this::newQuest);

        view.getBtnCustomFormat().setCommand((UiCommand) () -> {
            final DialogChooseSets dialog = new DialogChooseSets(customFormatCodes, QuestController.UNSELECTABLE_SETS, false);
            dialog.setOkCallback(() -> {
                customFormatCodes.clear();
                customFormatCodes.addAll(dialog.getSelectedSets());
            });
        });

        view.getBtnSelectFormat().setCommand((UiCommand) () -> {
            final DialogChooseFormats dialog = new DialogChooseFormats();
            dialog.setOkCallback(() -> {
                customFormatCodes.clear();
                Set<String> sets = new HashSet<>();
                for(GameFormat format:dialog.getSelectedFormats()){
                    sets.addAll(format.getAllowedSetCodes());
                }
                customFormatCodes.addAll(sets);
            });
        });

        view.getBtnPrizeCustomFormat().setCommand((UiCommand) () -> {
            final DialogChooseSets dialog = new DialogChooseSets(customPrizeFormatCodes, QuestController.UNSELECTABLE_SETS, false);
            dialog.setOkCallback(() -> {
                customPrizeFormatCodes.clear();
                customPrizeFormatCodes.addAll(dialog.getSelectedSets());
            });
        });

        view.getBtnPrizeSelectFormat().setCommand((UiCommand) () -> {
            final DialogChooseFormats dialog = new DialogChooseFormats();
            dialog.setOkCallback(() -> {
                customPrizeFormatCodes.clear();
                Set<String> sets = new HashSet<>();
                for(GameFormat format:dialog.getSelectedFormats()){
                    sets.addAll(format.getAllowedSetCodes());
                }
                customPrizeFormatCodes.addAll(sets);
            });
        });

        view.getBtnPreferredColors().setCommand((UiCommand) () -> {
            final DialogChoosePoolDistribution colorChooser = new DialogChoosePoolDistribution(preferredColors, poolType, includeArtifacts);
            colorChooser.show((UiCommand) () -> {
                preferredColors = colorChooser.getPreferredColors();
                poolType = colorChooser.getPoolType();
                includeArtifacts = colorChooser.includeArtifacts();
                numberOfBoosters = colorChooser.getNumberOfBoosters();
            });
        });
    }

    /* (non-Javadoc)
     * @see forge.gui.control.home.IControlSubmenu#update()
     */
    @Override
    public void update() {
    }

    /**
     * The actuator for new quests.
     */
    private void newQuest() {
        final Localizer localizer = Localizer.getInstance();
        final VSubmenuQuestStart view = VSubmenuQuestStart.SINGLETON_INSTANCE;
        final int difficulty = view.getSelectedDifficulty();

        final QuestMode mode = view.isFantasy() ? QuestMode.Fantasy : QuestMode.Classic;

        Deck dckStartPool = null;
        GameFormat fmtStartPool = null;
        final QuestWorld startWorld = FModel.getWorlds().get(view.getStartingWorldName());

        if (startWorld == null || startWorld.getFormat() == null) {
            switch(view.getStartingPoolType()) {
                case Sanctioned:
                    fmtStartPool = view.getRotatingFormat();
                    break;

                case Casual:
                case CustomFormat:
                    if (customFormatCodes.isEmpty()) {
                        if (!FOptionPane.showConfirmDialog(localizer.getMessage("lblNotFormatDefined"))) {
                            return;
                        }
                    }
                    fmtStartPool = customFormatCodes.isEmpty() ? null : new GameFormatQuest("Custom", customFormatCodes, null); // chosen sets and no banned cards
                    break;

                case DraftDeck:
                case SealedDeck:
                case Cube:
                    dckStartPool = view.getSelectedDeck();
                    if (null == dckStartPool) {
                        FOptionPane.showMessageDialog(localizer.getMessage("lbldckStartPool"), localizer.getMessage("lblCannotStartaQuest"), FOptionPane.ERROR_ICON);
                        return;
                    }
                    break;

                case Precon:
                    dckStartPool = QuestController.getShopPrecon(view.getSelectedPrecon()).getDeck();
                    break;

                case Complete:
                default:
                    // leave everything as nulls
                    break;
            }
        }

        GameFormat fmtPrizes = null;

        final StartingPoolType prizedPoolType = view.getPrizedPoolType();
        if (prizedPoolType != null) {
            switch(prizedPoolType) {
                case Complete:
                    break;
                case Casual:
                case CustomFormat:
                    if (customPrizeFormatCodes.isEmpty()) {
                        if (!FOptionPane.showConfirmDialog(localizer.getMessage("lblNotFormatDefined"))) {
                            return;
                        }
                    }
                    fmtPrizes = customPrizeFormatCodes.isEmpty() ? null : new GameFormat("Custom Prizes", customPrizeFormatCodes, null); // chosen sets and no banned cards
                    break;
                case Sanctioned:
                    fmtPrizes = view.getPrizedRotatingFormat();
                    break;
                default:
                    throw new RuntimeException("Should not get this result");
            }
        }

        final StartingPoolPreferences userPrefs = new StartingPoolPreferences(poolType, preferredColors, includeArtifacts, view.startWithCompleteSet(), view.allowDuplicateCards(), numberOfBoosters);

        String questName;
        while (true) {
            questName = FOptionPane.showInputDialog(localizer.getMessage("MsgQuestNewName") + ":",  localizer.getMessage("TitQuestNewName"));
            if (questName == null) { return; }

            questName = QuestUtil.cleanString(questName);

            final String problem = QuestUtil.getNameProblem(questName);
            if (problem != null) {
                FOptionPane.showMessageDialog(problem);
                continue;
            }
            break;
        }

        //Apply the appropriate deck construction rules for this quest
        DeckConstructionRules dcr = DeckConstructionRules.Default;

        if(VSubmenuQuestStart.SINGLETON_INSTANCE.isCommander()){
            dcr = DeckConstructionRules.Commander;
        }

        boolean startingDeckChanged = FModel.getQuest().newGame(questName, difficulty, mode, prizedPoolType == null, fmtPrizes, view.isUnlockSetsAllowed(), dckStartPool, fmtStartPool, view.getStartingWorldName(), userPrefs, dcr);

        // Change to QuestDecks screen
        CHomeUI.SINGLETON_INSTANCE.itemClick(VSubmenuQuestDecks.SINGLETON_INSTANCE.getDocumentID());
        if (startingDeckChanged)
            FOptionPane.showMessageDialog(Localizer.getInstance().getMessage("lblStarterDeckChangedByExclusions"),
                    Localizer.getInstance().getMessage("lblExcludedSets"));
    }

}
