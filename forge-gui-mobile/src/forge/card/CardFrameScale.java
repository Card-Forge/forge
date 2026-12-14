package forge.card;

/**
 * Picks the size a cached card frame is laid out and drawn at.
 * <p>
 * The text of a frame is laid out for one size, so it wraps the same way every time that picture is scaled. The fonts come in
 * whole sizes, so laying the frame out at every display size would make the text jump around from one size to the next.
 * A few fixed sizes keep that jump to the moment the display crosses from one to the next, and choosing the smallest one that
 * is not stretched keeps the text sharp: a picture is scaled down without a visible loss, but not up.
 */
final class CardFrameScale {
    /** Multiples of the reference size; each is 4 times the pixels of the one before it for 2x, 2.25 times for 3x. */
    static final float[] TIERS = {1f, 2f, 3f};
    /** A picture can be stretched this much before the text gets visibly soft. */
    static final float STRETCH_TOLERANCE = 1.05f;

    private CardFrameScale() {
    }

    /**
     * @param displayScale the size the card is shown at, as a multiple of the reference size
     * @return the smallest tier that is stretched by no more than the tolerance, the largest tier if there is none
     */
    static float refScale(final float displayScale) {
        if (!(displayScale > 0)) { //also catches NaN
            return TIERS[0];
        }
        for (final float tier : TIERS) {
            if (displayScale <= tier * STRETCH_TOLERANCE) {
                return tier;
            }
        }
        return TIERS[TIERS.length - 1];
    }
}
