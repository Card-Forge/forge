package forge.assets;

import com.badlogic.gdx.Files.FileType;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.assets.AssetLoaderParameters;
import com.badlogic.gdx.assets.AssetManager;
import com.badlogic.gdx.assets.loaders.FileHandleResolver;
import com.badlogic.gdx.assets.loaders.ParticleEffectLoader;
import com.badlogic.gdx.assets.loaders.TextureLoader.TextureParameter;
import com.badlogic.gdx.assets.loaders.resolvers.AbsoluteFileHandleResolver;
import com.badlogic.gdx.assets.loaders.resolvers.InternalFileHandleResolver;
import com.badlogic.gdx.audio.Music;
import com.badlogic.gdx.audio.Sound;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.TextureData;
import com.badlogic.gdx.graphics.g2d.*;
import com.badlogic.gdx.graphics.g2d.freetype.FreeTypeFontGenerator;
import com.badlogic.gdx.graphics.g2d.freetype.FreeTypeFontGeneratorLoader;
import com.badlogic.gdx.graphics.g2d.freetype.FreetypeFontLoader;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.GdxRuntimeException;
import com.badlogic.gdx.utils.ObjectMap;
import com.github.tommyettinger.textra.Font;
import forge.Forge;
import forge.animation.GifAnimation;
import forge.gui.FThreads;
import forge.gui.GuiBase;
import forge.localinstance.properties.ForgeConstants;
import forge.localinstance.skin.FSkinProp;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import static forge.assets.FSkin.getDefaultSkinFile;

public class Assets implements Disposable {
    public static Assets instance;
    public static Assets getInstance() {
        return instance == null ? instance = new Assets() : instance;
    }
    /**
     * Custom FileHandleResolver for iOS/Android that handles both:
     * - Absolute paths (for writable cache/Documents files)
     * - Relative paths (for read-only bundle resources)
     */
    private class HybridFileHandleResolver implements FileHandleResolver {
        private final AbsoluteFileHandleResolver absoluteResolver = new AbsoluteFileHandleResolver();
        private final InternalFileHandleResolver internalResolver = new InternalFileHandleResolver();

        @Override
        public FileHandle resolve(String fileName) {
            // iOS only: bundle-internal resources must resolve via internal() (the app bundle
            // lives behind a /var symlink that absolute() fails to realpath inside the sandbox).
            // All other platforms keep master's absolute-resolver behavior unchanged — Android's
            // assets are extracted to storage and were always resolved absolutely.
            if (GuiBase.isIOS() && !fileName.startsWith("/")) {
                return internalResolver.resolve(fileName);
            }
            return absoluteResolver.resolve(fileName);
        }
    }

    /**
     * FileHandle for a resource, mirroring {@link HybridFileHandleResolver} for direct (non-manager)
     * use — shared by FSkin/FSkinFont. iOS must use internal() with a relative path for bundled
     * resources (the app bundle lives behind a /var symlink that absolute() fails to realpath inside
     * the sandbox); only paths under ASSETS_DIR (the read-only bundle) are rerouted, so writable
     * locations (cache/Documents — downloaded skins, generated .fnt files, planechase pics) keep
     * absolute(), which works fine in the sandbox. Every other platform keeps absolute() throughout
     * — Android's assets are extracted to storage and are NOT reachable via internal() APK paths.
     */
    FileHandle getFileHandle(String path) {
        if (GuiBase.isIOS() && path.startsWith(ForgeConstants.ASSETS_DIR)) {
            return Gdx.files.internal(path.substring(ForgeConstants.ASSETS_DIR.length()));
        }
        return Gdx.files.absolute(path);
    }

    private MemoryTrackingAssetManager manager;
    private HashMap<Integer, FSkinFont> fonts;
    private HashMap<Integer, FSkinFont> cardFonts; //the fonts of the card image renderer, made when first needed
    private LinkedHashMap<String, FImageComplex> cardArtCache;
    private HashMap<String, FImage> avatarImages;
    private HashMap<String, FSkinImageInterface> manaImages;
    private HashMap<String, FSkinImageInterface> symbolLookup;
    private HashMap<FSkinProp, FSkinImageInterface> images;
    private HashMap<Integer, TextureRegion> avatars;
    private HashMap<Integer, TextureRegion> sleeves;
    private HashMap<Integer, TextureRegion> cracks;
    private HashMap<Integer, TextureRegion> borders;
    private HashMap<Integer, TextureRegion> deckbox;
    private HashMap<Integer, TextureRegion> cursor;
    private ObjectMap<String, Texture> fallback_skins;
    private ObjectMap<String, Texture> tmxMap;
    private Texture defaultImage, blackTexture;
    private TextureParameter textureParameter;
    private ObjectMap<String, Font> textrafonts;
    private int cFB = 0, cTM = 0, cSF = 0, cCF = 0, cSFVersion = -1;
    private long cFBVal = 0, cTMVal = 0, cSFVal = 0, cCFVal = 0;
    private Texture whiteTexture, backdropTexture, grayTexture, holofoil, miniMapTexture, coinHead, coinTail;
    private FrameBuffer cardFrameBuffer, itemFrameBuffer;
    private GifAnimation gifAnimation;
    private boolean isDisposed = false;
    private int miniMapID;
    private String transformAtlasPath;
    private TextureAtlas transformAtlas;
    private boolean transformAtlasFailed;
    private String setLogoAtlasPath;
    private TextureAtlas setLogoAtlas;
    private boolean setLogoAtlasFailed;
    private String topMenuAtlasPath;
    private TextureAtlas topMenuAtlas;
    private boolean topMenuAtlasFailed;
    private static final String COUNTER_FONT_FILE = "Roboto-Bold.ttf";
    private static final String COUNTER_FONT_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz1234567890./-+:'!—";

    private FileHandle counterFontHandle; // cached

    private Assets() {
        String titleFilename = Forge.isLandscapeMode() ? "title_bg_lq.png" : "title_bg_lq_portrait.png";
        try {
            //init titleLQ
            if (GuiBase.isMobile())
                getTexture(Gdx.files.internal("fallback_skin").child(titleFilename));
            else
                getTexture(Gdx.files.classpath("fallback_skin").child(titleFilename));
            //init transition
            if (GuiBase.isMobile())
                getTexture(Gdx.files.internal("fallback_skin").child("transition.png"));
            else
                getTexture(Gdx.files.classpath("fallback_skin").child("transition.png"));
        } catch (Exception e) {
            fallback_skins().clear();
            fallback_skins().put("title", getBlackTexture());
            fallback_skins().put("transition", getBlackTexture());
        }
    }

    @Override
    public void dispose() {
        SetLogos.clear();
        if (isDisposed) {
            return;
        }
        isDisposed = true;
        if (fallback_skins != null) {
            for (Texture texture : fallback_skins.values())
                Forge.safeDispose(texture);
            fallback_skins.clear();
        }
        if (tmxMap != null) {
            for (Texture texture : tmxMap.values())
                Forge.safeDispose(texture);
            tmxMap.clear();
        }
        if (textrafonts != null) {
            for (Font f : textrafonts.values())
                Forge.safeDispose(f);
            textrafonts.clear();
        }
        Forge.safeDispose(
            defaultImage, blackTexture, whiteTexture, backdropTexture, grayTexture, coinHead, coinTail,
            cardFrameBuffer, itemFrameBuffer, gifAnimation, miniMapTexture, transformAtlas, topMenuAtlas, setLogoAtlas);
        if (cardArtCache != null)
            cardArtCache.clear();
        if (avatarImages != null)
            avatarImages.clear();
        if (manaImages != null)
            manaImages.clear();
        if (symbolLookup != null)
            symbolLookup.clear();
        if (images != null)
            images.clear();
        if (avatars != null)
            avatars.clear();
        if (sleeves != null)
            sleeves.clear();
        if (cracks != null)
            cracks.clear();
        if (borders != null)
            borders.clear();
        if (deckbox != null)
            deckbox.clear();
        if (cursor != null)
            cursor.clear();
        if (fonts != null)
            fonts.clear();
        if (cardFonts != null)
            cardFonts.clear();
        Forge.safeDispose(manager);
    }

    public BitmapFont getCounterFont(int fontSize) {
        if (fontSize <= 0) {
            return null;
        }

        // faux key only for storing different font size params with the same ttf font
        final String key = "Roboto-Bold-" + fontSize + ".ttf";

        // Fast path: already loaded, no file system lookups
        if (manager().isLoaded(key, BitmapFont.class)) {
            return manager().get(key, BitmapFont.class);
        }

        // Resolve the TTF only once
        if (counterFontHandle == null || !counterFontHandle.exists()) {
            counterFontHandle = getFileHandle(ForgeConstants.COMMON_FONTS_DIR + "/" + COUNTER_FONT_FILE);
            if (counterFontHandle == null || !counterFontHandle.exists()) {
                counterFontHandle = null;
                return null; // caller should fall back to a default font ideally
            }
        }

        FreetypeFontLoader.FreeTypeFontLoaderParameter param = new FreetypeFontLoader.FreeTypeFontLoaderParameter();
        param.fontFileName = counterFontHandle.path();
        param.fontParameters.size = fontSize;
        param.fontParameters.characters = COUNTER_FONT_CHARS;
        param.fontParameters.minFilter = Texture.TextureFilter.Linear;
        param.fontParameters.magFilter = Texture.TextureFilter.Linear;
        param.fontParameters.hinting = FreeTypeFontGenerator.Hinting.AutoMedium;

        manager().load(key, BitmapFont.class, param);
        manager().finishLoadingAsset(key);
        return manager().get(key, BitmapFont.class);
    }

    public GifAnimation getGifAnimation() {
        return gifAnimation;
    }

    public void setGifAnimation(FileHandle file, Animation.PlayMode playMode) {
        if (file.exists())
            gifAnimation = new GifAnimation(file.path(), playMode);
    }

    public void playGifAnimation() {
        if (gifAnimation != null)
            gifAnimation.start();
    }

    public void stopGifAnimation() {
        if (gifAnimation != null)
            gifAnimation.stop();
    }

    /** Makes a new buffer on each call, the caller owns it and has to dispose it: disposing its color texture leaves the FBO behind. */
    public FrameBuffer getItemFrameBuffer(final int w, final int h, boolean isCard) {
        FrameBuffer buffer = isCard ? cardFrameBuffer : itemFrameBuffer;
        if (buffer == null) {
            try {
                buffer = new FrameBuffer(Pixmap.Format.RGB565, w, h, false);
            } catch (Exception e) {
                // framebuffer creation failed
                e.printStackTrace();
            }
        }
        return buffer;
    }

    public MemoryTrackingAssetManager manager() {
        if (manager == null) {
            HybridFileHandleResolver resolver = new HybridFileHandleResolver();
            manager = new MemoryTrackingAssetManager(resolver);
            manager.setLoader(Texture.class, new GreyscaleTextureLoader(resolver));
            manager.setLoader(FreeTypeFontGenerator.class, new FreeTypeFontGeneratorLoader(resolver));
            manager.setLoader(BitmapFont.class, ".ttf", new FreetypeFontLoader(resolver));
            manager.setErrorListener((asset, throwable) -> {
                if (ImageCache.handleAssetLoadError(asset.fileName, asset.type, throwable)) {
                    return;
                }
                // Preserve the existing fail-fast behavior for unrelated assets.
                throw new GdxRuntimeException("Error loading asset: " + asset.fileName, throwable);
            });
        }
        return manager;
    }

    public HashMap<Integer, FSkinFont> fonts() {
        if (fonts == null)
            fonts = new HashMap<>();
        return fonts;
    }

    public HashMap<Integer, FSkinFont> cardFonts() {
        if (cardFonts == null)
            cardFonts = new HashMap<>();
        return cardFonts;
    }

    public LinkedHashMap<String, FImageComplex> cardArtCache() {
        // LRU-capped: card art entries otherwise accumulate unboundedly over a
        // long session (memory hygiene on RAM-constrained devices)
        if (cardArtCache == null)
            cardArtCache = new LinkedHashMap<String, FImageComplex>(100, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, FImageComplex> eldest) {
                    return size() > 100;
                }
            };
        return cardArtCache;
    }

    public HashMap<String, FImage> avatarImages() {
        if (avatarImages == null)
            avatarImages = new HashMap<>();
        return avatarImages;
    }

    public HashMap<String, FSkinImageInterface> manaImages() {
        if (manaImages == null)
            manaImages = new HashMap<>();
        return manaImages;
    }

    public HashMap<String, FSkinImageInterface> symbolLookup() {
        if (symbolLookup == null)
            symbolLookup = new HashMap<>();
        return symbolLookup;
    }

    public HashMap<FSkinProp, FSkinImageInterface> images() {
        if (images == null)
            images = new HashMap<>();
        return images;
    }

    public HashMap<Integer, TextureRegion> avatars() {
        if (avatars == null)
            avatars = new HashMap<>();
        return avatars;
    }

    public HashMap<Integer, TextureRegion> sleeves() {
        if (sleeves == null)
            sleeves = new HashMap<>();
        return sleeves;
    }

    public HashMap<Integer, TextureRegion> cracks() {
        if (cracks == null)
            cracks = new HashMap<>();
        return cracks;
    }

    public HashMap<Integer, TextureRegion> borders() {
        if (borders == null)
            borders = new HashMap<>();
        return borders;
    }

    public HashMap<Integer, TextureRegion> deckbox() {
        if (deckbox == null)
            deckbox = new HashMap<>();
        return deckbox;
    }

    public HashMap<Integer, TextureRegion> cursor() {
        if (cursor == null)
            cursor = new HashMap<>();
        return cursor;
    }

    public ObjectMap<String, Texture> fallback_skins() {
        if (fallback_skins == null)
            fallback_skins = new ObjectMap<String, Texture>() {
                @Override
                public Texture put(String key, Texture value) {
                    Texture old = remove(key);
                    if (old != null)
                        old.dispose();
                    return super.put(key, value);
                }
            };
        return fallback_skins;
    }

    public ObjectMap<String, Texture> tmxMap() {
        if (tmxMap == null)
            tmxMap = new ObjectMap<>();
        return tmxMap;
    }

    public TextureParameter getTextureFilter() {
        if (textureParameter == null)
            textureParameter = new TextureParameter();
        if (Forge.isTextureFilteringEnabled()) {
            textureParameter.genMipMaps = true;
            textureParameter.minFilter = Texture.TextureFilter.MipMapLinearLinear;
            textureParameter.magFilter = Texture.TextureFilter.Linear;
        } else {
            textureParameter.genMipMaps = false;
            textureParameter.minFilter = Texture.TextureFilter.Nearest;
            textureParameter.magFilter = Texture.TextureFilter.Nearest;
        }
        return textureParameter;
    }

    public Texture getTexture(FileHandle file) {
        return getTexture(file, true);
    }

    public Texture getTexture(FileHandle file, boolean required) {
        return getTexture(file, false, required);
    }

    public Texture getTexture(FileHandle file, boolean is2D, boolean required) {
        if (isDisposed)
            return null;
        if (file == null || !file.exists()) {
            if (!required)
                return null;
            System.err.println("Failed to load: " + file + "!. Creating dummy texture.");
            return getBlackTexture();
        }

        // internal path can be inside apk or jar..
        if (!FileType.Absolute.equals(file.type()) || file.path().contains("fallback_skin")) {
            Texture f = fallback_skins().get(file.path());
            if (f == null) {
                f = new Texture(file);
                fallback_skins().put(file.path(), f);
            }
            return f;
        }

        Texture t = manager().get(file.path(), Texture.class, false);

        if (t == null) {
            TextureParameter filters = is2D ? new TextureParameter() : copyTextureParameter(getTextureFilter());
            if (GuiBase.isIOS()) {
                filters.textureData = TextureData.Factory.loadFromFile(file, filters.format, filters.genMipMaps);
            }
            manager().load(file.path(), Texture.class, filters);
            manager().finishLoadingAsset(file.path());
            t = manager().get(file.path(), Texture.class);
        }
        return t;
    }

    private TextureParameter copyTextureParameter(TextureParameter source) {
        TextureParameter copy = new TextureParameter();
        copy.format = source.format;
        copy.genMipMaps = source.genMipMaps;
        copy.minFilter = source.minFilter;
        copy.magFilter = source.magFilter;
        copy.wrapU = source.wrapU;
        copy.wrapV = source.wrapV;
        return copy;
    }

    public ParticleEffect getEffect(FileHandle file) {
        if (file == null || !file.exists() || !FileType.Absolute.equals(file.type())) {
            System.err.println("Failed to load: " + file + "!.");
            return null;
        }
        ParticleEffect effect = manager().get(file.path(), ParticleEffect.class, false);
        if (effect == null) {
            manager().load(file.path(), ParticleEffect.class, new ParticleEffectLoader.ParticleEffectParameter());
            manager().finishLoadingAsset(file.path());
            effect = manager().get(file.path(), ParticleEffect.class);
        }
        return effect;
    }

    public Texture getDefaultImage() {
        if (defaultImage == null) {
            FileHandle blankImage = getFileHandle(ForgeConstants.NO_CARD_FILE);
            if (blankImage.exists()) {
                defaultImage = manager().get(blankImage.path(), Texture.class, false);
                if (defaultImage != null)
                    return defaultImage;
                //if not loaded yet, load to assetmanager
                manager().load(blankImage.path(), Texture.class, getTextureFilter());
                manager().finishLoadingAsset(blankImage.path());
                defaultImage = manager().get(blankImage.path());
            } else {
                defaultImage = getBlackTexture();
            }
        }
        return defaultImage;
    }

    public void loadTexture(FileHandle file) {
        loadTexture(file, getTextureFilter());
    }

    public void loadTexture(FileHandle file, TextureParameter parameter) {
        try {
            if (file == null || !file.exists())
                return;

            if (!FileType.Absolute.equals(file.type()))
                return;
            manager().load(file.path(), Texture.class, parameter);
            manager().finishLoadingAsset(file.path());
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private Texture setTexture(Texture texture, Color color, float alphaComposite) {
        if (texture != null)
            return texture;
        Pixmap P = new Pixmap(1, 1, Pixmap.Format.RGBA8888);
        P.setColor(color.r, color.g, color.b, alphaComposite);
        P.drawPixel(0, 0);
        texture = new Texture(P);
        P.dispose();
        return texture;
    }

    public Texture getWhiteTexture() {
        if (whiteTexture == null)
            whiteTexture = setTexture(whiteTexture, Color.WHITE, 1f);
        return whiteTexture;
    }

    public Texture getBackropTexture() {
        if (backdropTexture == null)
            backdropTexture = setTexture(backdropTexture, Color.BLACK, 0.5f);
        return backdropTexture;
    }

    public Texture getGrayTexture() {
        if (grayTexture == null)
            grayTexture = setTexture(grayTexture, Color.DARK_GRAY, 0.5f);
        return grayTexture;
    }

    private Texture getBlackTexture() {
        if (blackTexture == null)
            blackTexture = setTexture(blackTexture, Color.BLACK, 1f);
        return blackTexture;
    }

    public Texture getCoinHead() {
        if (coinHead == null) {
            coinHead = getTexture(getDefaultSkinFile("coin_heads.png"));
        }
        return coinHead;
    }

    public Texture getCoinTail() {
        if (coinTail == null) {
            coinTail = getTexture(getDefaultSkinFile("coin_tails.png"));
        }
        return coinTail;
    }

    public TextureAtlas getTransformAtlas() {
        if (isDisposed || transformAtlasFailed)
            return null;
        try {
            if (transformAtlasPath == null && transformAtlas == null) {
                FileHandle file = getDefaultSkinFile("sprite_transform.atlas");
                if (file == null || !file.exists()) {
                    transformAtlasFailed = true;
                    return null;
                }
                if (FileType.Absolute.equals(file.type())) {
                    transformAtlasPath = file.path();
                } else { //inside an apk or jar, the asset manager can't see it
                    transformAtlas = new TextureAtlas(file);
                    smoothAtlas(transformAtlas);
                }
            }
            if (transformAtlas != null)
                return transformAtlas;
            TextureAtlas atlas = manager().get(transformAtlasPath, TextureAtlas.class, false);
            if (atlas == null) {
                manager().load(transformAtlasPath, TextureAtlas.class);
                manager().finishLoadingAsset(transformAtlasPath);
                atlas = manager().get(transformAtlasPath, TextureAtlas.class);
                smoothAtlas(atlas);
            }
            return atlas;
        } catch (Exception e) {
            transformAtlasFailed = true;
            System.err.println("Failed to load sprite_transform.atlas: " + e.getMessage());
            return null;
        }
    }

    /** Icons of the match screen's top menu in the compact layout: topmenu.atlas next to sprite_transform.atlas in the default skin folder. */
    public TextureAtlas getTopMenuAtlas() {
        if (isDisposed || topMenuAtlasFailed)
            return null;
        try {
            if (topMenuAtlasPath == null && topMenuAtlas == null) {
                FileHandle file = getDefaultSkinFile("topmenu.atlas");
                if (file == null || !file.exists()) {
                    topMenuAtlasFailed = true;
                    return null;
                }
                if (FileType.Absolute.equals(file.type())) {
                    topMenuAtlasPath = file.path();
                } else { //inside an apk or jar, the asset manager can't see it
                    topMenuAtlas = new TextureAtlas(file);
                    smoothAtlas(topMenuAtlas);
                }
            }
            if (topMenuAtlas != null)
                return topMenuAtlas;
            TextureAtlas atlas = manager().get(topMenuAtlasPath, TextureAtlas.class, false);
            if (atlas == null) {
                manager().load(topMenuAtlasPath, TextureAtlas.class);
                manager().finishLoadingAsset(topMenuAtlasPath);
                atlas = manager().get(topMenuAtlasPath, TextureAtlas.class);
                smoothAtlas(atlas);
            }
            return atlas;
        } catch (Exception e) {
            topMenuAtlasFailed = true;
            System.err.println("Failed to load topmenu.atlas: " + e.getMessage());
            return null;
        }
    }

    /** Single colour logos of the sets, named by set code: setlogo.atlas next to sprite_transform.atlas in the default skin folder. */
    public TextureAtlas getSetLogoAtlas() {
        if (isDisposed || setLogoAtlasFailed)
            return null;
        try {
            if (setLogoAtlasPath == null && setLogoAtlas == null) {
                FileHandle file = getDefaultSkinFile("setlogo.atlas");
                if (file == null || !file.exists()) {
                    setLogoAtlasFailed = true;
                    return null;
                }
                if (FileType.Absolute.equals(file.type())) {
                    setLogoAtlasPath = file.path();
                } else { //inside an apk or jar, the asset manager can't see it
                    setLogoAtlas = new TextureAtlas(file);
                    smoothSetLogoAtlas(setLogoAtlas);
                }
            }
            if (setLogoAtlas != null)
                return setLogoAtlas;
            TextureAtlas atlas = manager().get(setLogoAtlasPath, TextureAtlas.class, false);
            if (atlas == null) {
                manager().load(setLogoAtlasPath, TextureAtlas.class);
                manager().finishLoadingAsset(setLogoAtlasPath);
                atlas = manager().get(setLogoAtlasPath, TextureAtlas.class);
                smoothSetLogoAtlas(atlas);
            }
            return atlas;
        } catch (Exception e) {
            setLogoAtlasFailed = true;
            System.err.println("Failed to load setlogo.atlas: " + e.getMessage());
            return null;
        }
    }

    /**
     * The logos are drawn far smaller than they are in the atlas, so they always need its mipmaps, even without the
     * texture filtering setting: picking single pixels makes their edges jagged.
     */
    private void smoothSetLogoAtlas(TextureAtlas atlas) {
        for (Texture t : atlas.getTextures())
            t.setFilter(Texture.TextureFilter.MipMapLinearLinear, Texture.TextureFilter.Linear);
    }

    private void smoothAtlas(TextureAtlas atlas) {
        for (Texture t : atlas.getTextures())
            t.setFilter(getTextureFilter().minFilter, getTextureFilter().magFilter);
    }

    public Texture getHolofoil() {
        if (holofoil == null) {
            holofoil = getTexture(getDefaultSkinFile("holofoil.png"));
        }
        return holofoil;
    }

    public Texture getNewMiniMapTexture(Pixmap pixmap) {
        if (pixmap == null)
            return null;
        if (miniMapID == pixmap.hashCode())
            return miniMapTexture;
        try {
            // try to reuse existing texture to save VRAM init and overwrite the pixeldata
            if (miniMapTexture != null
                && miniMapTexture.getWidth() == pixmap.getWidth()
                && miniMapTexture.getHeight() == pixmap.getHeight()) {
                miniMapTexture.draw(pixmap, 0, 0);
            } else {
                if (miniMapTexture != null)
                    miniMapTexture.dispose();
                miniMapTexture = new Texture(pixmap);
            }
        } catch (Exception e) {
            // if somehow we can't reuse the existing texture then dispose and initialize a new one
            if (miniMapTexture != null)
                miniMapTexture.dispose();
            miniMapTexture = new Texture(pixmap);
        }
        miniMapID = pixmap.hashCode();
        return miniMapTexture;
    }

    public Font getTextraFont(BitmapFont bitmapFont, TextureAtlas item_atlas, TextureAtlas pixelmana_atlas) {
        if (textrafonts == null)
            textrafonts = new ObjectMap<>();
        if (!textrafonts.containsKey("textrafont")) {
            Font font = new Font(bitmapFont, 0f, 2f, 0f, 1f);
            font.addAtlas(item_atlas, 0f, 6f, 0f);
            //problematic atlas since some buttons are small, and this is too big for some buttons, need a way to enable
            //this via property
            //font.addAtlas(pixelmana_atlas, -90f, 20f, 0f);
            font.integerPosition = false;
            textrafonts.put("textrafont", font);
        }
        return textrafonts.get("textrafont");
    }

    public Font getKeysFont(BitmapFont bitmapFont, TextureAtlas keys_atlas) {
        if (textrafonts == null)
            textrafonts = new ObjectMap<>();
        if (!textrafonts.containsKey("keysfont")) {
            Font font = new Font(bitmapFont);
            font.addAtlas(keys_atlas, 0f, 6f, 0f);
            font.integerPosition = false;
            textrafonts.put("keysfont", font);
        }
        return textrafonts.get("keysfont");
    }

    public Font getTextraFont(String name, BitmapFont bitmapFont, TextureAtlas items_atlas) {
        if (textrafonts == null)
            textrafonts = new ObjectMap<>();
        if (!textrafonts.containsKey(name)) {
            Font font = new Font(bitmapFont, 0f, 2f, 0f, 1f);
            font.addAtlas(items_atlas, 0f, 6f, 0f);
            font.integerPosition = false;
            textrafonts.put(name, font);
        }
        return textrafonts.get(name);
    }

    public Font getGenericHeaderFont(BitmapFont bitmapFont) {
        if (textrafonts == null)
            textrafonts = new ObjectMap<>();
        if (!textrafonts.containsKey("GenericHeaderFont")) {
            Font font = new Font(bitmapFont, 0f, -0.5f, 0f, -2.5f);
            font.integerPosition = false;
            textrafonts.put("GenericHeaderFont", font);
        }
        return textrafonts.get("GenericHeaderFont");
    }

    public Music getMusic(FileHandle file) {
        if (file == null || !file.exists() || !FileType.Absolute.equals(file.type())) {
            System.err.println("Failed to load: " + file + "!.");
            return null;
        }
        Music music = manager().get(file.path(), Music.class, false);
        if (music == null) {
            // A load failure (unsupported/corrupt file, or audio unavailable) must
            // not propagate: getMusic is called synchronously from the render loop
            // (adventure dialog voice), where an uncaught exception kills the app.
            // Callers already treat null as "no audio".
            try {
                manager().load(file.path(), Music.class);
                manager().finishLoadingAsset(file.path());
                music = manager().get(file.path(), Music.class);
            } catch (Exception e) {
                System.err.println("Failed to load music " + file.path() + ": " + e.getMessage());
                return null;
            }
        }
        return music;
    }

    public Sound getSound(FileHandle file) {
        if (file == null || !file.exists() || !FileType.Absolute.equals(file.type())) {
            System.err.println("Failed to load: " + file + "!.");
            return null;
        }
        Sound sound = manager().get(file.path(), Sound.class, false);
        if (sound == null) {
            manager().load(file.path(), Sound.class);
            manager().finishLoadingAsset(file.path());
            sound = manager().get(file.path(), Sound.class);
        }
        return sound;
    }

    public class MemoryTrackingAssetManager extends AssetManager {
        private long currentMemory;
        private Map<String, Long> memoryPerFile;

        public MemoryTrackingAssetManager(FileHandleResolver resolver) {
            super(resolver);

            currentMemory = 0;
            memoryPerFile = new HashMap<>();
        }

        @SuppressWarnings("unchecked")
        private long calculateTextureSize(AssetManager assetManager, String fileName, Class<?> type) {
            if (!Forge.showFPS)
                return 0;
            Texture texture = (Texture) assetManager.get(fileName, type);
            TextureData textureData = texture.getTextureData();
            long textureSize = (long) textureData.getWidth() * textureData.getHeight();
            if (Forge.isTextureFilteringEnabled())
                textureSize = textureSize + (textureSize / 3);
            memoryPerFile.put(fileName, calcTextureDataSize(textureSize, textureData.getFormat()));

            return memoryPerFile.values().stream().mapToLong(Long::longValue).sum() + calcFonts() +
                calculateObjectMaps(fallback_skins()) + calculateObjectMaps(tmxMap());
        }

        @SuppressWarnings("unchecked")
        private long calculateObjectMaps(ObjectMap<?, Texture> objectMap) {
            if (!Forge.showFPS)
                return 0;
            if (objectMap == null || objectMap.isEmpty())
                return 0;
            if (objectMap == tmxMap) {
                if (cTM == objectMap.size)
                    return cTMVal;
                else
                    cTM = objectMap.size;
            }
            if (objectMap == fallback_skins) {
                if (cFB == objectMap.size)
                    return cFBVal;
                else
                    cFB = objectMap.size;
            }
            long sum = 0;
            for (Texture texture : objectMap.values()) {
                TextureData textureData = texture.getTextureData();
                long textureSize = (long) textureData.getWidth() * textureData.getHeight();
                if (Forge.isTextureFilteringEnabled())
                    textureSize = textureSize + (textureSize / 3);
                sum += calcTextureDataSize(textureSize, textureData.getFormat());
            }
            if (objectMap == tmxMap)
                cTMVal = sum;
            if (objectMap == fallback_skins)
                cFBVal = sum;
            return sum;
        }

        private long calcFonts() {
            if (!Forge.showFPS)
                return 0;
            final int count = (fonts == null ? 0 : fonts.size()) + (cardFonts == null ? 0 : cardFonts.size());
            if (count == 0)
                return 0;
            final int version = FSkinFont.getFontVersion(); //read first, a font replaced while summing makes the next call sum again
            if (cSF == count && cSFVersion == version)
                return cSFVal;
            cSF = count;
            cSFVersion = version;
            long val = 0;
            IdentityHashMap<Texture, Boolean> countedTextures = new IdentityHashMap<>();
            if (fonts != null) {
                for (FSkinFont sf : fonts.values()) {
                    val += calcBitmapFont(sf.font, countedTextures);
                }
            }
            if (cardFonts != null) {
                for (FSkinFont sf : cardFonts.values()) {
                    val += calcBitmapFont(sf.font, countedTextures);
                }
            }
            cSFVal = val;
            return cSFVal;
        }

        private long calcBitmapFont(BitmapFont bitmapFont, IdentityHashMap<Texture, Boolean> countedTextures) {
            if (bitmapFont == null)
                return 0;
            long val = 0;
            for (TextureRegion tr : bitmapFont.getRegions()) {
                Texture t = tr.getTexture();
                if (countedTextures.put(t, Boolean.TRUE) == null) {
                    val += (long) t.getWidth() * t.getHeight() * 4L;
                }
            }
            return val;
        }

        private long calcTextureDataSize(long textureSize, Pixmap.Format format) {
            switch (format) {
                case RGB565:
                case RGBA4444:
                    return textureSize * 2;
                case RGB888:
                    return textureSize * 3;
                case RGBA8888:
                    return textureSize * 4;
                default: //assume plain RGB888
                    return textureSize * 3;
            }
        }

        @SuppressWarnings("unchecked")
        @Override
        public synchronized <T> void load(String fileName, Class<T> type, AssetLoaderParameters<T> parameter) {
            if (type.equals(Texture.class)) {
                if (parameter == null) {
                    parameter = (AssetLoaderParameters<T>) getTextureFilter();
                }
                // shared filter holds our own prior wrapper; chaining overflows the stack — replace it, but keep a fresh caller's callback (libgdx refcount restore on context loss)
                boolean sharedFilter = parameter == (Object) textureParameter;
                final AssetLoaderParameters.LoadedCallback prevCallback = sharedFilter ? null : parameter.loadedCallback;
                parameter.loadedCallback = (assetManager, fileName1, type1) -> {
                    if (prevCallback != null) {
                        prevCallback.finishedLoading(assetManager, fileName1, type1);
                    }
                    currentMemory = calculateTextureSize(assetManager, fileName1, type1);
                };
            }
            super.load(fileName, type, parameter);
        }

        @Override
        public synchronized void unload(String fileName) {
            if (isLoaded(fileName))
                super.unload(fileName);
            memoryPerFile.remove(fileName);
            cardArtCache().clear();
        }

        @Override
        public <T> T finishLoadingAsset(String fileName) {
            FThreads.assertExecutedByEdt(true);
            return super.finishLoadingAsset(fileName);
        }

        public float getMemoryInMegabytes() {
            return (float) currentMemory / 1024f / 1024f;
        }
    }
}
