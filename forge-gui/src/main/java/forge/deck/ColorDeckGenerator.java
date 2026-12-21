package forge.deck;

import forge.card.CardEdition;
import forge.card.ColorSet;
import forge.card.MagicColor;
import forge.item.PaperCard;
import forge.itemmanager.IItemManager;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

public class ColorDeckGenerator extends DeckProxy implements Comparable<ColorDeckGenerator> {
    public static List<DeckProxy> getColorDecks(final IItemManager<DeckProxy> lstDecks0, final Predicate<PaperCard> formatFilter0, final boolean isAi0) {
        final String[] colors = new String[] { "Random 1", "Random 2", "Random 3",
                "White", "Blue", "Black", "Red", "Green" };
        final List<DeckProxy> decks = new ArrayList<>();
        for (int i = 0; i < colors.length; i++) {
            decks.add(new ColorDeckGenerator(colors[i], i, lstDecks0, formatFilter0, isAi0));
        }
        return decks;
    }

    private final String name;
    private final int index;
    private final IItemManager<DeckProxy> lstDecks;
    private final boolean isAi;
    private final Predicate<PaperCard> formatFilter;

    private ColorDeckGenerator(final String name0, final int index0, final IItemManager<DeckProxy> lstDecks0, final Predicate<PaperCard> formatFilter0, final boolean isAi0) {
        super();
        name = name0;
        index = index0;
        lstDecks = lstDecks0;
        isAi = isAi0;
        formatFilter = formatFilter0;
    }

    public CardEdition getEdition() {
        return CardEdition.UNKNOWN;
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
    public int compareTo(final ColorDeckGenerator d) {
        return Integer.compare(index, d.index);
    }

    @Override
    public Deck getDeck() {
        final List<String> selection = new ArrayList<>();
        for (final DeckProxy deck : lstDecks.getSelectedItems()) {
            selection.add(deck.getName());
        }
        if (DeckgenUtil.colorCheck(selection)) {
            return DeckgenUtil.buildColorDeck(selection, formatFilter, isAi);
        }
        return null;
    }

    @Override
    public ColorSet getColor() {
        //only the mono-color entries have a known color; "Random N" entries don't
        switch (name) {
            case "White": return ColorSet.fromMask(MagicColor.WHITE);
            case "Blue": return ColorSet.fromMask(MagicColor.BLUE);
            case "Black": return ColorSet.fromMask(MagicColor.BLACK);
            case "Red": return ColorSet.fromMask(MagicColor.RED);
            case "Green": return ColorSet.fromMask(MagicColor.GREEN);
            default: return null;
        }
    }

    @Override
    public ColorSet getColorIdentity() {
        return getColor();
    }

    @Override
    public boolean isGeneratedDeck() {
        return true;
    }
}