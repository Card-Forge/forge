package forge.deck;

import com.google.common.collect.Iterables;
import forge.game.GameFormat;
import forge.game.GameType;
import forge.game.IHasGameType;
import forge.gamemodes.quest.QuestController;
import forge.localinstance.properties.ForgePreferences;
import forge.model.FModel;
import forge.util.Aggregates;
import forge.util.IterableUtil;
import forge.util.Localizer;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

public class RandomDeckGenerator extends DeckProxy implements Comparable<RandomDeckGenerator> {
    private enum RandomDeckType {
        Generated,
        User,
        Favorite
    }

    public static List<DeckProxy> getRandomDecks(final IHasGameType lstDecks0, final boolean isAi0) {
        final List<DeckProxy> decks = new ArrayList<>();

        decks.add(new RandomDeckGenerator("Random Generated Deck", RandomDeckType.Generated, lstDecks0, isAi0));
        decks.add(new RandomDeckGenerator("Random User Deck", RandomDeckType.User, lstDecks0, isAi0));
        decks.add(new RandomDeckGenerator("Random Favorite Deck", RandomDeckType.Favorite, lstDecks0, isAi0));

        return decks;
    }

    public static Deck getRandomUserDeck(final IHasGameType lstDecks0, final boolean isAi0) {
        RandomDeckGenerator generator = new RandomDeckGenerator(null, RandomDeckType.User, lstDecks0, isAi0);
        return generator.getDeck();
    }

    private final String name;
    private final RandomDeckType type;
    private final IHasGameType lstDecks;
    private final boolean isAi;

    private RandomDeckGenerator(final String name0, final RandomDeckType type0, final IHasGameType lstDecks0, final boolean isAi0) {
        super();
        name = name0;
        type = type0;
        lstDecks = lstDecks0;
        isAi = isAi0;
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public String toString() {
        return name;
    }

    @Override
    public int compareTo(final RandomDeckGenerator d) {
        return Integer.compare(type.ordinal(), d.type.ordinal());
    }

    /** Null when none of the player's decks can be picked. {@link #getNoDeckMessage} says why. */
    @Override
    public Deck getDeck() {
        if (type == RandomDeckType.Generated) {
            return getGeneratedDeck();
        }
        final Iterable<DeckProxy> decks = getDecksToPickFrom();
        if (Iterables.isEmpty(decks)) {
            return isSchemeOrPlanar() ? getGeneratedDeck() : null;
        }
        if (type == RandomDeckType.User && isAi && FModel.getPreferences().getPrefBoolean(ForgePreferences.FPref.UI_AUTO_AIDECK_SELECTION)) {
            Iterable<DeckProxy> AIDecks = IterableUtil.filter(decks, deckProxy -> deckProxy.getAI().inMainDeck == 0);
            if (Iterables.size(AIDecks) > 10)
                return Aggregates.random(AIDecks).getDeck();
        }
        return Aggregates.random(decks).getDeck();
    }

    /** Why there is no deck to pick, or null when there is one. */
    public String getNoDeckMessage() {
        if (type == RandomDeckType.Generated || isSchemeOrPlanar() || !Iterables.isEmpty(getDecksToPickFrom())) {
            return null;
        }
        final GameFormat format = lstDecks.getFormat();
        return Localizer.getInstance().getMessage(type == RandomDeckType.User ? "lblNoLegalDecks" : "lblNoLegalFavoriteDecks",
                format == null ? lstDecks.getGameType() : format.getName());
    }

    /** These go with a main deck, so they are still generated when the player has none. */
    private boolean isSchemeOrPlanar() {
        return lstDecks.getGameType() == GameType.Archenemy || lstDecks.getGameType() == GameType.Planechase;
    }

    private Iterable<DeckProxy> getDecksToPickFrom() {
        return type == RandomDeckType.User ? getUserDecks() : getFavoriteDecks();
    }

    private Deck getGeneratedDeck() {
        switch (lstDecks.getGameType()) {
            case CommanderGauntlet:
            case Commander:
                return DeckgenUtil.generateCommanderDeck(isAi, GameType.Commander);
            case Oathbreaker:
                return DeckgenUtil.generateCommanderDeck(isAi, GameType.Oathbreaker);
            case TinyLeaders:
                return DeckgenUtil.generateCommanderDeck(isAi, GameType.TinyLeaders);
            case DuelCommander:
                return DeckgenUtil.generateCommanderDeck(isAi, GameType.DuelCommander);
            case Brawl:
                return DeckgenUtil.generateCommanderDeck(isAi, GameType.Brawl);
            case Archenemy:
                return DeckgenUtil.generateSchemeDeck();
            case Planechase:
                return DeckgenUtil.generatePlanarDeck();
            default:
                final GameFormat format = lstDecks.getFormat();
                if (format != null) {
                    return generateRandomColorDeckOfFormat(format);
                }
                while (true) {
                    switch (Aggregates.random(DeckType.ConstructedOptions)) {
                        case PRECONSTRUCTED_DECK:
                            return Aggregates.random(DeckProxy.getAllPreconstructedDecks(QuestController.getPrecons())).getDeck();
                        case QUEST_OPPONENT_DECK:
                            return Aggregates.random(DeckProxy.getAllQuestEventAndChallenges()).getDeck();
                        case COLOR_DECK:
                            List<String> colors = new ArrayList<>();
                            int count = Aggregates.randomInt(1, 3);
                            for (int i = 1; i <= count; i++) {
                                colors.add("Random " + i);
                            }
                            return DeckgenUtil.buildColorDeck(colors, null, isAi);
                        case STANDARD_CARDGEN_DECK:
                            return DeckgenUtil.buildLDACArchetypeDeck(FModel.getFormats().getStandard(), isAi);
                        case PIONEER_CARDGEN_DECK:
                            return DeckgenUtil.buildLDACArchetypeDeck(FModel.getFormats().getPioneer(), isAi);
                        case HISTORIC_CARDGEN_DECK:
                            return DeckgenUtil.buildLDACArchetypeDeck(FModel.getFormats().getHistoric(), isAi);
                        case MODERN_CARDGEN_DECK:
                            return DeckgenUtil.buildLDACArchetypeDeck(FModel.getFormats().getModern(), isAi);
                        case LEGACY_CARDGEN_DECK:
                            return DeckgenUtil.buildLDACArchetypeDeck(FModel.getFormats().getLegacy(), isAi);
                        case VINTAGE_CARDGEN_DECK:
                            return DeckgenUtil.buildLDACArchetypeDeck(FModel.getFormats().getVintage(), isAi);
                        case PAUPER_CARDGEN_DECK:
                            return DeckgenUtil.buildLDACArchetypeDeck(FModel.getFormats().getPauper(), isAi);
                        case STANDARD_COLOR_DECK:
                            return generateRandomColorDeckOfFormat(FModel.getFormats().getStandard());
                        case MODERN_COLOR_DECK:
                            return generateRandomColorDeckOfFormat(FModel.getFormats().getModern());
                        case PAUPER_COLOR_DECK:
                            return generateRandomColorDeckOfFormat(FModel.getFormats().getPauper());
                        case THEME_DECK:
                            return Aggregates.random(DeckProxy.getAllThemeDecks()).getDeck();
                        default:
                            continue;
                    }
                }
        }
    }

    private Deck generateRandomColorDeckOfFormat(GameFormat format) {
        int count;
        List<String> colors;
        colors = new ArrayList<>();
        count = Aggregates.randomInt(1, 3);
        for (int i = 1; i <= count; i++) {
            colors.add("Random " + i);
        }
        return DeckgenUtil.buildFormatColorDeck(colors, format, isAi);
    }

    private Iterable<DeckProxy> getUserDecks() {
        return switch (lstDecks.getGameType()) {
            case CommanderGauntlet, Commander -> DeckProxy.getAllCommanderDecks(DeckFormat.Commander.isLegalDeckPredicate());
            case Oathbreaker -> DeckProxy.getAllOathbreakerDecks(DeckFormat.Oathbreaker.isLegalDeckPredicate());
            case TinyLeaders -> DeckProxy.getAllTinyLeadersDecks(DeckFormat.TinyLeaders.isLegalDeckPredicate());
            case DuelCommander -> DeckProxy.getAllDuelCommanderDecks(DeckFormat.DuelCommander.isLegalDeckPredicate());
            case Brawl -> DeckProxy.getAllBrawlDecks(DeckFormat.Brawl.isLegalDeckPredicate());
            case Archenemy -> DeckProxy.getAllSchemeDecks(DeckFormat.Archenemy.isLegalDeckPredicate());
            case Planechase -> DeckProxy.getAllPlanarDecks(DeckFormat.Planechase.isLegalDeckPredicate());
            default -> DeckProxy.getAllConstructedDecks(isLegalConstructedDeck());
        };
    }

    private Predicate<Deck> isLegalConstructedDeck() {
        final Predicate<Deck> isLegal = lstDecks.getGameType().getDeckFormat().isLegalDeckPredicate();
        final GameFormat format = lstDecks.getFormat();
        return format == null ? isLegal : isLegal.and(format::isDeckLegal);
    }

    private Iterable<DeckProxy> getFavoriteDecks() {
        Iterable<DeckProxy> decks = switch (lstDecks.getGameType()) {
            case CommanderGauntlet, Commander -> DeckProxy.getAllCommanderDecks();
            case Oathbreaker -> DeckProxy.getAllOathbreakerDecks();
            case TinyLeaders -> DeckProxy.getAllTinyLeadersDecks();
            case DuelCommander -> DeckProxy.getAllDuelCommanderDecks();
            case Brawl -> DeckProxy.getAllBrawlDecks();
            case Archenemy -> DeckProxy.getAllSchemeDecks();
            case Planechase -> DeckProxy.getAllPlanarDecks();
            default -> DeckProxy.getAllConstructedDecks(isLegalConstructedDeck());
        };
        return IterableUtil.filter(decks, DeckProxy::isFavoriteDeck);
    }

    @Override
    public boolean isGeneratedDeck() {
        return true;
    }
}
