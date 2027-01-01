package forge.web.campaign.quest;

import forge.card.MagicColor;
import forge.deck.Deck;
import forge.deck.DeckGroup;
import forge.game.GameFormat;
import forge.gamemodes.quest.QuestController;
import forge.gamemodes.quest.QuestUtil;
import forge.gamemodes.quest.QuestWorld;
import forge.gamemodes.quest.StartingPoolPreferences;
import forge.gamemodes.quest.StartingPoolType;
import forge.gamemodes.quest.data.DeckConstructionRules;
import forge.gamemodes.quest.data.GameFormatQuest;
import forge.gamemodes.quest.data.QuestPreferences;
import forge.gamemodes.quest.data.QuestPreferences.DifficultyPrefs;
import forge.item.PreconDeck;
import forge.model.FModel;
import forge.util.IHasName;
import forge.util.Localizer;
import forge.util.StreamUtil;
import forge.web.campaign.CampaignSaves;
import forge.web.protocol.QuestProtocol.*;

import java.util.ArrayList;
import java.util.List;

/** What a new quest may start with, and making one from the form's choices. */
final class NewQuest {
    static final String[] DIFFICULTIES = {"questDifficultyEasy", "questDifficultyMedium", "questDifficultyHard", "questDifficultyExpert"};

    private NewQuest() {
    }

    static QuestOptions options() {
        final QuestPreferences prefs = FModel.getQuestPreferences();
        final List<QuestDifficultyRow> difficulties = new ArrayList<>();
        for (int i = 0; i < DIFFICULTIES.length; i++) {
            difficulties.add(new QuestDifficultyRow(Localizer.getInstance().getMessage(DIFFICULTIES[i]), prefs.getPrefInt(DifficultyPrefs.STARTING_CREDITS, i),
                    prefs.getPrefInt(DifficultyPrefs.STARTING_COMMONS, i), prefs.getPrefInt(DifficultyPrefs.STARTING_UNCOMMONS, i),
                    prefs.getPrefInt(DifficultyPrefs.STARTING_RARES, i)));
        }
        return new QuestOptions(StreamUtil.stream(FModel.getWorlds()).map(w -> new QuestWorldRow(w.getName(), w.getFormat() != null, QuestWorlds.isGenerated(w))).toList(),
                QuestWorld.RANDOMCOMMANDERWORLDNAME,
                StreamUtil.stream(FModel.getFormats().getSanctionedList()).map(GameFormat::getName).toList(),
                // A format whose sets are all unselectable would start the quest unrestricted
                StreamUtil.stream(FModel.getFormats().getOrderedList()).filter(f -> !casualSets(f).isEmpty()).map(GameFormat::getName).toList(),
                names(QuestController.getStartingPrecons()), names(FModel.getDecks().getSealed()), names(FModel.getDecks().getDraft()),
                names(FModel.getDecks().getCubes()), difficulties);
    }

    private static List<String> names(final Iterable<? extends IHasName> items) {
        return StreamUtil.stream(items).map(IHasName::getName).toList();
    }

    private static List<String> casualSets(final GameFormat format) {
        return format.getAllowedSetCodes().stream().filter(code -> !QuestController.UNSELECTABLE_SETS.contains(code)).toList();
    }

    /** Makes the quest and opens it. deckChanged runs if the player's excluded sets changed its starting deck. Returns why it cannot be made, or null. */
    static String create(final QuestCreate c, final Runnable deckChanged) {
        final Localizer text = Localizer.getInstance();
        final String name = CampaignSaves.cleanName(c.name());
        final String nameProblem = QuestUtil.getNameProblem(name);
        if (nameProblem != null) {
            return nameProblem;
        }
        final String worldName = c.commander() ? QuestWorld.RANDOMCOMMANDERWORLDNAME : c.world();
        final QuestWorld world = worldName == null ? null : FModel.getWorlds().get(worldName);
        if (world == null || c.mode() == null || c.pool() == null || c.poolType() == null || c.difficulty() < 0 || c.difficulty() >= DIFFICULTIES.length) {
            return text.getMessage("lblCannotStartaQuest");
        }

        // A world with a format of its own decides the starting cards
        Deck deck = null;
        GameFormat startingFormat = null;
        if (world.getFormat() == null) {
            switch (c.pool()) {
                case Complete -> { }
                case Sanctioned, Casual, CustomFormat -> {
                    startingFormat = format(c.pool(), c.format());
                    if (startingFormat == null) {
                        return text.getMessage("lblCannotStartaQuest");
                    }
                }
                case Precon, DraftDeck, SealedDeck, Cube -> {
                    deck = c.deck() == null ? null : startingDeck(c.pool(), c.deck());
                    if (deck == null) {
                        return text.getMessage("lbldckStartPool");
                    }
                }
            }
        }
        final GameFormat prizes = c.prizes() == null || c.prizes() == StartingPoolType.Complete ? null : format(c.prizes(), c.prizeFormat());
        if (prizes == null && c.prizes() != null && c.prizes() != StartingPoolType.Complete) {
            return text.getMessage("lblCannotStartaQuest");
        }

        final StartingPoolPreferences distribution = new StartingPoolPreferences(c.poolType(), colours(c.colors()), c.artifacts(), c.completeSet(),
                c.duplicates(), Math.max(0, c.boosters()));
        if (FModel.getQuest().newGame(name, c.difficulty(), c.mode(), c.prizes() == null, prizes, c.allowUnlocks(), deck, startingFormat, worldName,
                distribution, c.commander() ? DeckConstructionRules.Commander : DeckConstructionRules.Default)) {
            deckChanged.run();
        }
        return null;
    }

    /** The sets a pool or the prizes come from. A casual format gives its sets without its banned cards, as desktop's set chooser does. */
    private static GameFormat format(final StartingPoolType pool, final String name) {
        final GameFormat format = name == null ? null : FModel.getFormats().getFormat(name);
        if (format == null || pool == StartingPoolType.Sanctioned) {
            return format;
        }
        final List<String> sets = casualSets(format);
        return pool != StartingPoolType.Casual || sets.isEmpty() ? null : new GameFormatQuest("Custom", sets, null);
    }

    private static Deck startingDeck(final StartingPoolType pool, final String name) {
        return switch (pool) {
            case Precon -> StreamUtil.stream(QuestController.getStartingPrecons()).filter(p -> p.getName().equals(name)).findFirst().map(PreconDeck::getDeck).orElse(null);
            case DraftDeck -> humanDeck(FModel.getDecks().getDraft().get(name));
            case SealedDeck -> humanDeck(FModel.getDecks().getSealed().get(name));
            default -> FModel.getDecks().getCubes().get(name);
        };
    }

    private static Deck humanDeck(final DeckGroup group) {
        return group == null ? null : group.getHumanDeck();
    }

    private static List<Byte> colours(final String letters) {
        final List<Byte> colours = new ArrayList<>();
        for (int i = 0; letters != null && i < MagicColor.WUBRGC.length; i++) {
            if (letters.indexOf("WUBRGC".charAt(i)) >= 0) {
                colours.add(MagicColor.WUBRGC[i]);
            }
        }
        return colours;
    }
}
