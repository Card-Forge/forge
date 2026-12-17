package forge.assets;

import java.util.concurrent.atomic.AtomicInteger;

import com.badlogic.gdx.graphics.Colors;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.BitmapFont.BitmapFontData;
import com.badlogic.gdx.graphics.g2d.BitmapFont.Glyph;
import com.badlogic.gdx.graphics.g2d.GlyphLayout.GlyphRun;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.FloatArray;
import forge.util.TextBounds;

//mirrors GlyphLayout without its shared run pool, which is not thread safe
final class FTextScale {
    private static final float EPSILON = 0.0001f; //the same as in GlyphLayout
    private static final int NO_TAG = -1, ESCAPED_BRACKET = -2;
    //Cumulative diagnostic count; scaled fonts share glyphs and texture pages.
    private static final AtomicInteger SCALED_FONT_COUNT = new AtomicInteger();

    static final class Scratch {
        final float[] size = new float[2];
        final float[] ink = new float[2];
        final TextBounds bounds = new TextBounds(); //handed out by the measuring methods that return one, so the next measuring on the thread overwrites it
        private final GlyphRun run = new GlyphRun(); //not from the pool
        private final StringBuilder untagged = new StringBuilder();
    }

    private static final ThreadLocal<Scratch> SCRATCH = new ThreadLocal<Scratch>() {
        @Override
        protected Scratch initialValue() {
            return new Scratch();
        }
    };

    private FTextScale() {
    }

    static int getScaledFontCount() {
        return SCALED_FONT_COUNT.get();
    }

    static Scratch scratch() {
        return SCRATCH.get();
    }

    //how a size outside the generated ones is made: the glyphs and their pages are shared, as setScale only changes metrics
    static BitmapFont scaledFont(final BitmapFont source, final float scale) {
        final BitmapFontData data = scaledData(source.getData(), scale);
        //the glyphs have their texture coordinates already and are shared, so the constructor must not set them again
        BitmapFont scaled = new BitmapFont(data, source.getRegions(), source.usesIntegerPositions()) {
            @Override
            protected void load(final BitmapFontData data) {
            }
        };
        SCALED_FONT_COUNT.incrementAndGet();
        return scaled;
    }

    //only the metrics are copied, never change the shared glyphs or their pages after this
    static BitmapFontData scaledData(final BitmapFontData source, final float scale) {
        final BitmapFontData copy = new BitmapFontData();
        copy.name = source.name;
        copy.imagePaths = source.imagePaths;
        copy.fontFile = source.fontFile;
        copy.flipped = source.flipped;
        copy.padTop = source.padTop;
        copy.padRight = source.padRight;
        copy.padBottom = source.padBottom;
        copy.padLeft = source.padLeft;
        copy.lineHeight = source.lineHeight;
        copy.capHeight = source.capHeight;
        copy.ascent = source.ascent;
        copy.descent = source.descent;
        copy.down = source.down;
        copy.blankLineScale = source.blankLineScale;
        copy.scaleX = source.scaleX;
        copy.scaleY = source.scaleY;
        copy.markupEnabled = source.markupEnabled;
        copy.cursorX = source.cursorX;
        copy.spaceXadvance = source.spaceXadvance;
        copy.xHeight = source.xHeight;
        copy.breakChars = source.breakChars;
        copy.xChars = source.xChars;
        copy.capChars = source.capChars;
        for (int page = 0; page < source.glyphs.length; page++) {
            copy.glyphs[page] = source.glyphs[page]; //the array itself
        }
        copy.missingGlyph = source.missingGlyph;
        copy.setScale(scale);
        return copy;
    }

    //no screen needs a bigger font, and it keeps a bad height from making endless sizes
    static final int LARGEST_SIZE = 16384;

    //The biggest size above max whose line height fits, or max. Above max the line height grows in proportion to the size,
    //so it is worked out from the line height at max, and no font is made just to try a size.
    static int biggestFittingSize(final int max, final float height, final float lineHeightAtMax) {
        if (!(lineHeightAtMax > 0) || !(height > lineHeightAtMax) || Float.isInfinite(height)) { //also not a number
            return max;
        }
        int size = (int) Math.max(max, Math.min(LARGEST_SIZE, Math.floor((double) height / lineHeightAtMax * max)));
        while (size > max && lineHeightAtMax * ((float) size / max) > height) { //the estimate can be off by rounding
            size--;
        }
        while (size < LARGEST_SIZE && lineHeightAtMax * ((float) (size + 1) / max) <= height) {
            size++;
        }
        return size;
    }

    //leaves width and height in size, wrapWidth is only used when wrap is set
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
        final Scratch scratch = scratch();
        final GlyphRun run = scratch.run;
        final Array<Glyph> glyphs = run.glyphs;
        final FloatArray xAdvances = run.xAdvances;
        float width = 0, y = 0;
        int lineStart = start;
        while (lineStart < end) {
            int lineEnd = lineStart;
            while (lineEnd < end && str.charAt(lineEnd) != '\n') {
                lineEnd++;
            }
            //like GlyphLayout, leave out the color tags, textStart ends up after the last one
            int textStart = lineStart;
            CharSequence text = str;
            int from = lineStart, to = lineEnd;
            if (data.markupEnabled) {
                final StringBuilder untagged = scratch.untagged;
                untagged.setLength(0);
                for (int i = lineStart; i < lineEnd; ) {
                    if (str.charAt(i++) != '[') {
                        continue;
                    }
                    final int length = tagLength(str, i, lineEnd);
                    if (length >= 0) {
                        untagged.append(str, textStart, i - 1);
                        i += length + 1;
                        textStart = i;
                    } else if (length == ESCAPED_BRACKET) {
                        i++;
                    }
                }
                untagged.append(str, textStart, lineEnd);
                text = untagged;
                from = 0;
                to = untagged.length();
            }
            run.reset();
            data.getGlyphs(run, text, from, to, null);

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
                y += lineEnd == textStart ? data.down * data.blankLineScale : data.down;
            }
            lineStart = lineEnd + 1;
        }
        size[0] = width;
        size[1] = data.capHeight + Math.abs(y);
    }

    //length of the color tag at start, else NO_TAG or ESCAPED_BRACKET, as in GlyphLayout.parseColorMarkup
    private static int tagLength(CharSequence str, int start, int end) {
        if (start == end) {
            return NO_TAG;
        }
        switch (str.charAt(start)) {
        case '#': //RRGGBB or RRGGBBAA, or fewer digits
            for (int i = start + 1; i < end; i++) {
                final char c = str.charAt(i);
                if (c == ']') {
                    return i < start + 2 || i > start + 9 ? NO_TAG : i - start;
                }
                if (!(c >= '0' && c <= '9' || c >= 'A' && c <= 'F' || c >= 'a' && c <= 'f')) {
                    break;
                }
            }
            return NO_TAG;
        case '[':
            return ESCAPED_BRACKET;
        case ']': //back to the previous color
            return 0;
        default: //a named color
            for (int i = start + 1; i < end; i++) {
                if (str.charAt(i) == ']') {
                    return Colors.get(str.subSequence(start, i).toString()) == null ? NO_TAG : i - start;
                }
            }
            return NO_TAG;
        }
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
