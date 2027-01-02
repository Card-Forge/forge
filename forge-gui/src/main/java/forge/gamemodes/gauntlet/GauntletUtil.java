package forge.gamemodes.gauntlet;

import java.util.ArrayList;
import java.util.List;

import forge.deck.Deck;
import forge.deck.DeckType;
import forge.deck.DeckgenUtil;
import forge.deck.NetDeckCategory;
import forge.game.GameType;
import forge.model.FModel;
import forge.util.Aggregates;
import forge.util.MyRandom;

public class GauntletUtil {
    /** Decks for a quick gauntlet's opponents. netDecks is null unless the types include net decks. */
    public static List<Deck> quickDecks(final int numOpponents, final List<DeckType> allowedDeckTypes, final NetDeckCategory netDecks) {
        Deck deck;
        final List<Deck> decks = new ArrayList<>();

        for (int i = 0; i < numOpponents; i++) {
            int randType = (int)Math.floor(MyRandom.getRandom().nextDouble() * allowedDeckTypes.size());
            switch (allowedDeckTypes.get(randType)) {
            case COLOR_DECK:
                deck = DeckgenUtil.getRandomColorDeck(true);
                break;
            case STANDARD_COLOR_DECK:
                deck = DeckgenUtil.getRandomColorDeck(FModel.getFormats().getStandard().getFilterPrinted(),true);
                break;
            case STANDARD_CARDGEN_DECK:
                deck = DeckgenUtil.buildLDACArchetypeDeck(FModel.getFormats().getStandard(),true);
                break;
            case PIONEER_CARDGEN_DECK:
                deck = DeckgenUtil.buildLDACArchetypeDeck(FModel.getFormats().getPioneer(),true);
                break;
            case HISTORIC_CARDGEN_DECK:
                deck = DeckgenUtil.buildLDACArchetypeDeck(FModel.getFormats().getHistoric(),true);
                break;
            case MODERN_CARDGEN_DECK:
                deck = DeckgenUtil.buildLDACArchetypeDeck(FModel.getFormats().getModern(),true);
                break;
            case LEGACY_CARDGEN_DECK:
                deck = DeckgenUtil.buildLDACArchetypeDeck(FModel.getFormats().get("Legacy"),true);
                break;
            case VINTAGE_CARDGEN_DECK:
                deck = DeckgenUtil.buildLDACArchetypeDeck(FModel.getFormats().get("Vintage"),true);
                break;
            case PAUPER_CARDGEN_DECK:
                deck = DeckgenUtil.buildLDACArchetypeDeck(FModel.getFormats().getPauper(),true);
                break;
            case MODERN_COLOR_DECK:
                deck = DeckgenUtil.getRandomColorDeck(FModel.getFormats().getModern().getFilterPrinted(),true);
                break;
            case PAUPER_COLOR_DECK:
                deck = DeckgenUtil.getRandomColorDeck(FModel.getFormats().getPauper().getFilterPrinted(), true);
                break;
            case CUSTOM_DECK:
                deck = DeckgenUtil.getRandomCustomDeck();
                if (deck != null) { // fall back to precon if none available
                    break;
                }
            case PRECONSTRUCTED_DECK:
                deck = DeckgenUtil.getRandomPreconDeck();
                break;
            case QUEST_OPPONENT_DECK:
                deck = DeckgenUtil.getRandomQuestDeck();
                break;
            case THEME_DECK:
                deck = DeckgenUtil.getRandomThemeDeck();
                break;
            case NET_DECK:
                deck = Aggregates.random(netDecks);
                break;
            default:
                continue;
            }
            decks.add(deck);
        }
        return decks;
    }

    public static List<Deck> commanderDecks(final int numOpponents, final List<DeckType> allowedDeckTypes) {
        Deck deck;
        final List<Deck> decks = new ArrayList<>();

        for (int i = 0; i < numOpponents; i++) {
            int randType = (int)Math.floor(MyRandom.getRandom().nextDouble() * allowedDeckTypes.size());
            switch (allowedDeckTypes.get(randType)) {
                case RANDOM_COMMANDER_DECK:
                    deck = DeckgenUtil.generateCommanderDeck(true, GameType.Commander);
                    break;
                case PRECON_COMMANDER_DECK:
                    deck = DeckgenUtil.getRandomCommanderPreconDeck();
                    break;
                case COMMANDER_DECK:
                    deck = DeckgenUtil.getCommanderDeck();
                    break;
                default:
                    continue;
            }
            if (deck != null)
                decks.add(deck);
        }
        return decks;
    }
}
