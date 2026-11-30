package forge.assets;

import com.badlogic.gdx.graphics.g2d.BitmapFont.BitmapFontData;
import com.badlogic.gdx.graphics.g2d.BitmapFont.Glyph;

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

    /** Horizontal shift of a glyph per unit of height above the baseline (about 11 degrees). */
    public static final float ITALIC_SKEW = 0.2f;
    static final int FLOATS_PER_GLYPH = 20; //4 corners of (x, y, color, u, v) in a BitmapFontCache page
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

    /** Width added to the strokes of a bold text, half of it on each side of the middle pass. */
    public static float boldOffset(final int fontSize) {
        return Math.max(BOLD_OFFSET_MIN, fontSize * BOLD_OFFSET_RATIO);
    }

    /** How far an italic text leans out to the left of its start, because of the ink below the baseline. */
    public float leftOverhang(final float inkBelow) {
        return italic ? ITALIC_SKEW * Math.max(0, inkBelow) : 0;
    }

    /** How far an italic text leans out to the right of its end, because of the ink above the baseline. */
    public float rightOverhang(final float inkAbove) {
        return italic ? ITALIC_SKEW * Math.max(0, inkAbove) : 0;
    }

    /** Width a text of this style needs on top of the advance of its glyphs, on both sides together. */
    public float extraWidth(final int fontSize, final float inkAbove, final float inkBelow) {
        final float boldExtra = bold ? boldOffset(fontSize) : 0;
        return boldExtra + leftOverhang(inkBelow) + rightOverhang(inkAbove);
    }

    /**
     * Widens inkRange = {reach above the baseline, reach below the baseline} by the glyph quads of the text,
     * at the current scale of the font. It follows the placement of the quads by BitmapFontCache.
     */
    static void accumulateInk(final BitmapFontData data, final boolean flipped, final CharSequence str,
            final int start, final int end, final float[] inkRange) {
        for (int i = start; i < end; i++) {
            final Glyph glyph = data.getGlyph(str.charAt(i));
            final Glyph drawn = glyph != null ? glyph : data.missingGlyph;
            if (drawn == null || drawn.width == 0 || drawn.height == 0) {
                continue; //nothing visible, like a space or a line break
            }
            //edges of the quad relative to the y the text is drawn at
            final float near = data.ascent + drawn.yoffset * data.scaleY;
            final float far = near + drawn.height * data.scaleY;
            //the baseline is a cap height from that y, down when the font is flipped (y pointing down), else up
            final float above = flipped ? data.capHeight - near : far + data.capHeight;
            final float below = flipped ? far - data.capHeight : -data.capHeight - near;
            inkRange[0] = Math.max(inkRange[0], above);
            inkRange[1] = Math.max(inkRange[1], below);
        }
    }

    /**
     * Moves every corner in vertices[start, start + count) sideways by skew * (baselineY - y).
     * A vertex is 5 floats: x, y, color, u, v. A negative skew leans the other way (y pointing up).
     */
    static void shearVertices(final float[] vertices, final int start, final int count, final float baselineY, final float skew) {
        for (int i = start; i < start + count; i += 5) {
            vertices[i] += skew * (baselineY - vertices[i + 1]);
        }
    }
}
