/*
 * Forge: Play Magic: the Gathering.
 * Copyright (C) 2011  Forge Team
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package forge.assets;

import java.io.File;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

import com.badlogic.gdx.assets.AssetManager;
import com.badlogic.gdx.assets.loaders.TextureLoader.TextureParameter;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.TextureData;
import com.badlogic.gdx.graphics.glutils.FileTextureData;
import com.google.common.base.Supplier;
import com.google.common.base.Suppliers;
import com.google.common.collect.EvictingQueue;
import com.google.common.collect.Queues;
import com.google.common.collect.Sets;
import forge.deck.DeckProxy;
import forge.item.PaperToken;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.TextureRegion;

import forge.Forge;
import forge.adventure.scene.HudScene;
import forge.adventure.scene.Scene;
import forge.adventure.scene.UIScene;
import forge.ImageKeys;
import forge.card.CardEdition;
import forge.card.CardRenderer;
import forge.gui.FThreads;
import forge.gui.GuiBase;
import forge.deck.Deck;
import forge.game.card.CardView;
import forge.game.player.IHasIcon;
import forge.item.InventoryItem;
import forge.item.PaperCard;
import forge.localinstance.properties.ForgeConstants;
import forge.localinstance.properties.ForgePreferences;
import forge.model.FModel;
import forge.toolbox.FOptionPane;
import forge.util.ImageUtil;

/**
 * This class stores ALL card images in a cache with soft values. this means
 * that the images may be collected when they are not needed any more, but will
 * be kept as long as possible.
 * <p/>
 * The keys are the following:
 * <ul>
 * <li>Keys start with the file name, extension is skipped</li>
 * <li>The key without suffix belongs to the unmodified image from the file</li>
 * </ul>
 *
 * @author Forge
 * @version $Id: ImageCache.java 24769 2014-02-09 13:56:04Z Hellfish $
 */
public class ImageCache {
    private static ImageCache imageCache;
    private Supplier<HashSet<String>> missingIconKeys = Suppliers.memoize(HashSet::new);

    public int counter = 0;
    private int maxCardCapacity = 300; //default card capacity
    private EvictingQueue<String> q;
    private Set<String> cardsLoaded;
    private Queue<String> syncQ;
    // Card textures are loaded asynchronously. Keep their keys until AssetManager has finished
    // loading them so completed textures can be registered with the LRU even if they are no
    // longer visible when the decode finishes.
    private final Map<String, String> pendingCardTextures = new HashMap<>();
    // Track only loads requested by ImageCache; another AssetManager client may have queued
    // the same path, and this cache must not cancel a load it does not own.
    private final Set<String> ownedPendingCardTextures = new HashSet<>();
    // Remember failed files for this application session to avoid retrying them.
    private final Set<String> failedCardTexturePaths = new LinkedHashSet<>();
    private boolean failedCardTextureWarningPosted;
    private boolean failedCardTextureWarningShown;
    private static final int MAX_FAILED_TEXTURE_NAMES_IN_DIALOG = 8;
    private int maxPendingCardTextures = Integer.MAX_VALUE;
    // Keep textures used by the previous and current render frames resident. The previous-frame
    // set matters because rendering is sequential: cards later in this frame have not yet been
    // touched when early cards are drawn.
    private Set<String> previousFrameCardTextures = new HashSet<>();
    private Set<String> currentFrameCardTextures = new HashSet<>();

    public static ImageCache getInstance() {
        if (imageCache == null) {
            imageCache = new ImageCache();
            imageCache.initCache(Forge.cacheSize);
        }
        return imageCache;
    }
    static boolean handleAssetLoadError(String fileName, Class<?> assetType, Throwable error) {
        if (assetType != Texture.class || imageCache == null) {
            return false;
        }
        return imageCache.handlePendingCardTextureFailure(fileName, error);
    }

    private void initCache(int capacity) {
        //override maxCardCapacity
        maxCardCapacity = capacity;
        final long maxHeapBytes = Runtime.getRuntime().maxMemory();
        if (GuiBase.isAndroid()) {
            // Physical device RAM is not the app's Java heap. In particular, devices with 6-12 GB
            // of RAM can still run Forge with a 512 MB heap, so never let autoCache raise the
            // resident texture count beyond what that heap can reasonably support.
            maxCardCapacity = androidCardCacheCapacity(maxHeapBytes, capacity);
            maxPendingCardTextures = androidPendingTextureLimit(maxHeapBytes);
        } else if (GuiBase.isIOS()) {
            // iOS: downloaded card textures use CardTextureData and the AssetManager owns their
            // lifecycle. Preserve the existing conservative resident limit.
            boolean lowRam = Forge.totalDeviceRAM > 0 && Forge.totalDeviceRAM <= 4500;
            maxCardCapacity = lowRam ? 48 : 120;
        }
        //init q
        q = EvictingQueue.create(maxCardCapacity);
        //init syncQ for threadsafe use
        syncQ = Queues.synchronizedQueue(q);
        int cl = maxCardCapacity + (maxCardCapacity / 3);
        cardsLoaded = new HashSet<>(cl);
    }

    /**
     * Conservative Android resident-card limits based on the heap actually available to Forge,
     * not the device's total physical RAM. Keep these limits in one place for easy tuning.
     */
    static int androidCardCacheCapacity(long maxHeapBytes, int configuredCapacity) {
        final int heapLimit;
        if (maxHeapBytes <= (384L << 20)) {
            heapLimit = 24;
        } else if (maxHeapBytes <= (512L << 20)) {
            heapLimit = 48;
        } else if (maxHeapBytes <= (768L << 20)) {
            heapLimit = 64;
        } else if (maxHeapBytes <= (1024L << 20)) {
            heapLimit = 96;
        } else {
            heapLimit = 120;
        }
        return Math.max(1, Math.min(Math.max(1, configuredCapacity), heapLimit));
    }

    /** Limit outstanding card loads as well as the number of resident textures. */
    static int androidPendingTextureLimit(long maxHeapBytes) {
        if (maxHeapBytes <= (384L << 20)) {
            return 1;
        }
        if (maxHeapBytes <= (768L << 20)) {
            return 2;
        }
        return 4;
    }

    private Set<String> getCardsLoaded() {
        if (cardsLoaded == null) {
            cardsLoaded = new HashSet<>(maxCardCapacity + (maxCardCapacity / 3));
        }
        return cardsLoaded;
    }

    private EvictingQueue<String> getQ() {
        if (q == null) {
            q = EvictingQueue.create(maxCardCapacity);
        }
        return q;
    }

    private Queue<String> getSyncQ() {
        if (syncQ == null)
            syncQ = Queues.synchronizedQueue(getQ());
        return syncQ;
    }


    public Texture getDefaultImage() {
        return Forge.getAssets().getDefaultImage();
    }

    private Supplier<HashMap<String, ImageRecord>> imageRecord = Suppliers.memoize(() -> new HashMap<>(maxCardCapacity + (maxCardCapacity / 3)));
    private boolean imageLoaded, delayLoadRequested;
    private long lastLoaderPumpFrame = -1; // frame in which the asset loader was last pumped from loadAsset
    private long lastEvictionFrame = -1;

    public void allowSingleLoad() {
        imageLoaded = false; //reset at the beginning of each render
        delayLoadRequested = false;
        // Retain the preceding frame's visible textures until the new frame has completed.
        // This prevents render-order-dependent eviction in multiplayer games.
        Set<String> oldPrevious = previousFrameCardTextures;
        previousFrameCardTextures = currentFrameCardTextures;
        currentFrameCardTextures = oldPrevious;
        currentFrameCardTextures.clear();
        // AssetManager needs to be pumped while a decode is pending, even when the card that
        // requested it has scrolled off-screen and no longer calls getImage().
        if (!pendingCardTextures.isEmpty()) {
            pumpLoaderOncePerFrame();
        }
        notifyFailedCardTextureWarningIfReady();
        // Release textures that have not been used in either of the preceding two frames.
        unloadCardTextures(false);
    }

    public void clear() {
        missingIconKeys.get().clear();
        ImageKeys.clearMissingCards();
    }

    public void disposeTextures() {
        CardRenderer.clearcardArtCache();
        //unload all cardsLoaded
        try {
            for (String fileName : getCardsLoaded()) {
                if (Forge.getAssets().manager().get(fileName, Texture.class, false) != null) {
                    Forge.getAssets().manager().unload(fileName);
                }
            }
        } catch (Exception ignored) {}
        getCardsLoaded().clear();
        getSyncQ().clear();
        // AssetManager also owns loads that have not completed yet. Cancel queued card loads
        // before clearing their bookkeeping, or they can finish after this cache is reset.
        try {
            AssetManager manager = Forge.getAssets().manager();
            for (String fileName : new HashSet<>(ownedPendingCardTextures)) {
                if (manager.contains(fileName)) {
                    manager.unload(fileName);
                }
            }
        } catch (Exception ignored) {}
        ownedPendingCardTextures.clear();
        pendingCardTextures.clear();
        previousFrameCardTextures.clear();
        currentFrameCardTextures.clear();
        imageRecord.get().clear();
        counter = 0;
        ((Forge) Gdx.app.getApplicationListener()).needsUpdate = true;
    }

    /**
     * Update counter for use with adventure mode since it uses direct loading for assetmanager for loot and shops
     */
    public void updateSynqCount(File file, int count) {
        if (file == null)
            return;
        String fileName = file.getPath();
        getSyncQ().remove(fileName);
        getSyncQ().add(fileName);
        getCardsLoaded().add(fileName);
        counter += count;
    }

    public Texture getImage(InventoryItem ii) {
        boolean useDefault = ii instanceof DeckProxy;
        String imageKey = ii.getImageKey(false);
        if (imageKey != null) {
            if (imageKey.startsWith(ImageKeys.CARD_PREFIX) || imageKey.startsWith(ImageKeys.TOKEN_PREFIX))
                return getImage(ii.getImageKey(false), useDefault, false);
        }
        return getImage(ii.getImageKey(false), true, true);
    }

    /**
     * retrieve an icon from the cache.  returns the current skin's ICO_UNKNOWN if the icon image is not found
     * in the cache and cannot be loaded from disk.
     */
    public FImage getIcon(IHasIcon ihi) {
        String imageKey = ihi.getIconImageKey();
        final Texture icon;
        if (missingIconKeys.get().contains(imageKey) || (icon = getImage(ihi.getIconImageKey(), false, true)) == null) {
            missingIconKeys.get().add(imageKey);
            return FSkinImage.UNKNOWN;
        }
        return new FTextureImage(icon);
    }

    /**
     * checks the card image exists from the disk.
     */
    public boolean imageKeyFileExists(String imageKey) {
        if (StringUtils.isEmpty(imageKey))
            return false;

        if (imageKey.length() < 2)
            return false;

        final String prefix = imageKey.substring(0, 2);

        PaperCard paperCard;
        if (prefix.equals(ImageKeys.CARD_PREFIX)) {
            try {
                paperCard = ImageUtil.getPaperCardFromImageKey(imageKey);
            } catch (Exception e) {
                return false;
            }
            if (paperCard == null)
                return false;

            if (!FModel.getPreferences().getPrefBoolean(ForgePreferences.FPref.UI_ENABLE_ONLINE_IMAGE_FETCHER)) {
                return paperCard.hasImage();
            } else {
                final boolean backFace = imageKey.endsWith(ImageKeys.BACKFACE_POSTFIX);
                String specColor = "";
                if (imageKey.endsWith(ImageKeys.SPECFACE_W)) {
                    specColor = "white";
                } else if (imageKey.endsWith(ImageKeys.SPECFACE_U)) {
                    specColor = "blue";
                } else if (imageKey.endsWith(ImageKeys.SPECFACE_B)) {
                    specColor = "black";
                } else if (imageKey.endsWith(ImageKeys.SPECFACE_R)) {
                    specColor = "red";
                } else if (imageKey.endsWith(ImageKeys.SPECFACE_G)) {
                    specColor = "green";
                }
                String cardfilename;
                if (backFace) {
                    cardfilename = paperCard.getCardAltImageKey();
                } else if (!specColor.isEmpty()) {
                    cardfilename = ImageUtil.getImageKey(paperCard, specColor, true);
                } else {
                    cardfilename = paperCard.getCardImageKey();
                }
                return ImageKeys.getCachedCardsFile(cardfilename) != null;
            }
        } else if (prefix.equals(ImageKeys.TOKEN_PREFIX)) {
            final String tokenfilename = imageKey.substring(2) + ".jpg";
            File tokenFile = new File(ForgeConstants.CACHE_TOKEN_PICS_DIR, tokenfilename);
            return ImageKeys.getCachedFile(tokenFile) != null;
        }

        return true;
    }

    /**
     * Helper for normalizing imageKey
     */
    private static String normalizeImageKey(String imageKey) {
        if (StringUtils.isBlank(imageKey)) return "";

        // detect suffixes
        boolean altState = imageKey.endsWith(ImageKeys.BACKFACE_POSTFIX);
        String specColor = "";
        if (imageKey.endsWith(ImageKeys.SPECFACE_W)) specColor = "white";
        else if (imageKey.endsWith(ImageKeys.SPECFACE_U)) specColor = "blue";
        else if (imageKey.endsWith(ImageKeys.SPECFACE_B)) specColor = "black";
        else if (imageKey.endsWith(ImageKeys.SPECFACE_R)) specColor = "red";
        else if (imageKey.endsWith(ImageKeys.SPECFACE_G)) specColor = "green";

        // strip suffixes
        if (altState) {
            imageKey = imageKey.substring(0, imageKey.length() - ImageKeys.BACKFACE_POSTFIX.length());
        } else if (!specColor.isEmpty()) {
            imageKey = imageKey.substring(0, imageKey.length() - ImageKeys.SPECFACE_W.length());
        }

        // resolve to actual card/token key
        if (imageKey.startsWith(ImageKeys.CARD_PREFIX)) {
            PaperCard card = ImageUtil.getPaperCardFromImageKey(imageKey);
            if (card != null) {
                if (altState) {
                    imageKey = card.getCardAltImageKey();
                } else if (!specColor.isEmpty()) {
                    imageKey = ImageUtil.getImageKey(card, specColor, true);
                } else {
                    imageKey = card.getCardImageKey();
                }
            }
        } else if (imageKey.startsWith(ImageKeys.TOKEN_PREFIX)) {
            PaperToken token = ImageUtil.getPaperTokenFromImageKey(imageKey);
            if (token != null) {
                imageKey = token.getCardImageKey();
            }
        }

        return imageKey;
    }

    /**
     * This requests the original unscaled image from the cache for the given key.
     * If the image does not exist then it can return a default image if desired.
     * <p>
     * If the requested image is not present in the cache then it attempts to load
     * the image from file (slower) and then add it to the cache for fast future access.
     * </p>
     */
    public Texture getImage(String imageKey, boolean useDefaultIfNotFound) {
        return getImage(imageKey, useDefaultIfNotFound, false);
    }

    public Texture getImage(String imageKey, boolean useDefaultIfNotFound, boolean others) {
        if (FModel.getPreferences().getPrefBoolean(ForgePreferences.FPref.UI_DISABLE_CARD_IMAGES))
            return null;

        if (StringUtils.isEmpty(imageKey)) {
            return null;
        }

        imageKey = normalizeImageKey(imageKey);

        if (StringUtils.isBlank(imageKey)) {
            if (useDefaultIfNotFound)
                return getDefaultImage();
            else
                return null;
        }

        Texture image;
        File imageFile = ImageKeys.getImageFile(imageKey);
        updatePendingCardTextures(Forge.getAssets().manager());
        if (useDefaultIfNotFound) {
            // Load from file and add to cache if not found in cache initially.
            image = getAsset(imageFile);

            if (image != null) {
                if (!others) {
                    if (imageFile != null) {
                        pendingCardTextures.remove(imageFile.getPath());
                        ownedPendingCardTextures.remove(imageFile.getPath());
                    }
                    trackLoadedCardTexture(imageKey, imageFile, image, true);
                }
                return image;
            }

            if (imageLoaded) { //prevent loading more than one image each render for performance
                if (!delayLoadRequested) {
                    //ensure images continue to load even if no input is being received
                    delayLoadRequested = true;
                    Gdx.graphics.requestRendering();
                }
                return null;
            }
            imageLoaded = true;
        }

        try {
            image = loadAsset(imageKey, imageFile, others);
        } catch (final Exception ex) {
            // surface silent texture-load failures (iOS diagnosis)
            System.err.println("LOAD-DEBUG loadAsset failed for " + imageKey
                    + " (file=" + (imageFile != null ? imageFile.getPath() : "null") + "): " + ex);
            ex.printStackTrace();
            image = null;
        }

        // No image file exists for the given key so optionally associate with
        // a default "not available" image.
        if (image == null) {
            if (useDefaultIfNotFound) {
                image = getDefaultImage();
                /*fix not loading image file since we intentionally not to update the cache in order for the
                  image fetcher to update automatically after the card image/s are downloaded*/
                imageLoaded = false;
                if (image != null && imageRecord.get().get(image.toString()) == null)
                    imageRecord.get().put(image.toString(), new ImageRecord(Color.valueOf("#171717").toString(), false, getRadius(image), image.toString().contains(".fullborder.") || image.toString().contains("tokens"))); //black border
            }
        }
        return image;
    }

    private Texture getAsset(File file) {
        if (file == null)
            return null;
        return Forge.getAssets().manager().get(file.getPath(), Texture.class, false);
    }

    /** Register/touch a loaded card texture before returning it to a renderer. */
    private void trackLoadedCardTexture(String imageKey, File file, Texture texture, boolean visibleThisFrame) {
        if (file == null || texture == null) {
            return;
        }

        final String fileName = file.getPath();
        final boolean newlyTracked = getCardsLoaded().add(fileName);
        if (visibleThisFrame) {
            currentFrameCardTextures.add(fileName);
        }
        final Queue<String> recent = getSyncQ();
        // EvictingQueue permits duplicate entries. Move the key instead so the queue represents
        // unique textures in true least-recently-used order.
        recent.remove(fileName);
        recent.add(fileName);

        final String textureKey = getTextureKey(texture);
        if (textureKey != null && imageRecord.get().get(textureKey) == null) {
            final int slash = imageKey.indexOf('/');
            final String setCode = (slash < 0 ? imageKey : imageKey.substring(0, slash))
                    .trim().toUpperCase();
            final int radius;
            if (setCode.equals("A") || setCode.equals("LEA") || setCode.equals("B") || setCode.equals("LEB")) {
                radius = 28;
            } else if (setCode.equals("MED") || setCode.equals("ME2") || setCode.equals("ME3")
                    || setCode.equals("ME4") || setCode.equals("TD0") || setCode.equals("TD1")) {
                radius = 25;
            } else {
                radius = 22;
            }
            boolean isFullBorder = isDownloadedCardImage(fileName) || fileName.contains(".fullborder.")
                    || fileName.contains("tokens");
            updateImageRecord(texture, textureKey, radius, isFullBorder);
        }

        if (newlyTracked) {
            unloadCardTextures(false);
        }
    }

    /**
     * Record completed asynchronous loads. Without this, a card that is scrolled away before its
     * decode finishes can leave a resident AssetManager texture that is never added to cardsLoaded
     * and therefore never considered by eviction.
     */
    private void updatePendingCardTextures(AssetManager manager) {
        if (pendingCardTextures.isEmpty()) {
            return;
        }
        final Iterator<Map.Entry<String, String>> iterator = pendingCardTextures.entrySet().iterator();
        while (iterator.hasNext()) {
            final Map.Entry<String, String> entry = iterator.next();
            final String fileName = entry.getKey();
            if (manager.isLoaded(fileName, Texture.class)) {
                final Texture texture = manager.get(fileName, Texture.class, false);
                final String imageKey = entry.getValue();
                iterator.remove();
                ownedPendingCardTextures.remove(fileName);
                if (texture != null) {
                    trackLoadedCardTexture(imageKey, new File(fileName), texture, false);
                }
            } else if (!manager.contains(fileName)) {
                // A failed/cancelled load must not permanently consume a pending-load slot.
                iterator.remove();
                ownedPendingCardTextures.remove(fileName);
            }
        }
        notifyFailedCardTextureWarningIfReady();
    }

    /** Consume a failed card/token texture load and release its pending-load slot. */
    private boolean handlePendingCardTextureFailure(String fileName, Throwable error) {
        if (StringUtils.isEmpty(fileName)
                || (!pendingCardTextures.containsKey(fileName)
                && !ownedPendingCardTextures.contains(fileName))) {
            return false;
        }

        pendingCardTextures.remove(fileName);
        ownedPendingCardTextures.remove(fileName);
        if (failedCardTexturePaths.add(fileName)) {
            System.err.println("ImageCache: Failed to load cached card/token image: " + fileName);
            if (error != null) {
                error.printStackTrace(System.err);
            }
        }
        if (Gdx.graphics != null) {
            Gdx.graphics.requestRendering();
        }
        return true;
    }

    /** Show one consolidated warning after the tracked pending image loads have drained. */
    private void notifyFailedCardTextureWarningIfReady() {
        if (!isPlayerNotificationReady()
                || failedCardTextureWarningShown || failedCardTextureWarningPosted
                || failedCardTexturePaths.isEmpty() || !pendingCardTextures.isEmpty()) {
            return;
        }
        failedCardTextureWarningPosted = true;
        FThreads.invokeInEdtLater(() -> {
            failedCardTextureWarningPosted = false;
            if (!isPlayerNotificationReady()
                    || failedCardTextureWarningShown || failedCardTexturePaths.isEmpty()
                    || !pendingCardTextures.isEmpty()) {
                return;
            }
            final StringBuilder message = new StringBuilder(
                    Forge.getLocalizer().getMessage("lblImageLoadFailureIntro"));
            int shown = 0;
            for (String path : failedCardTexturePaths) {
                if (shown >= MAX_FAILED_TEXTURE_NAMES_IN_DIALOG) {
                    break;
                }
                message.append("\n - ").append(new File(path).getName());
                shown++;
            }
            if (failedCardTexturePaths.size() > shown) {
                message.append("\n").append(Forge.getLocalizer().getMessage("lblImageLoadFailureMore"));
            }
            message.append("\n\n").append(Forge.getLocalizer().getMessage("lblImageLoadFailureAdvice"));
            if (showFailedCardTextureWarning(message.toString())) {
                failedCardTextureWarningShown = true;
            }
        });
        if (Gdx.graphics != null) {
            Gdx.graphics.requestRendering();
        }
    }

    /** Use the dialog system belonging to the active mobile UI. */
    private static boolean showFailedCardTextureWarning(String message) {
        final String title = Forge.getLocalizer().getMessage("lblImageLoadFailureTitle");
        if (Forge.isMobileAdventureMode) {
            final Scene scene = Forge.getCurrentScene();
            if (scene instanceof UIScene uiScene) {
                uiScene.showImageLoadFailureDialog(title, message);
                return true;
            }
            if (scene instanceof HudScene hudScene) {
                return hudScene.showImageLoadFailureDialog(title, message);
            }
        }
        if (Forge.getCurrentScreen() != null) {
            FOptionPane.showErrorDialog(message, title);
            return true;
        }
        return false;
    }

    /**
     * Wait until the active mode has a UI capable of displaying the warning.
     */
    private static boolean isPlayerNotificationReady() {
        if (!Forge.afterDBloaded) {
            return false;
        }
        if (!Forge.isMobileAdventureMode) {
            return Forge.getCurrentScreen() != null;
        }
        final Scene scene = Forge.getCurrentScene();
        return scene instanceof UIScene || scene instanceof HudScene
                || Forge.getCurrentScreen() != null; // ForgeScene renders through the classic screen/overlay path.
    }

    /** Pump the AssetManager at most once per render frame and account for completed card loads. */
    private void pumpLoaderOncePerFrame() {
        final long frame = Gdx.graphics == null ? -1 : Gdx.graphics.getFrameId();
        if (frame >= 0 && frame == lastLoaderPumpFrame) {
            return;
        }
        lastLoaderPumpFrame = frame;
        CardRenderer.clearcardArtCache();
        final AssetManager manager = Forge.getAssets().manager();
        manager.update(16);
        updatePendingCardTextures(manager);
    }

    public int getCardsLoadedCount() {
        return getCardsLoaded().size();
    }

    private Texture loadAsset(String imageKey, File file, boolean others) {
        if (file == null)
            return null;

        final String fileName = file.getPath();
        if (failedCardTexturePaths.contains(fileName)) {
            return null;
        }
        final AssetManager manager = Forge.getAssets().manager();
        Texture check = manager.get(fileName, Texture.class, false);

        if (check != null) {
            if (!others) {
                pendingCardTextures.remove(fileName);
                ownedPendingCardTextures.remove(fileName);
                trackLoadedCardTexture(imageKey, file, check, true);
            }
            return check;
        }

        try {
            if (!manager.isLoaded(fileName, Texture.class)) {
                if (!manager.contains(fileName)) {
                    if (!others && pendingCardTextures.size() >= maxPendingCardTextures) {
                        // Let an existing decode/upload finish before accepting another card.
                        pumpLoaderOncePerFrame();
                        if (pendingCardTextures.size() >= maxPendingCardTextures) {
                            if (Gdx.graphics != null) {
                                Gdx.graphics.requestRendering();
                            }
                            return null;
                        }
                    }
                    manager.load(fileName, Texture.class, cardTextureParameter(fileName, others));
                    if (!others) {
                        pendingCardTextures.put(fileName, imageKey);
                        ownedPendingCardTextures.add(fileName);
                    }
                    counter += 1;
                } else if (!others) {
                    // The asset may have been queued by another mobile view. Track it as pending
                    // so its eventual completion still enters the card LRU.
                    pendingCardTextures.putIfAbsent(fileName, imageKey);
                }

                // AssetManager uses its asynchronous loader for decode and performs the texture
                // upload while being pumped here. The pending-card limit bounds its backlog; this
                // frame guard also prevents multiple callers from busy-waiting in the same frame.
                pumpLoaderOncePerFrame();
            }
        } catch (Exception e) {
            System.err.println("Failed to enqueue asynchronous image: " + fileName);
        }

        // Return null instantly so the view layer displays its pre-cached default fallbacks
        // placeholder cards while the image texture loads in the background.
        return null;
    }

    // Force the asset loader to immediately block and finish
    public void finishLoadingActiveQueue(String filename) {
        try {
            Forge.getAssets().manager().finishLoadingAsset(filename);
        } catch (Exception e) {
            System.err.println("ImageCache: Safe fallback bypass triggered during lifecycle force-flush step.");
        }
    }

    // Card images decode via CardTextureData, which samples the border colour on the loader thread, so
    // getpixelColorOnce doesn't decode the file again on the render thread. iOS downloaded images and
    // Android card art are also downscaled. This selects a decode PARAMETER only — it caches/gets/unloads nothing.
    private static TextureParameter cardTextureParameter(String fileName, boolean others) {
        TextureParameter p = new TextureParameter();
        final boolean androidCardTexture = GuiBase.isAndroid() && !others;
        if (isDownloadedCardImage(fileName) || androidCardTexture) {
            // Android card textures can opt out of the size and RGB565 reductions for original quality.
            final boolean preserveOriginalQuality = androidCardTexture
                    && FModel.getPreferences().getPrefBoolean(ForgePreferences.FPref.UI_ANDROID_ORIGINAL_TEXTURE_QUALITY);
            p.textureData = new CardTextureData(fileName, false, !preserveOriginalQuality,
                    androidCardTexture && !preserveOriginalQuality, androidCardTexture);
            p.minFilter = Texture.TextureFilter.Linear;
            p.magFilter = Texture.TextureFilter.Linear;
        } else {
            TextureParameter shared = Forge.getAssets().getTextureFilter();
            p.textureData = new CardTextureData(fileName, shared.genMipMaps, false, false, false);
            p.minFilter = shared.minFilter;
            p.magFilter = shared.magFilter;
        }
        return p;
    }

    /**
     * Load parameter for card, token and booster images that other views (e.g. Adventure reward and
     * shop actors) queue on the AssetManager directly instead of through {@link #getImage}.
     * On iOS, downloaded images under Documents/cache must be decoded through {@link CardTextureData}:
     * the stock FileHandle-based loader cannot reliably read them, so the texture never arrives and the
     * card draws black. Other platforms and bundled images keep the stock texture filter.
     */
    public static TextureParameter textureParameterFor(String fileName) {
        return cardTextureParameter(fileName, true);
    }

    private static boolean isDownloadedCardImage(String absolutePath) {
        return GuiBase.isIOS() && absolutePath.contains("/Documents/cache");
    }

    public void unloadCardTextures(boolean removeAll) {
        if (removeAll) {
            try {
                AssetManager manager = Forge.getAssets().manager();
                // Iterate cardsLoaded (not getAssetNames filtered by ".full") so downloaded card paths that
                // don't contain ".full" are released too, and non-card assets are never touched.
                for (String fileName : getCardsLoaded()) {
                    Texture texture = manager.get(fileName, Texture.class, false);
                    if (texture != null) {
                        manager.unload(fileName);
                    }
                }
                // AssetManager owns queued textures too; cancel pending card art before resetting.
                for (String fileName : new HashSet<>(ownedPendingCardTextures)) {
                    if (manager.contains(fileName)) {
                        manager.unload(fileName);
                    }
                }
                ownedPendingCardTextures.clear();
                pendingCardTextures.clear();
                previousFrameCardTextures.clear();
                currentFrameCardTextures.clear();
                getSyncQ().clear();
                getCardsLoaded().clear();
                imageRecord.get().clear();
                counter = 0;
                CardRenderer.clearcardArtCache();
            } catch (Exception ignored) {}
            return;
        }
        if (getCardsLoaded().size() <= maxCardCapacity)
            return;
        final long frame = Gdx.graphics == null ? -1 : Gdx.graphics.getFrameId();
        if (frame >= 0 && frame == lastEvictionFrame)
            return;
        lastEvictionFrame = frame;
        //get latest images from syncQ
        Set<String> newQ = Sets.newHashSet(getSyncQ());
        // Snapshot the difference: removing from cardsLoaded while iterating a live Guava set
        // difference can throw ConcurrentModificationException and abort the eviction pass.
        Set<String> toUnload = Sets.newHashSet(Sets.difference(getCardsLoaded(), newQ));
        //unload from assetmanager to save RAM
        try {
            for (String asset : toUnload) {
                // Keep the previous/current render-frame working set resident. The count cap is
                // a target for inactive textures, not a reason to unload cards currently visible.
                if (previousFrameCardTextures.contains(asset) || currentFrameCardTextures.contains(asset)) {
                    continue;
                }
                Texture texture = Forge.getAssets().manager().get(asset, Texture.class, false);
                if (texture != null) {
                    imageRecord.get().remove(getTextureKey(texture));
                    Forge.getAssets().manager().unload(asset);
                } else {
                    imageRecord.get().remove(asset);
                }
                getCardsLoaded().remove(asset);
            }
            //clear cachedArt since this is dependant to the loaded texture
            CardRenderer.clearcardArtCache();
            ((Forge) Gdx.app.getApplicationListener()).needsUpdate = true;
        } catch (Exception ignored) {}
    }

    public void preloadCache(final Iterable<String> keys) {
        if (FModel.getPreferences().getPrefBoolean(ForgePreferences.FPref.UI_DISABLE_CARD_IMAGES))
            return;
        // GL textures must be created on the render thread: preload is called
        // from the background match-start thread, and textures uploaded there
        // are blank on iOS (desktop drivers happen to tolerate it)
        if (Gdx.app != null && !forge.gui.FThreads.isGuiThread()) {
            Gdx.app.postRunnable(() -> preloadCache(keys));
            return;
        }
        for (String imageKey : keys) {
            if (getImage(imageKey, false) == null)
                System.err.println("could not load card image:" + imageKey);
        }
    }

    public void preloadCache(final Deck deck) {
        if (FModel.getPreferences().getPrefBoolean(ForgePreferences.FPref.UI_DISABLE_CARD_IMAGES))
            return;
        if (deck == null)
            return;
        // see preloadCache(Iterable): GL work must happen on the render thread
        if (Gdx.app != null && !forge.gui.FThreads.isGuiThread()) {
            Gdx.app.postRunnable(() -> preloadCache(deck));
            return;
        }
        if (deck.getAllCardsInASinglePool().toFlatList().size() <= 100) {
            for (PaperCard p : deck.getAllCardsInASinglePool().toFlatList()) {
                if (getImage(p.getImageKey(false), false) == null)
                    System.err.println("could not load card image:" + p);
            }
        }
    }

    // The path key for a texture, derived from the manager-owned TextureData: CardTextureData for card
    // images and WebP images, FileTextureData for everything else loaded from a file. Both
    // resolve to the same absolute path loadAsset keyed updateImageRecord by, so border lookups match.
    // Non-file textures fall back to toString().
    private String getTextureKey(Texture t) {
        if (t == null) return null;
        TextureData d = t.getTextureData();
        if (d instanceof CardTextureData) return ((CardTextureData) d).getPath();
        if (d instanceof FileTextureData) return ((FileTextureData) d).getFileHandle().path();
        return t.toString();
    }

    public TextureRegion croppedBorderImage(Texture image) {
        if (image == null)
            return null;
        String key = getTextureKey(image);
        if (key == null || (!key.contains(".fullborder.") && !key.contains("tokens")))
            return new TextureRegion(image);
        float rscale = 0.96f;
        int rw = Math.round(image.getWidth() * rscale);
        int rh = Math.round(image.getHeight() * rscale);
        int rx = Math.round((image.getWidth() - rw) / 2f);
        int ry = Math.round((image.getHeight() - rh) / 2f) - 2;
        return new TextureRegion(image, rx, ry, rw, rh);
    }

    public Color borderColor(Texture t) {
        if (t == null)
            return Color.valueOf("#171717");
        try {
            return Color.valueOf(imageRecord.get().get(getTextureKey(t)).colorValue);
        } catch (Exception e) {
            return Color.valueOf("#171717");
        }
    }

    public int getFSkinBorders(CardView c) {
        if (c == null)
            return 0;

        CardView.CardStateView state = c.getCurrentState();
        CardEdition ed = FModel.getMagicDb().getEditions().get(state.getSetCode());
        // TODO: Treatment for silver here
        if (ed != null && ed.getBorderColor() == CardEdition.BorderColor.WHITE && state.getFoilIndex() == 0)
            return 1;
        return 0;
    }
    public void updateImageRecord(Texture t, String textureString, int radius, boolean fullborder) {
        String colorString = getpixelColorOnce(t);
        Pair<String, Boolean> data = isCloserToWhite(colorString);
        imageRecord.get().put(textureString, new ImageRecord(data.getLeft(), data.getRight(), radius, fullborder));
    }

    public int getRadius(Texture t) {
        if (t == null)
            return 0;
        String key = getTextureKey(t);
        if (!key.contains("card") && !key.contains("token")) {
            return 0;
        }
        ImageRecord record = imageRecord.get().get(key);
        if (record == null)
            return 20;
        Integer i = record.cardRadius;
        if (i == null)
            return 20;
        return i;
    }

    public boolean isFullBorder(Texture image) {
        if (image == null)
            return false;
        ImageRecord record = imageRecord.get().get(getTextureKey(image));
        if (record == null)
            return false;
        return record.isFullBorder;
    }

    public FImage getBorder(String textureString) {
        ImageRecord record = imageRecord.get().get(textureString);
        if (record == null)
            return FSkinImage.IMG_BORDER_BLACK;
        Boolean border = record.isCloserToWhite;
        if (border == null)
            return FSkinImage.IMG_BORDER_BLACK;
        return border ? FSkinImage.IMG_BORDER_WHITE : FSkinImage.IMG_BORDER_BLACK;
    }

    public FImage getBorderImage(String textureString, boolean canshow) {
        if (!canshow)
            return FSkinImage.IMG_BORDER_BLACK;
        return getBorder(textureString);
    }

    public FImage getBorderImage(String textureString) {
        return getBorder(textureString);
    }

    public Color getTint(CardView c, Texture t) {
        if (c == null)
            return borderColor(t);
        if (c.isFaceDown())
            return Color.valueOf("#171717");

        CardView.CardStateView state = c.getCurrentState();
        if (state.getColors().isColorless()) { //Moonlace -> target spell or permanent becomes colorless.
            if (state.hasDevoid()) //devoid is colorless at all zones so return its corresponding border color...
                return borderColor(t);
            return Color.valueOf("#A0A6A4");
        } else if (state.getColors().isMonoColor()) {
            if (state.getColors().hasBlack())
                return Color.valueOf("#263238");
            else if (state.getColors().hasBlue())
                return Color.valueOf("#03a9f4");
            else if (state.getColors().hasRed())
                return Color.valueOf("#f44336");
            else if (state.getColors().hasGreen())
                return Color.valueOf("#4caf50 ");
            else if (state.getColors().hasWhite())
                return Color.valueOf("#f4f3e9");
        } else if (state.getColors().isMulticolor())
            return Color.valueOf("#F8DB55");

        return borderColor(t);
    }

    private String getpixelColorOnce(Texture t) {
        try {
            TextureData data = t.getTextureData();
            if (data instanceof CardTextureData card && card.getBorderColor() != null)
                return card.getBorderColor();
            if (!data.isPrepared()) data.prepare();
            Pixmap pixmap = data.consumePixmap();
            String color = sampleBorderColor(pixmap, getTextureKey(t));
            pixmap.dispose();
            return color;
        } catch (Exception e) {
            return Color.valueOf("#171717").toString();
        }
    }

    // Sample just inside the cropped card border. The raw corner
    // (1,1) is transparent or scan-white on images with rounded corners and misclassifies the border color.
    static String sampleBorderColor(Pixmap pixmap, String textureKey) {
        int x = 1, y = 1;
        // the corner of the region croppedBorderImage keeps
        if (textureKey != null && (textureKey.contains(".fullborder.") || textureKey.contains("tokens"))) {
            int w = pixmap.getWidth(), h = pixmap.getHeight();
            x += Math.round((w - Math.round(w * 0.96f)) / 2f);
            y += Math.round((h - Math.round(h * 0.96f)) / 2f) - 2;
        }
        return new Color(pixmap.getPixel(x, y)).toString();
    }

    public Pair<String, Boolean> isCloserToWhite(String c) {
        if (c == null || "".equals(c))
            return Pair.of(Color.valueOf("#171717").toString(), false);
        int c_r = Integer.parseInt(c.substring(0, 2), 16);
        int c_g = Integer.parseInt(c.substring(2, 4), 16);
        int c_b = Integer.parseInt(c.substring(4, 6), 16);
        int brightness = ((c_r * 299) + (c_g * 587) + (c_b * 114)) / 1000;
        return Pair.of(c, brightness > 155);
    }

    private record ImageRecord(String colorValue, Boolean isCloserToWhite, int cardRadius, boolean isFullBorder) {
    }
}
