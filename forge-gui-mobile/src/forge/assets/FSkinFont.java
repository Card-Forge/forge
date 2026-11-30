package forge.assets;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;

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
import com.badlogic.gdx.utils.Align;
import com.badlogic.gdx.utils.Array;

import com.badlogic.gdx.utils.IntSet;
import forge.Forge;
import forge.gui.FThreads;
import forge.gui.GuiBase;
import forge.localinstance.properties.ForgeConstants;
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
    private static HashMap<String, String> langUniqueCharacterSet = new HashMap<>();
    private static final ThreadLocal<GlyphLayout> glyphLayoutThreadLocal =
            new ThreadLocal<GlyphLayout>() {
                @Override
                protected GlyphLayout initialValue() {
                    return new GlyphLayout();
                }
            };
    private static final TextBounds TEXT_BOUNDS = new TextBounds();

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
            String name = fontFile.name();
            if (name.endsWith(".fnt") || name.endsWith(".png")) {
                fontFile.delete();
            }
        }
    }

    public static void updateAll() {
        for (FSkinFont skinFont : Forge.getAssets().fonts().values()) {
            skinFont.updateFont();
        }
    }

    //filter changes of a styled draw are undone afterwards, the draws happen on the render thread only
    private static final float[] Y_RANGE = new float[2];
    private static final Array<Texture> SMOOTH_TEXTURES = new Array<>();
    private static final Array<Texture.TextureFilter> SMOOTH_MIN = new Array<>();
    private static final Array<Texture.TextureFilter> SMOOTH_MAG = new Array<>();

    private final int fontSize;
    private final float scale;
    private final FSkinFont base; //the regular font that owns the glyphs, this for the regular font itself
    private final FSkinFontStyle style;
    private FSkinFont boldVariant, italicVariant, boldItalicVariant; //made when first asked for, kept on the base
    BitmapFont font;

    //a style of an existing font, it shares the glyphs of its base and never loads or generates a font
    private FSkinFont(FSkinFont base0, FSkinFontStyle style0) {
        base = base0;
        style = style0;
        fontSize = base0.fontSize;
        scale = base0.scale;
    }

    private FSkinFont(int fontSize0) {
        base = this;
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
    public TextBounds getBounds(CharSequence str, int start, int end) {
        getBounds(str, start, end, TEXT_BOUNDS);
        return TEXT_BOUNDS;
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
        updateScale();

        try {
            GlyphLayout layout = glyphLayoutThreadLocal.get();
            layout.setText(font, str, start, end, font.getColor(), 0, Align.left, false, null);

            outBounds.set(layout.width + style.extraWidth(fontSize, font.getData().capHeight), font.getData().capHeight);
        } catch (Exception ignored) {
            // shouldn't be but lets have fallback approximation
            outBounds.set((end - start) * (font.getData().capHeight * 0.6f), font.getData().capHeight);
        }

    }
    public TextBounds getMultiLineBounds(CharSequence str) {
        getMultiLineBounds(str, TEXT_BOUNDS);
        return TEXT_BOUNDS;
    }
    public void getMultiLineBounds(CharSequence str, TextBounds outBounds) {
        final BitmapFont font = base.font;
        if (outBounds == null) return;
        if (font == null || str == null || str.length() == 0) {
            outBounds.set(0f, 0f);
            return;
        }
        updateScale();

        try {
            GlyphLayout layout = glyphLayoutThreadLocal.get();
            layout.setText(font, str, 0, str.length(), font.getColor(), 0, Align.left, false, null);

            outBounds.set(layout.width + style.extraWidth(fontSize, font.getData().capHeight), layout.height);
        } catch (Exception ignored) {
            // shouldn't be but lets have fallback approximation
            outBounds.set(font.getData().capHeight * 10f, font.getData().capHeight);
        }



    }
    public TextBounds getWrappedBounds(CharSequence str, float wrapWidth) {
        getWrappedBounds(str, wrapWidth, TEXT_BOUNDS);
        return TEXT_BOUNDS;
    }
    public void getWrappedBounds(CharSequence str, float wrapWidth, TextBounds outBounds) {
        final BitmapFont font = base.font;
        if (outBounds == null) return;
        if (font == null || str == null || str.length() == 0) {
            outBounds.set(0f, 0f);
            return;
        }
        updateScale();
        if (wrapWidth <= 0) wrapWidth = Integer.MAX_VALUE;

        try {
            GlyphLayout layout = glyphLayoutThreadLocal.get();
            layout.setText(font, str, 0, str.length(), font.getColor(), wrapWidth, Align.left, true, null);

            outBounds.set(layout.width + style.extraWidth(fontSize, font.getData().capHeight), layout.height);
        } catch (Exception ignored) {
            // shouldn't be but lets have fallback approximation
            outBounds.set(Math.min(wrapWidth, font.getData().capHeight * 10f), font.getData().capHeight * 2f);
        }
    }
    public float getAscent() {
        final BitmapFont font = base.font;
        if (font == null)
            return 0f;
        updateScale();
        return font.getAscent();
    }
    public float getCapHeight() {
        final BitmapFont font = base.font;
        if (font == null)
            return 0f;
        updateScale();
        return font.getCapHeight();
    }
    public float getLineHeight() {
        final BitmapFont font = base.font;
        if (font == null)
            return 0f;
        updateScale();
        return font.getLineHeight();
    }

    public void draw(Batch batch, String text, Color color, float x, float y, float w, boolean wrap, int horzAlignment) {
        updateScale();
        final BitmapFont font = base.font;
        font.setColor(color);
        if (style == FSkinFontStyle.REGULAR) {
            font.draw(batch, text, x, y, w, horzAlignment, wrap);
            return;
        }
        drawStyled(batch, font, text, x, y, w, wrap, horzAlignment);
    }

    //Bold is the text drawn twice, a fraction of a pixel apart. Italic leans the glyph quads of the text.
    //Both put glyphs between pixels, which is smooth with linear filtering only, so the filter of the font pages
    //is switched to linear for the draw and put back after it. The regular text keeps its crisp look.
    private void drawStyled(Batch batch, BitmapFont font, String text, float x, float y, float w, boolean wrap, int horzAlignment) {
        final BitmapFontCache cache = font.getCache();
        final Array<TextureRegion> regions = font.getRegions();
        final boolean oldInteger = font.usesIntegerPositions();

        SMOOTH_TEXTURES.clear();
        SMOOTH_MIN.clear();
        SMOOTH_MAG.clear();
        for (int i = 0; i < regions.size; i++) {
            final Texture texture = regions.get(i).getTexture();
            if (texture.getMinFilter() == Texture.TextureFilter.Linear && texture.getMagFilter() == Texture.TextureFilter.Linear) {
                continue;
            }
            if (SMOOTH_TEXTURES.size == 0) {
                batch.flush(); //what is queued must be drawn with the old filter
            }
            SMOOTH_TEXTURES.add(texture);
            SMOOTH_MIN.add(texture.getMinFilter());
            SMOOTH_MAG.add(texture.getMagFilter());
            texture.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
        }
        try {
            font.setUseIntegerPositions(false); //rounding glyphs to whole pixels would undo the fractions
            cache.clear();
            cache.addText(text, x, y, 0, text.length(), w, horzAlignment, wrap);
            if (style.isItalic() && !wrap && text.indexOf('\n') < 0) { //leaning is made for one line
                shear(cache, font, regions.size);
            }
            cache.draw(batch);
            if (style.isBold()) {
                cache.translate(FSkinFontStyle.boldOffset(fontSize), 0);
                cache.draw(batch);
            }
        } finally {
            font.setUseIntegerPositions(oldInteger);
            if (SMOOTH_TEXTURES.size > 0) {
                batch.flush(); //draw with the linear filter before it is put back
                for (int i = 0; i < SMOOTH_TEXTURES.size; i++) {
                    SMOOTH_TEXTURES.get(i).setFilter(SMOOTH_MIN.get(i), SMOOTH_MAG.get(i));
                }
                SMOOTH_TEXTURES.clear();
            }
        }
    }

    //leans all glyphs of the cache around the vertical middle of the text, so the line keeps its place
    private static void shear(BitmapFontCache cache, BitmapFont font, int pages) {
        Y_RANGE[0] = Float.MAX_VALUE;
        Y_RANGE[1] = -Float.MAX_VALUE;
        for (int page = 0; page < pages; page++) {
            FSkinFontStyle.accumulateYRange(cache.getVertices(page), cache.getVertexCount(page), Y_RANGE);
        }
        if (Y_RANGE[0] > Y_RANGE[1]) {
            return; //no glyphs
        }
        final float centerY = (Y_RANGE[0] + Y_RANGE[1]) / 2;
        final float skew = font.isFlipped() ? FSkinFontStyle.ITALIC_SKEW : -FSkinFontStyle.ITALIC_SKEW;
        for (int page = 0; page < pages; page++) {
            FSkinFontStyle.shearVertices(cache.getVertices(page), cache.getVertexCount(page), centerY, skew);
        }
    }

    //update scale of font if needed
    private void updateScale() {
        final BitmapFont font = base.font;
        try {
            if (font.getScaleX() != scale) {
                font.getData().setScale(scale);
            }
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
        return _get(fontSize - 1).withStyle(style);
    }

    public FSkinFont increase() {
        return _get(fontSize + 3).withStyle(style);
    }

    public String getCharacterSet(String langCode) {
        if (langUniqueCharacterSet.containsKey(langCode)) {
            return langUniqueCharacterSet.get(langCode);
        }
        StringBuilder characters = new StringBuilder(FreeTypeFontGenerator.DEFAULT_CHARS);
        characters.append("•").append("—");//add bullet and long dash to default characters
        IntSet characterSet = new IntSet();
        for (int offset = 0; offset < FreeTypeFontGenerator.DEFAULT_CHARS.length();) {
            final int codePoint = FreeTypeFontGenerator.DEFAULT_CHARS.codePointAt(offset);
            characterSet.add(codePoint);
            offset += Character.charCount(codePoint);
        }
        String[] translationFilePaths = { ForgeConstants.LANG_DIR + "cardnames-" + langCode + ".txt",
                ForgeConstants.LANG_DIR + langCode + ".properties" };
        for (String translationFilePath : translationFilePaths) {
            FileHandle translationFileHandle = Forge.getAssets().getFileHandle(translationFilePath);
            // Skip if file doesn't exist (e.g., cardnames-en-US.txt doesn't exist because English is the base language)
            if (!translationFileHandle.exists()) {
                continue;
            }
            try (LineReader translationFile = new LineReader(translationFileHandle.read(),
                    StandardCharsets.UTF_8)) {
                for (String fileLine : translationFile.readLines()) {
                    final int stringLength = fileLine.length();
                    for (int offset = 0; offset < stringLength; ) {
                        final int codePoint = fileLine.codePointAt(offset);
                        if (!characterSet.contains(codePoint)) {
                            characterSet.add(codePoint);
                            characters.append(Character.toChars(codePoint));
                        }
                        offset += Character.charCount(codePoint);
                    }
                }
                translationFile.close();
            } catch (IOException e) {
                if (!"en-US".equalsIgnoreCase(langCode))
                    System.err.println("Error reading translation file: " + translationFilePath);
            }
        }
        langUniqueCharacterSet.put(langCode, characters.toString());

        return characters.toString();
    }

    private void updateFont() {
        String fontName = "f";
        if (scale != 1) {
            if (fontSize > MAX_FONT_SIZE)
                fontName += MAX_FONT_SIZE;
            else
                fontName += MIN_FONT_SIZE;
        } else {
            fontName += fontSize;
        }
        boolean useCjkFont = Lang.initInstance(Forge.locale).getFontFile() != null;
        if (useCjkFont && !Forge.forcedEnglishonCJKMissing) {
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
        if (useCjkFont && !Forge.forcedEnglishonCJKMissing) {
            String ttfName = Forge.CJK_Font;
            FileHandle ttfFile = Gdx.files.absolute(ForgeConstants.FONTS_DIR + ttfName + ".ttf");
            if (ttfFile != null && ttfFile.exists()) {
                generateFont(ttfFile, fontName, fontSize);
            }
        } else {
            generateFont(FSkin.getSkinFile(TTF_FILE), fontName, fontSize);
        }
    }

    private void generateFont(final FileHandle ttfFile, final String fontName, final int fontSize) {
        if (!ttfFile.exists()) { return; }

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
