package forge.assets;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.concurrent.ConcurrentHashMap;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.*;
import com.badlogic.gdx.graphics.g2d.BitmapFont.BitmapFontData;
import com.badlogic.gdx.graphics.g2d.BitmapFont.Glyph;
import com.badlogic.gdx.graphics.g2d.freetype.FreeTypeFontGenerator;
import com.badlogic.gdx.graphics.g2d.freetype.FreeTypeFontGenerator.FreeTypeFontParameter;
import com.badlogic.gdx.graphics.glutils.PixmapTextureData;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.GdxRuntimeException;

import forge.Forge;
import forge.gui.FThreads;
import forge.gui.GuiBase;
import forge.gui.util.FontCharacters;
import forge.localinstance.properties.ForgeConstants;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.util.FileUtil;
import forge.util.Lang;
import forge.util.LineReader;
import forge.util.TextBounds;
import forge.util.Utils;

public class FSkinFont {
    private static final int MIN_FONT_SIZE = 8;
    private static int MAX_FONT_SIZE = 72;

    private static final int MAX_FONT_SIZE_LESS_GLYPHS = 72;
    private static final int MAX_FONT_SIZE_MANY_GLYPHS = 36;

    private static final String TTF_FILE = "font1.ttf";
    //the font of the card image renderer (the text drawn on a card without a picture), the rest of the UI uses TTF_FILE
    private static final String CARD_TTF_FILE = "font2.ttf";
    //cached fonts are named after their family, so the two never share (or overwrite) a file
    private static final String UI_FONT_PREFIX = "f";
    private static final String CARD_FONT_PREFIX = "c";
    //kept next to the cached fonts, holds the fingerprint of the font file they were made from
    private static final String STAMP_SUFFIX = ".stamp";
    //The card font file that is used, null when there is none and the UI font has to be used for cards too.
    //Looked up once, since it asks the file system, and again when the skin, the language or the fonts change.
    private static volatile FileHandle cardTtfFile;
    private static volatile boolean cardTtfFileChecked;
    //scales the sizes of an installed card font towards the skin font's widths, see getSizeFactor
    private static volatile float cardSizeFactor = 1;
    //the card font found for a height, so drawing cards does not search the sizes again for every card
    private static final ConcurrentHashMap<Integer, FSkinFont> CARD_HEIGHT_FONTS = new ConcurrentHashMap<>();
    private static final int MAX_CACHED_CARD_HEIGHTS = 256;
    private static HashMap<String, String> langUniqueCharacterSet = new HashMap<>();

    static {
        FileUtil.ensureDirectoryExists(ForgeConstants.FONTS_DIR);
    }
    public static FSkinFont get(final int unscaledSize) {
        return _get((int)Utils.scale(unscaledSize));
    }
    public static FSkinFont _get(final int scaledSize) {
        FSkinFont skinFont = Forge.getAssets().fonts().get(scaledSize);
        if (skinFont == null) {
            skinFont = new FSkinFont(scaledSize);
            Forge.getAssets().fonts().put(scaledSize, skinFont);
        }
        return skinFont;
    }

    //the font for the text of cards, it is the UI font when there is no card font file
    public static FSkinFont card(final int unscaledSize) {
        return _getCard((int)Utils.scale(unscaledSize));
    }
    public static FSkinFont _getCard(final int scaledSize) {
        if (getCardTtfFile() == null) {
            return _get(scaledSize);
        }
        FSkinFont skinFont = Forge.getAssets().cardFonts().get(scaledSize);
        if (skinFont == null) {
            skinFont = new FSkinFont(scaledSize, true);
            Forge.getAssets().cardFonts().put(scaledSize, skinFont);
        }
        //not made (yet), do not leave the caller without a font
        return skinFont.font != null ? skinFont : _get(scaledSize);
    }

    //Like forHeight for the card font. Card fonts are not all made at startup, and every size that is tried is made
    //(and saved) when it does not exist yet, so the sizes are bisected instead of walked, and the answer is remembered.
    public static FSkinFont forCardHeight(final float height) {
        if (getCardTtfFile() == null) {
            return forHeight(height);
        }
        final Integer key = Float.floatToIntBits(height);
        FSkinFont skinFont = CARD_HEIGHT_FONTS.get(key);
        if (skinFont != null && skinFont.font != null) {
            return skinFont;
        }
        final float fitHeight = height * cardSizeFactor;
        int low = MIN_FONT_SIZE, high = MAX_FONT_SIZE; //the biggest size that is not taller than fitHeight
        while (low < high) {
            final int middle = (low + high + 1) >>> 1;
            if (_getCard(middle).getLineHeight() > fitHeight) {
                high = middle - 1;
            } else {
                low = middle;
            }
        }
        int size = low;
        if (size == MAX_FONT_SIZE) { //bigger sizes are the biggest one scaled up
            while (_getCard(size + 1).getLineHeight() <= fitHeight) {
                size++;
            }
        }
        skinFont = _getCard(size);
        if (CARD_HEIGHT_FONTS.size() >= MAX_CACHED_CARD_HEIGHTS) {
            CARD_HEIGHT_FONTS.clear();
        }
        CARD_HEIGHT_FONTS.put(key, skinFont);
        return skinFont;
    }

    public static boolean usesCjkFont() {
        return Lang.initInstance(Forge.locale).getFontFile() != null && !Forge.forcedEnglishonCJKMissing;
    }

    //the chosen installed font, else the font file of the skin or of the default skin, null for none or for a CJK language
    private static FileHandle getCardTtfFile() {
        if (usesCjkFont()) { //its font has to draw all the text, and the language can change after the skin is loaded
            return null;
        }
        if (!cardTtfFileChecked) {
            FileHandle skinFile = FSkin.getSkinFile(CARD_TTF_FILE);
            if (!skinFile.exists()) {
                skinFile = FSkin.getDefaultSkinFile(CARD_TTF_FILE);
                if (!skinFile.exists()) {
                    skinFile = null;
                }
            }
            final FileHandle systemFile = getSystemFontFile(FPref.UI_CARD_IMAGE_RENDER_FONT_FAMILY);
            final boolean useSystemFile = systemFile != null && systemFile.exists();
            cardSizeFactor = useSystemFile && skinFile != null ? getSizeFactor(skinFile, systemFile) : 1;
            cardTtfFile = useSystemFile ? systemFile : skinFile;
            cardTtfFileChecked = true;
        }
        return cardTtfFile;
    }

    //Smaller for a wider font. Bigger for a narrower one, but only until its capitals are as tall as the skin font's,
    //as some card boxes are sized from the cap height.
    private static float getSizeFactor(final FileHandle skinFile, final FileHandle systemFile) {
        try {
            final float[] skin = getWidthAndCapPerLineHeight(skinFile);
            final float[] system = getWidthAndCapPerLineHeight(systemFile);
            return Math.min(skin[0] / system[0], Math.max(1f, skin[1] / system[1]));
        } catch (Exception e) {
            System.err.println("Could not compare the size of " + systemFile.name() + " with the skin font: " + e.getMessage());
            return 1;
        }
    }

    private static float[] getWidthAndCapPerLineHeight(final FileHandle ttfFile) {
        final FreeTypeFontGenerator generator = new FreeTypeFontGenerator(ttfFile);
        final PixmapPacker packer = new PixmapPacker(512, 512, Pixmap.Format.RGBA8888, 2, false);
        try {
            final FreeTypeFontParameter parameter = new FreeTypeFontParameter();
            parameter.characters = FontCharacters.WIDTH_SAMPLE;
            parameter.size = 40;
            parameter.packer = packer;
            final BitmapFontData data = generator.generateData(parameter);
            float width = 0;
            for (int i = 0; i < FontCharacters.WIDTH_SAMPLE.length(); i++) {
                final Glyph glyph = data.getGlyph(FontCharacters.WIDTH_SAMPLE.charAt(i));
                if (glyph != null) {
                    width += glyph.xadvance;
                }
            }
            return new float[] { width / data.lineHeight, data.capHeight / data.lineHeight };
        } finally {
            packer.dispose();
            generator.dispose();
        }
    }

    //the chosen installed font, else the font file of the skin; a CJK language keeps the skin's, as its own font draws the text
    private static FileHandle getUiTtfFile() {
        final FileHandle file = usesCjkFont() ? null : getSystemFontFile(FPref.UI_FONT_FAMILY);
        return file != null ? file : FSkin.getSkinFile(TTF_FILE);
    }

    //the installed font chosen in a preference, null when none is chosen or it is not installed
    private static FileHandle getSystemFontFile(final FPref pref) {
        final String family = FModel.getPreferences().getPref(pref);
        if (family.isEmpty()) {
            return null; //spares the scan of the installed fonts
        }
        final String path = Forge.getDeviceAdapter().getSystemFonts().get(family);
        return path == null ? null : Gdx.files.absolute(path);
    }

    private static void forgetCardFontState() {
        cardTtfFileChecked = false;
        CARD_HEIGHT_FONTS.clear();
    }

    public static FSkinFont forHeight(final float height) {
        int size = MIN_FONT_SIZE + 1;
        while (true) {
            FSkinFont f = _get(size);
            if (f != null && f.getLineHeight() > height) {
                return _get(size - 1);
            }
            size++;
        }
    }

    //pre-load all supported font sizes
    public static void preloadAll(String language) {
        //todo:really check the language glyph is a lot
        MAX_FONT_SIZE = (Lang.initInstance(language).getFontFile() != null) ? MAX_FONT_SIZE_MANY_GLYPHS : MAX_FONT_SIZE_LESS_GLYPHS;
        for (int size = MIN_FONT_SIZE; size <= MAX_FONT_SIZE; size++) {
            _get(size);
        }
    }

    //delete all cached font files
    public static void deleteCachedFiles() {
        final FileHandle dir = Gdx.files.absolute(ForgeConstants.FONTS_DIR);
        for (FileHandle fontFile : dir.list()) {
            if (isCachedFile(fontFile)) {
                fontFile.delete();
            }
        }
    }

    //Cached fonts are used as long as they exist, so they are deleted when the font file in use is not the one
    //they were made from. Must run on the render thread, after the skin directory is chosen.
    static void clearCacheIfFontChanged() {
        forgetCardFontState(); //the skin may have another card font, or none
        clearCacheIfFontChanged(getUiTtfFile(), TTF_FILE, UI_FONT_PREFIX);
        final FileHandle cardTtf = getCardTtfFile();
        if (cardTtf != null) {
            clearCacheIfFontChanged(cardTtf, CARD_TTF_FILE, CARD_FONT_PREFIX);
        }
    }

    private static void clearCacheIfFontChanged(final FileHandle ttfFile, final String role, final String prefix) {
        if (!ttfFile.exists()) {
            return; //nothing to make new fonts from, keep the cached ones
        }
        try {
            final String fingerprint = FontFingerprint.of(ttfFile);
            final FileHandle dir = Gdx.files.absolute(ForgeConstants.FONTS_DIR);
            final FileHandle stampFile = dir.child(role + STAMP_SUFFIX); //named after the role, as an installed font can replace the skin's file
            if (stampFile.exists() && fingerprint.equals(stampFile.readString("UTF-8"))) {
                return;
            }
            System.out.println("Clearing the font cache, it was not made from " + ttfFile.path());
            unloadCachedFonts(dir, prefix); //or the asset manager would hand out the old fonts again
            deleteCachedFiles(prefix);
            final boolean deleted = !hasCachedFiles(dir, prefix);
            updateAll();
            if (deleted) { //else try again on the next start
                stampFile.writeString(fingerprint, false, "UTF-8");
            }
        } catch (Exception e) {
            System.err.println("Could not check the font cache for changes of " + ttfFile.name() + ": " + e.getMessage());
        }
    }

    private static void unloadCachedFonts(FileHandle dir, String prefix) {
        for (FileHandle file : dir.list()) {
            if (!file.name().endsWith(".fnt") || !file.name().startsWith(prefix)) {
                continue;
            }
            final String path = file.path();
            while (Forge.getAssets().manager().isLoaded(path)) { //once for every time it was loaded
                Forge.getAssets().manager().unload(path);
            }
        }
    }

    private static void deleteCachedFiles(String prefix) {
        final FileHandle dir = Gdx.files.absolute(ForgeConstants.FONTS_DIR);
        for (FileHandle fontFile : dir.list()) {
            if (isCachedFile(fontFile) && fontFile.name().startsWith(prefix)) {
                fontFile.delete();
            }
        }
    }

    private static boolean isCachedFile(FileHandle file) {
        final String name = file.name();
        return name.endsWith(".fnt") || name.endsWith(".png");
    }

    private static boolean hasCachedFiles(FileHandle dir, String prefix) {
        for (FileHandle file : dir.list()) {
            if (isCachedFile(file) && file.name().startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    public static void updateAll() {
        forgetCardFontState();
        for (FSkinFont skinFont : Forge.getAssets().fonts().values()) {
            skinFont.updateFont();
        }
        for (FSkinFont skinFont : Forge.getAssets().cardFonts().values()) {
            skinFont.updateFont();
        }
    }

    //slack for wrapping, so a text given exactly its measured width does not wrap because of float rounding
    private static final float WRAP_SLACK = 0.01f;

    private static int[] pageCursors = new int[1];
    //font pages that styled text left on linear filtering, with the filters to give back to them
    private static final Array<Texture> SMOOTH_TEXTURES = new Array<>();
    private static final Array<Texture.TextureFilter> SMOOTH_MIN = new Array<>();
    private static final Array<Texture.TextureFilter> SMOOTH_MAG = new Array<>();

    private final int fontSize;
    private final float scale;
    private final FSkinFont base; //the regular font that owns the glyphs, this for the regular font itself
    private final boolean cardFont; //made from the card font file instead of the UI font file, the styles of a font are too
    private final FSkinFontStyle style;
    private FSkinFont boldVariant, italicVariant, boldItalicVariant; //made when first asked for, kept on the base
    BitmapFont font;

    //a style of an existing font, it shares the glyphs of its base and never loads or generates a font
    private FSkinFont(FSkinFont base0, FSkinFontStyle style0) {
        base = base0;
        style = style0;
        fontSize = base0.fontSize;
        scale = base0.scale;
        cardFont = base0.cardFont;
    }

    private FSkinFont(int fontSize0) {
        this(fontSize0, false);
    }

    private FSkinFont(int fontSize0, boolean cardFont0) {
        base = this;
        cardFont = cardFont0;
        style = FSkinFontStyle.REGULAR;
        if (fontSize0 > MAX_FONT_SIZE) {
            scale = (float)fontSize0 / MAX_FONT_SIZE;
        }
        else if (fontSize0 < MIN_FONT_SIZE) {
            scale = (float)fontSize0 / MIN_FONT_SIZE;
        }
        else {
            scale = 1;
        }
        fontSize = fontSize0;
        updateFont();
    }
    public FSkinFontStyle getStyle() {
        return style;
    }
    public FSkinFont bold() {
        return withStyle(FSkinFontStyle.of(true, style.isItalic()));
    }
    public FSkinFont italic() {
        return withStyle(FSkinFontStyle.of(style.isBold(), true));
    }
    public FSkinFont boldItalic() {
        return withStyle(FSkinFontStyle.BOLD_ITALIC);
    }
    public FSkinFont regular() {
        return base;
    }
    public FSkinFont withStyle(FSkinFontStyle newStyle) {
        if (newStyle == null || newStyle == FSkinFontStyle.REGULAR) {
            return base;
        }
        if (newStyle == style) {
            return this;
        }
        switch (newStyle) {
            case BOLD:
                if (base.boldVariant == null) base.boldVariant = new FSkinFont(base, newStyle);
                return base.boldVariant;
            case ITALIC:
                if (base.italicVariant == null) base.italicVariant = new FSkinFont(base, newStyle);
                return base.italicVariant;
            default:
                if (base.boldItalicVariant == null) base.boldItalicVariant = new FSkinFont(base, newStyle);
                return base.boldItalicVariant;
        }
    }
    static int indexOf (CharSequence text, char ch, int start) {
        final int n = text.length();
        for (; start < n; start++)
            if (text.charAt(start) == ch) return start;
        return n;

    }
    public int computeVisibleGlyphs (CharSequence str, int start, int end, float availableWidth) {
        final BitmapFont font = base.font;
        if (font == null)
            return 0;
        BitmapFontData data = font.getData();
        int index = start;
        float width = 0;
        Glyph lastGlyph = null;
        availableWidth /= data.scaleX;

        for (; index < end; index++) {
            char ch = str.charAt(index);
            if (ch == '[' && data.markupEnabled) {
                index++;
                if (!(index < end && str.charAt(index) == '[')) { // non escaped '['
                    while (index < end && str.charAt(index) != ']')
                        index++;
                    continue;
                }
            }

            Glyph g = data.getGlyph(ch);

            if (g != null) {
                if (lastGlyph != null) width += lastGlyph.getKerning(ch);
                if ((width + g.xadvance) - availableWidth > 0.001f) break;
                width += g.xadvance;
                lastGlyph = g;
            }
        }

        return index - start;
    }
    public boolean isBreakChar (char c) {
        final BitmapFont font = base.font;
        BitmapFontData data = font.getData();
        if (data.breakChars == null) return false;
        for (char br : data.breakChars)
            if (c == br) return true;
        return false;
    }
    static boolean isWhitespace (char c) {
        switch (c) {
            case '\n':
            case '\r':
            case '\t':
            case ' ':
                return true;
            default:
                return false;
        }
    }
    // Expose methods from font that updates scale as needed
    public TextBounds getBounds(CharSequence str) {
        updateScale(); // must update scale before measuring text
        return getBounds(str, 0, str.length());
    }
    //measuring is done on other threads too, so it must not use a GlyphLayout or any shared scratch
    public TextBounds getBounds(CharSequence str, int start, int end) {
        final TextBounds bounds = new TextBounds();
        getBounds(str, start, end, bounds);
        return bounds;
    }
    public void getBounds(CharSequence str, int start, int end, TextBounds outBounds) {
        final BitmapFont font = base.font;
        if (outBounds == null) return;
        if (font == null || str == null || start >= end || str.length() == 0 || start < 0 || end > str.length()) {
            outBounds.set(0f, 0f);
            return;
        }
        if (end - start == 1 && (str.charAt(start) == '\r' || str.charAt(start) == '\n')) {
            outBounds.set(0f, 0f);
            return;
        }
        try {
            synchronized (font.getData()) {
                updateScale();
                final float[] size = FTextScale.scratch().size;
                FTextScale.measure(font.getData(), str, start, end, 0, false, size);

                outBounds.set(size[0] + extraWidth(font, str, start, end), font.getData().capHeight);
            }
        } catch (Exception ignored) {
            // shouldn't be but lets have fallback approximation
            outBounds.set((end - start) * (font.getData().capHeight * 0.6f), font.getData().capHeight);
        }

    }
    public TextBounds getMultiLineBounds(CharSequence str) {
        final TextBounds bounds = new TextBounds();
        getMultiLineBounds(str, bounds);
        return bounds;
    }
    public void getMultiLineBounds(CharSequence str, TextBounds outBounds) {
        final BitmapFont font = base.font;
        if (outBounds == null) return;
        if (font == null || str == null || str.length() == 0) {
            outBounds.set(0f, 0f);
            return;
        }
        try {
            synchronized (font.getData()) {
                updateScale();
                final float[] size = FTextScale.scratch().size;
                FTextScale.measure(font.getData(), str, 0, str.length(), 0, false, size);

                outBounds.set(size[0] + extraWidth(font, str, 0, str.length()), size[1]);
            }
        } catch (Exception ignored) {
            // shouldn't be but lets have fallback approximation
            outBounds.set(font.getData().capHeight * 10f, font.getData().capHeight);
        }
    }
    public TextBounds getWrappedBounds(CharSequence str, float wrapWidth) {
        final TextBounds bounds = new TextBounds();
        getWrappedBounds(str, wrapWidth, bounds);
        return bounds;
    }
    public void getWrappedBounds(CharSequence str, float wrapWidth, TextBounds outBounds) {
        final BitmapFont font = base.font;
        if (outBounds == null) return;
        if (font == null || str == null || str.length() == 0) {
            outBounds.set(0f, 0f);
            return;
        }
        if (wrapWidth <= 0) wrapWidth = Integer.MAX_VALUE;

        try {
            synchronized (font.getData()) {
                updateScale();
                final float extra = extraWidth(font, str, 0, str.length());
                final float[] size = FTextScale.scratch().size;
                FTextScale.measure(font.getData(), str, 0, str.length(), layoutWidth(wrapWidth, extra, true), true, size);

                outBounds.set(size[0] + extra, size[1]);
            }
        } catch (Exception ignored) {
            // shouldn't be but lets have fallback approximation
            outBounds.set(Math.min(wrapWidth, font.getData().capHeight * 10f), font.getData().capHeight * 2f);
        }
    }
    public float getAscent() {
        final BitmapFont font = base.font;
        if (font == null)
            return 0f;
        synchronized (font.getData()) {
            updateScale();
            return font.getAscent();
        }
    }
    public float getCapHeight() {
        final BitmapFont font = base.font;
        if (font == null)
            return 0f;
        synchronized (font.getData()) {
            updateScale();
            return font.getCapHeight();
        }
    }
    public float getLineHeight() {
        final BitmapFont font = base.font;
        if (font == null)
            return 0f;
        synchronized (font.getData()) {
            updateScale();
            return font.getLineHeight();
        }
    }

    public void draw(Batch batch, String text, Color color, float x, float y, float w, boolean wrap, int horzAlignment) {
        final BitmapFont font = base.font;
        synchronized (font.getData()) { //a background measurement must not rescale the data mid draw
            updateScale();
            font.setColor(color);
            if (style == FSkinFontStyle.REGULAR) {
                restoreFilters(batch, font.getRegions());
                font.draw(batch, text, x, y, w, horzAlignment, wrap);
                return;
            }
            drawStyled(batch, font, text, x, y, w, wrap, horzAlignment);
        }
    }

    //how much wider than its glyph advances a text of this style is, the same for any way it is broken into lines
    private float extraWidth(BitmapFont font, CharSequence str, int start, int end) {
        if (style == FSkinFontStyle.REGULAR) {
            return 0;
        }
        final float[] ink = measureInk(font, str, start, end);
        return style.extraWidth(fontSize, ink[0], ink[1]);
    }

    //how far the glyphs of the text reach above and below the baseline, which only italic needs
    private float[] measureInk(BitmapFont font, CharSequence str, int start, int end) {
        final float[] ink = FTextScale.scratch().ink;
        ink[0] = 0;
        ink[1] = 0;
        if (style.isItalic()) {
            FSkinFontStyle.accumulateInk(font.getData(), font.isFlipped(), str, start, end, ink);
        }
        return ink;
    }

    //the width left for the glyph advances, used by both measuring and drawing so they break lines the same way
    private static float layoutWidth(float width, float extra, boolean wrap) {
        return wrap ? Math.max(1f, width - extra + WRAP_SLACK) : width - extra;
    }

    //Bold is the text drawn three times, spread evenly around its middle. Italic leans each line around its baseline.
    //The extra width is part of the measured width: the text starts to the right of x by what leans out to the left,
    //and is aligned in what remains of w, so the ink stays inside of the measured box for every alignment.
    private void drawStyled(Batch batch, BitmapFont font, String text, float x, float y, float w, boolean wrap, int horzAlignment) {
        final BitmapFontCache cache = font.getCache();
        final boolean oldInteger = font.usesIntegerPositions();

        final float[] ink = measureInk(font, text, 0, text.length());
        final float extra = style.extraWidth(fontSize, ink[0], ink[1]);
        final float left = style.leftOverhang(ink[1]);

        smoothFilters(batch, font.getRegions());
        try {
            font.setUseIntegerPositions(false); //rounding glyphs to whole pixels would undo the fractions
            cache.clear();
            final GlyphLayout layout = cache.addText(text, x + left, y, 0, text.length(),
                    layoutWidth(w, extra, wrap), horzAlignment, wrap);
            if (style.isItalic()) {
                shear(cache, font, layout, y);
            }
            cache.draw(batch);
            if (style.isBold()) {
                final float halfOffset = FSkinFontStyle.boldOffset(fontSize) / 2;
                for (int pass = 0; pass < 2; pass++) {
                    cache.translate(halfOffset, 0);
                    cache.draw(batch);
                }
            }
        } finally {
            font.setUseIntegerPositions(oldInteger);
        }
    }

    //leans every line of the cache around its own baseline, so pieces drawn next to each other line up
    private static void shear(BitmapFontCache cache, BitmapFont font, GlyphLayout layout, float y) {
        final int pages = font.getRegions().size;
        if (pageCursors.length < pages) {
            pageCursors = new int[pages];
        }
        Arrays.fill(pageCursors, 0);
        final boolean flipped = font.isFlipped();
        final float skew = flipped ? FSkinFontStyle.ITALIC_SKEW : -FSkinFontStyle.ITALIC_SKEW;
        final float firstBaseline = y + (flipped ? font.getData().capHeight : -font.getData().capHeight);

        //the cache holds the quads of a page in the order of the runs and their glyphs
        for (int i = 0; i < layout.runs.size; i++) {
            final GlyphLayout.GlyphRun run = layout.runs.get(i);
            final float baseline = firstBaseline + run.y;
            for (int j = 0; j < run.glyphs.size; j++) {
                final int page = run.glyphs.get(j).page;
                FSkinFontStyle.shearVertices(cache.getVertices(page), pageCursors[page], FSkinFontStyle.FLOATS_PER_GLYPH, baseline, skew);
                pageCursors[page] += FSkinFontStyle.FLOATS_PER_GLYPH;
            }
        }
    }

    //Styled text puts glyphs between pixels, which is smooth with linear filtering only. The pages stay linear until
    //regular text needs them again, so a run of styled draws (like reminder text and its shadow) switches only once.
    //Only FSkinFont draws these pages, so nothing else sees the changed filter.
    private static void smoothFilters(Batch batch, Array<TextureRegion> regions) {
        for (int i = SMOOTH_TEXTURES.size - 1; i >= 0; i--) { //forget pages of fonts disposed meanwhile
            if (SMOOTH_TEXTURES.get(i).getTextureObjectHandle() == 0) {
                forgetSmoothed(i);
            }
        }
        boolean flushed = false;
        for (int i = 0; i < regions.size; i++) {
            final Texture texture = regions.get(i).getTexture();
            if (texture.getMinFilter() == Texture.TextureFilter.Linear && texture.getMagFilter() == Texture.TextureFilter.Linear) {
                continue;
            }
            if (!flushed) {
                batch.flush(); //what is queued must be drawn with the old filter
                flushed = true;
            }
            SMOOTH_TEXTURES.add(texture);
            SMOOTH_MIN.add(texture.getMinFilter());
            SMOOTH_MAG.add(texture.getMagFilter());
            texture.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
        }
    }

    private static void restoreFilters(Batch batch, Array<TextureRegion> regions) {
        if (SMOOTH_TEXTURES.size == 0) {
            return;
        }
        boolean flushed = false;
        for (int i = 0; i < regions.size; i++) {
            final int index = SMOOTH_TEXTURES.indexOf(regions.get(i).getTexture(), true);
            if (index < 0) {
                continue;
            }
            if (!flushed) {
                batch.flush(); //queued styled text must be drawn with the linear filter
                flushed = true;
            }
            SMOOTH_TEXTURES.get(index).setFilter(SMOOTH_MIN.get(index), SMOOTH_MAG.get(index));
            forgetSmoothed(index);
        }
    }

    private static void forgetSmoothed(int index) {
        SMOOTH_TEXTURES.removeIndex(index);
        SMOOTH_MIN.removeIndex(index);
        SMOOTH_MAG.removeIndex(index);
    }

    //update scale of font if needed
    private void updateScale() {
        final BitmapFont font = base.font;
        try {
            FTextScale.applyScale(font.getData(), scale);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public boolean canShrink() {
        return fontSize > MIN_FONT_SIZE;
    }

    public boolean canIncrease() {
        return MAX_FONT_SIZE - fontSize > 2;
    }

    public FSkinFont shrink() {
        return (cardFont ? _getCard(fontSize - 1) : _get(fontSize - 1)).withStyle(style);
    }

    public FSkinFont increase() {
        return (cardFont ? _getCard(fontSize + 3) : _get(fontSize + 3)).withStyle(style);
    }

    public String getCharacterSet(String langCode) {
        String characters = langUniqueCharacterSet.get(langCode);
        if (characters == null) {
            final StringBuilder all = new StringBuilder(FreeTypeFontGenerator.DEFAULT_CHARS);
            FontCharacters.get(langCode, FSkinFont::readLines).codePoints()
                    .filter(c -> FreeTypeFontGenerator.DEFAULT_CHARS.indexOf(c) < 0).forEach(all::appendCodePoint);
            characters = all.toString();
            langUniqueCharacterSet.put(langCode, characters);
        }
        return characters;
    }

    //the lines of a file of the assets, none when it does not exist (cardnames-en-US.txt, as English is the base language)
    private static Collection<String> readLines(String path) {
        final FileHandle file = Forge.getAssets().getFileHandle(path);
        if (!file.exists()) {
            return Collections.emptyList();
        }
        try (LineReader reader = new LineReader(file.read(), StandardCharsets.UTF_8)) {
            return reader.readLines();
        } catch (IOException e) {
            System.err.println("Error reading translation file: " + path);
            return Collections.emptyList();
        }
    }

    /** The warning to show before using an installed font file that lacks characters of the UI language, null when it has them all. */
    public static String getMissingCharactersWarning(final String path) {
        final FreeTypeFontGenerator generator;
        try {
            generator = new FreeTypeFontGenerator(Gdx.files.absolute(path));
        } catch (GdxRuntimeException e) {
            return null; //removed since the fonts were listed; it is not listed on the next start, and the skin's font is used
        }
        try {
            return FontCharacters.getMissingWarning(Forge.locale, FSkinFont::readLines, generator::hasGlyph);
        } finally {
            generator.dispose();
        }
    }

    private void updateFont() {
        String fontName = cardFont ? CARD_FONT_PREFIX : UI_FONT_PREFIX;
        if (scale != 1) {
            if (fontSize > MAX_FONT_SIZE)
                fontName += MAX_FONT_SIZE;
            else
                fontName += MIN_FONT_SIZE;
        } else {
            fontName += fontSize;
        }
        boolean useCjkFont = Lang.initInstance(Forge.locale).getFontFile() != null;
        if (!cardFont && useCjkFont && !Forge.forcedEnglishonCJKMissing) { //card fonts are never made for CJK languages
            fontName += Forge.locale;
        }
        FileHandle fontFile = Forge.getAssets().getFileHandle(ForgeConstants.FONTS_DIR + fontName + ".fnt");
        final boolean[] found = {false};
        if (fontFile != null && fontFile.exists()) {
            FThreads.invokeInEdtNowOrLater(() -> { //font must be initialized on UI thread
                try {
                    font = Forge.getAssets().manager().get(fontFile.path(), BitmapFont.class, false);
                    if (font == null && fontFile.toString().endsWith(".fnt")) {
                        Forge.getAssets().manager().load(fontFile.path(), BitmapFont.class);
                        Forge.getAssets().manager().finishLoadingAsset(fontFile.path());
                        font = Forge.getAssets().manager().get(fontFile.path(), BitmapFont.class, false);
                    }
                    if (font != null)
                        found[0] = true;
                } catch (Exception e) {
                    e.printStackTrace();
                    found[0] = false;
                }
            });
        }
        if (found[0])
            return;
        //not found generate
        if (cardFont) {
            generateFont(getCardTtfFile(), fontName, fontSize);
        } else if (useCjkFont && !Forge.forcedEnglishonCJKMissing) {
            String ttfName = Forge.CJK_Font;
            FileHandle ttfFile = Gdx.files.absolute(ForgeConstants.FONTS_DIR + ttfName + ".ttf");
            if (ttfFile != null && ttfFile.exists()) {
                generateFont(ttfFile, fontName, fontSize);
            }
        } else {
            generateFont(getUiTtfFile(), fontName, fontSize);
        }
    }

    private void generateFont(final FileHandle ttfFile, final String fontName, final int fontSize) {
        if (ttfFile == null || !ttfFile.exists()) { return; }

        final FreeTypeFontGenerator generator = new FreeTypeFontGenerator(ttfFile);

        //approximate optimal page size
        int pageSize;
        if (fontSize >= 50) {
            pageSize = 1024;
        } else if (fontSize >= 20) {
            pageSize = 512;
        } else {
            pageSize = 256;
        }
        if (Lang.initInstance(Forge.locale).getFontFile() != null && !Forge.forcedEnglishonCJKMissing) {
            pageSize = 1024;
        }

        final PixmapPacker packer = new PixmapPacker(pageSize, pageSize, Pixmap.Format.RGBA8888, 2, false);
        final FreeTypeFontParameter parameter = new FreeTypeFontParameter();
        parameter.characters = getCharacterSet(Forge.locale);
        parameter.size = fontSize;
        parameter.packer = packer;
        final FreeTypeFontGenerator.FreeTypeBitmapFontData fontData = generator.generateData(parameter);
        final Array<PixmapPacker.Page> pages = packer.getPages();

        //finish generating font on UI thread
        FThreads.invokeInEdtNowOrLater(new Runnable() {
            @Override
            public void run() {
                try {
                    if (Forge.isDisposed || Forge.getAssets() == null || Forge.getAssets().manager() == null) {
                        return;
                    }

                    Array<TextureRegion> textureRegions = new Array<>();
                    for (int i = 0; i < pages.size; i++) {
                        PixmapPacker.Page p = pages.get(i);
                        Texture texture = new Texture(new PixmapTextureData(p.getPixmap(), p.getPixmap().getFormat(), false, false)) {
                            @Override
                            public void dispose() {
                                super.dispose();
                                getTextureData().consumePixmap().dispose();
                            }
                        };
                        if (GuiBase.isIOS()) {
                            // Linear filtering renders smoother text on Retina displays; other
                            // platforms keep the original crisp Nearest filtering.
                            texture.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
                        } else {
                            texture.setFilter(Texture.TextureFilter.Nearest, Texture.TextureFilter.Nearest);
                        }
                        textureRegions.addAll(new TextureRegion(texture));
                    }

                    BitmapFont temp = new BitmapFont(fontData, textureRegions, true);

                    //create .fnt and .png files for font
                    FileHandle pixmapDir = Gdx.files.absolute(ForgeConstants.FONTS_DIR);
                    if (pixmapDir != null) {
                        FileHandle fontFile = pixmapDir.child(fontName + ".fnt");
                        BitmapFontWriter.setOutputFormat(BitmapFontWriter.OutputFormat.Text);

                        String[] pageRefs = BitmapFontWriter.writePixmaps(packer.getPages(), pixmapDir, fontName);
                        BitmapFontWriter.writeFont(temp.getData(), pageRefs, fontFile, new BitmapFontWriter.FontInfo(fontName, fontSize), 1, 1);
                        //load to assetManager
                        Forge.getAssets().manager().load(fontFile.path(), BitmapFont.class);
                        Forge.getAssets().manager().finishLoadingAsset(fontFile.path());
                        font = Forge.getAssets().manager().get(fontFile.path(), BitmapFont.class);
                    }

                    Forge.safeDispose(generator, packer, temp);
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
        });
    }

    public static Iterable<String> getAllCJKFonts() {
        final Array<String> allCJKFonts = new Array<>();

        allCJKFonts.add("None");
        final FileHandle dir = Gdx.files.absolute(ForgeConstants.FONTS_DIR);
        for (FileHandle fontFile : dir.list()) {
            String fontName = fontFile.name();
            if (!fontName.endsWith(".ttf")) { continue; }
            allCJKFonts.add(fontName.replace(".ttf", ""));
        }

        return allCJKFonts;
    }
}