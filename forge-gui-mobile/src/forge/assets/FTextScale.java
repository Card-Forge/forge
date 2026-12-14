package forge.assets;

import com.badlogic.gdx.graphics.g2d.BitmapFont.BitmapFontData;
import com.badlogic.gdx.graphics.g2d.BitmapFont.Glyph;
import com.badlogic.gdx.graphics.g2d.GlyphLayout.GlyphRun;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.FloatArray;

final class FTextScale {
    private static final float EPSILON = 0.0001f; //the same as in GlyphLayout

    private FTextScale() {
    }

    /** Leaves in size the width and the height of the text from start to end. wrapWidth is only used when wrap is set. */
    static void measure(final BitmapFontData data, final CharSequence str, final int start, final int end,
            float wrapWidth, final boolean wrap, final float[] size) {
        size[0] = 0;
        size[1] = data.capHeight;
        if (start == end) {
            return;
        }
        if (wrap) {
            wrapWidth = Math.max(wrapWidth, data.spaceXadvance * 3);
        }
        float width = 0, y = 0;
        int lineStart = start;
        while (lineStart < end) {
            int lineEnd = lineStart;
            while (lineEnd < end && str.charAt(lineEnd) != '\n') {
                lineEnd++;
            }
            final GlyphRun run = new GlyphRun(); //not from the pool
            data.getGlyphs(run, str, lineStart, lineEnd, null);
            final Array<Glyph> glyphs = run.glyphs;
            final FloatArray xAdvances = run.xAdvances;

            if (wrap && glyphs.size > 0) {
                float runWidth = xAdvances.get(0) + xAdvances.get(1); //at least the first glyph fits
                for (int i = 2; i < xAdvances.size; i++) {
                    if (runWidth + glyphWidth(glyphs.get(i - 1), data) - EPSILON <= wrapWidth) {
                        runWidth += xAdvances.get(i);
                        continue;
                    }
                    int wrapIndex = data.getWrapIndex(glyphs, i);
                    if (wrapIndex == 0 || wrapIndex >= glyphs.size) {
                        wrapIndex = i - 1;
                    }
                    //whitespace around the break belongs to neither line
                    int firstEnd = wrapIndex;
                    while (firstEnd > 0 && data.isWhitespace((char) glyphs.get(firstEnd - 1).id)) {
                        firstEnd--;
                    }
                    int nextStart = wrapIndex;
                    while (nextStart < glyphs.size && data.isWhitespace((char) glyphs.get(nextStart).id)) {
                        nextStart++;
                    }
                    if (firstEnd > 0) {
                        width = Math.max(width, lineWidth(data, glyphs, xAdvances, firstEnd));
                    }
                    if (nextStart >= glyphs.size) {
                        glyphs.clear(); //only whitespace was left
                        break;
                    }
                    //the rest becomes the next line
                    glyphs.removeRange(0, nextStart - 1);
                    xAdvances.removeRange(1, nextStart);
                    final Glyph first = glyphs.first();
                    xAdvances.set(0, (first.fixedWidth ? 0 : -first.xoffset * data.scaleX) - data.padLeft);
                    y += data.down;
                    runWidth = xAdvances.get(0) + xAdvances.get(1);
                    i = 1;
                }
            }
            if (glyphs.size > 0) {
                width = Math.max(width, lineWidth(data, glyphs, xAdvances, glyphs.size));
            }
            if (lineEnd < end) { //ended by a line break
                y += lineEnd == lineStart ? data.down * data.blankLineScale : data.down;
            }
            lineStart = lineEnd + 1;
        }
        size[0] = width;
        size[1] = data.capHeight + Math.abs(y);
    }

    //the width of the first count glyphs as a line, where the last one counts up to its right edge
    private static float lineWidth(BitmapFontData data, Array<Glyph> glyphs, FloatArray xAdvances, int count) {
        float x = xAdvances.get(0), max = 0;
        for (int i = 0; i < count; i++) {
            final Glyph glyph = glyphs.get(i);
            final float right = x + glyphWidth(glyph, data);
            max = Math.max(max, right);
            if (i < count - 1 || glyph.fixedWidth) {
                x += xAdvances.get(i + 1);
            } else {
                x = right;
            }
        }
        return Math.max(x, max);
    }

    private static float glyphWidth(Glyph glyph, BitmapFontData data) {
        return (glyph.fixedWidth ? glyph.xadvance : glyph.width + glyph.xoffset) * data.scaleX - data.padRight;
    }
}
