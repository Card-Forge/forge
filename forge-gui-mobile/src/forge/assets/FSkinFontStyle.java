package forge.assets;

/**
 * Style of an {@link FSkinFont}.
 * <p>
 * Bold and italic are made at draw time from the glyphs of the regular font: no extra font file, atlas or
 * FreeType pass is needed, so a style costs no memory and no start-up time on Android.
 * The helpers below hold the arithmetic that does not need a GL context.
 */
public enum FSkinFontStyle {
    REGULAR(false, false),
    BOLD(true, false),
    ITALIC(false, true),
    BOLD_ITALIC(true, true);

    /** Horizontal shift of a glyph per unit of height above the middle of the text (about 11 degrees). */
    public static final float ITALIC_SKEW = 0.2f;
    private static final float BOLD_OFFSET_RATIO = 0.035f; //of the font size
    private static final float BOLD_OFFSET_MIN = 0.6f; //in pixels

    private final boolean bold, italic;

    FSkinFontStyle(final boolean bold0, final boolean italic0) {
        bold = bold0;
        italic = italic0;
    }

    public boolean isBold() {
        return bold;
    }

    public boolean isItalic() {
        return italic;
    }

    public static FSkinFontStyle of(final boolean bold, final boolean italic) {
        if (bold) {
            return italic ? BOLD_ITALIC : BOLD;
        }
        return italic ? ITALIC : REGULAR;
    }

    /** Distance of the second pass that thickens the glyphs of a bold text. */
    public static float boldOffset(final int fontSize) {
        return Math.max(BOLD_OFFSET_MIN, fontSize * BOLD_OFFSET_RATIO);
    }

    /** How far the ink of a text of this style reaches beyond the advance of its glyphs. */
    public float extraWidth(final int fontSize, final float capHeight) {
        float extra = 0;
        if (bold) {
            extra += boldOffset(fontSize);
        }
        if (italic) {
            extra += ITALIC_SKEW * capHeight / 2;
        }
        return extra;
    }

    /**
     * Widens minMax = {lowest y, highest y} by the corners in a vertex array of a BitmapFontCache page.
     * A vertex is 5 floats: x, y, color, u, v.
     */
    static void accumulateYRange(final float[] vertices, final int count, final float[] minMax) {
        for (int i = 1; i < count; i += 5) {
            final float y = vertices[i];
            if (y < minMax[0]) {
                minMax[0] = y;
            }
            if (y > minMax[1]) {
                minMax[1] = y;
            }
        }
    }

    /** Moves every corner sideways by skew * (centerY - y). A negative skew leans the other way (y pointing up). */
    static void shearVertices(final float[] vertices, final int count, final float centerY, final float skew) {
        for (int i = 0; i + 1 < count; i += 5) {
            vertices[i] += skew * (centerY - vertices[i + 1]);
        }
    }
}
