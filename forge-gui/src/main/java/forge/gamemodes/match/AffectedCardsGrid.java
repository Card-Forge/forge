package forge.gamemodes.match;

import forge.game.card.CardView;

/**
 * Cell geometry for the grid of cards affected by a confirmation, shared by the desktop and mobile prompts.
 * The column count follows the available width, so narrow (portrait) views get fewer columns.
 */
public final class AffectedCardsGrid {
    /** Few cards grow to at most this many times the minimum card width. */
    private static final float MAX_GROWTH = 2f;

    public final int columns;
    public final float cardWidth;
    public final float cardHeight;
    /** Height of all rows. Anything beyond the viewport height is scrolled. */
    public final float contentHeight;

    private final float left;
    private final float gap;

    private AffectedCardsGrid(final int columns0, final float cardWidth0, final float cardHeight0,
                              final float contentHeight0, final float left0, final float gap0) {
        columns = columns0;
        cardWidth = cardWidth0;
        cardHeight = cardHeight0;
        contentHeight = contentHeight0;
        left = left0;
        gap = gap0;
    }

    /**
     * @param width          available width
     * @param viewportHeight visible height; cards are kept small enough that a whole row fits in it
     * @param minCardWidth   a column is added each time another card of this width fits
     * @param gap            space between and around cards
     * @param aspect         card height divided by card width
     */
    public static AffectedCardsGrid of(final int count, final float width, final float viewportHeight,
                                       final float minCardWidth, final float gap, final float aspect) {
        int columns = Math.max(2, (int) ((width - gap) / (minCardWidth + gap)));
        final float maxCardWidth = (viewportHeight - 2 * gap) / aspect;
        if (maxCardWidth > 0) {
            columns = Math.max(columns, (int) Math.ceil((width - gap) / (maxCardWidth + gap)));
        }
        float cardWidth = Math.max(1, (float) Math.floor((width - gap * (columns + 1)) / columns));
        // Few cards: use the room instead of leaving small cards, by picking the column count that gives the
        // biggest cards while still showing every row without scrolling
        for (int c = 1; c <= count; c++) {
            final int r = (count + c - 1) / c;
            final float byWidth = (width - gap * (c + 1)) / c;
            final float byHeight = ((viewportHeight - gap * (r + 1)) / r) / aspect;
            // but not so big that the affected cards dwarf the host
            final float fit = (float) Math.floor(Math.min(Math.min(byWidth, byHeight), minCardWidth * MAX_GROWTH));
            if (fit > cardWidth) {
                cardWidth = fit;
                columns = c;
            }
        }
        final float cardHeight = (float) Math.floor(cardWidth * aspect);
        final int rows = (count + columns - 1) / columns;
        final int used = Math.max(1, Math.min(columns, count));
        final float left = Math.max(0, (width - used * cardWidth - (used - 1) * gap) / 2);
        return new AffectedCardsGrid(columns, cardWidth, cardHeight, rows * (cardHeight + gap) + gap, left, gap);
    }

    /**
     * Label which tells apart cards that look the same, such as tokens. It uses the ID that prompts and the game log
     * print, so a face-down card shows its hidden ID and not the real one. Empty for a card without an ID.
     */
    public static String idLabel(final CardView card) {
        final String id = card.getCurrentState().getDisplayId();
        return id.isEmpty() ? "" : "ID " + id;
    }

    public float x(final int index) {
        return left + (index % columns) * (cardWidth + gap);
    }

    public float y(final int index) {
        return gap + (index / columns) * (cardHeight + gap);
    }
}
