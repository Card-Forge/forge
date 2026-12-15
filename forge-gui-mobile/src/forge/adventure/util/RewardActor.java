package forge.adventure.util;

import com.badlogic.gdx.Application;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.Texture.TextureFilter;
import com.badlogic.gdx.graphics.g2d.*;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.Group;
import com.badlogic.gdx.scenes.scene2d.InputEvent;
import com.badlogic.gdx.scenes.scene2d.InputListener;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.scenes.scene2d.actions.Actions;
import com.badlogic.gdx.scenes.scene2d.ui.Image;
import com.badlogic.gdx.scenes.scene2d.ui.ScrollPane;
import com.badlogic.gdx.scenes.scene2d.ui.Tooltip;
import com.badlogic.gdx.scenes.scene2d.ui.TooltipManager;
import com.badlogic.gdx.scenes.scene2d.utils.ActorGestureListener;
import com.badlogic.gdx.scenes.scene2d.utils.ClickListener;
import com.badlogic.gdx.scenes.scene2d.utils.DragListener;
import com.badlogic.gdx.scenes.scene2d.utils.TextureRegionDrawable;
import com.badlogic.gdx.utils.Align;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.Scaling;
import com.github.tommyettinger.textra.TextraButton;
import com.github.tommyettinger.textra.TextraLabel;
import com.github.tommyettinger.textra.TypingLabel;

import forge.Forge;
import forge.ImageKeys;
import forge.adventure.data.ItemData;
import forge.adventure.player.AdventurePlayer;
import forge.adventure.scene.RewardScene;
import forge.adventure.scene.Scene;
import forge.adventure.scene.UIScene;
import forge.adventure.scene.ViewRewardsScene;
import forge.assets.FImageComplex;
import forge.assets.FSkin;
import forge.assets.FSkinImage;
import forge.assets.ImageCache;
import forge.card.CardImageRenderer;
import forge.card.CardRenderer;
import forge.card.CardSplitType;
import forge.deck.DeckFormat;
import forge.deck.DeckProxy;
import forge.game.GameType;
import forge.game.card.CardView;
import forge.gui.FThreads;
import forge.gui.GuiBase;
import forge.item.PaperCard;
import forge.item.SealedProduct;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.sound.SoundEffectType;
import forge.sound.SoundSystem;
import forge.util.MyRandom;
import forge.util.CardTranslation;
import forge.util.ImageFetcher;
import forge.util.ImageUtil;
import forge.util.ShaderUtil;
import org.apache.commons.lang3.StringUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Scanner;

import static forge.localinstance.properties.ForgeConstants.IMAGE_LIST_QUEST_BOOSTERS_FILE;

/**
 * Render the rewards as a card on the reward scene.
 */
public class RewardActor extends Actor implements Disposable, ImageFetcher.Callback {
    ImageToolTip tooltip;
    Reward reward;
    public TextraButton autoSell;
    public TypingLabel ownedLabel;

    final int preview_w = 488; //Width and height for generated images.
    final int preview_h = 680;

    TextureRegion backTexture;
    Texture image, T, Tnotext, Talt, Taltnotext;
    Texture generatedTooltip = null; //Storage for a generated tooltip. To dispose of on exit.
    boolean needsToBeDisposed;
    float flipProcess = 0;
    boolean clicked = false;
    boolean sold = false;
    boolean flipOnClick;
    private boolean hover, hasbackface;
    boolean loaded = true;
    boolean alternate = false;
    boolean isRewardShop, showOverlay, canAutoSell;
    private String priceTag = "";
    TextraLabel overlayLabel;
    int artIndex = 1;
    String imageKey = "";
    RewardImage toolTipImage;
    //Every FrameBuffer this actor rendered into. Assets hands out a new buffer on each call, and disposing only the color
    //texture of one leaves its FBO behind, so the buffers are kept here and disposed with the actor.
    private final Array<FrameBuffer> ownedBuffers = new Array<>(false, 4);
    RewardImage alternateToolTipImage;
    String description = "";
    private boolean shouldDisplayText = false;
    private boolean isDragging = false;
    private boolean isNew = false;
    private boolean isAndroidorHasGamepad() {
        return GuiBase.isAndroid() || Forge.hasGamepad();
    }
    private int foilIndex;
    private boolean boosterTriggered = false;
    private boolean isUpdating = false;

    // booster-images.txt is read once instead of once per pack reward (a pack shop can show many).
    private static volatile List<String> boosterImageList;

    private static List<String> getBoosterImageList() {
        List<String> list = boosterImageList;
        if (list == null) {
            list = new ArrayList<>();
            try (Scanner scanner = new Scanner(new File(IMAGE_LIST_QUEST_BOOSTERS_FILE))) {
                while (scanner.hasNextLine()) {
                    String line = scanner.nextLine();
                    if (!line.isBlank())
                        list.add(line);
                }
            } catch (Exception ignored) {}
            boosterImageList = list;
        }
        return list;
    }

    // Path of a booster image that was queued on the asset manager and is not decoded yet, see act().
    private String pendingPackImagePath;
    private PaperCard deckCover;
    private boolean deckCoverPending;
    private float deckCoverRetry;

    @Override
    public void dispose() {
        if (needsToBeDisposed) {
            needsToBeDisposed = false;
            Forge.safeDispose(generatedTooltip);
        }
        Forge.safeDispose(T, Talt, Tnotext, Taltnotext);
        // 'image' is either a texture of the AssetManager, which it disposes itself, or the color texture of one of these buffers
        for (FrameBuffer buffer : ownedBuffers) {
            Forge.safeDispose(buffer);
        }
        ownedBuffers.clear();
    }

    private FrameBuffer obtainBuffer(int w, int h, boolean isCard) {
        FrameBuffer buffer = Forge.getAssets().getItemFrameBuffer(w, h, isCard);
        if (buffer != null && !ownedBuffers.contains(buffer, true)) {
            ownedBuffers.add(buffer);
        }
        return buffer;
    }

    /** Disposes the buffer that texture is the color texture of. A texture of no buffer of ours is only disposed if asked to. */
    private void releaseBuffer(Texture texture, boolean disposeIfNotOwned) {
        if (texture == null) {
            return;
        }
        for (int i = ownedBuffers.size - 1; i >= 0; i--) {
            FrameBuffer buffer = ownedBuffers.get(i);
            if (buffer.getColorBufferTexture() == texture) {
                ownedBuffers.removeIndex(i);
                Forge.safeDispose(buffer);
                return;
            }
        }
        if (disposeIfNotOwned) {
            texture.dispose();
        }
    }

    @Override
    public boolean remove() {
        if (ownedLabel != null) {
            ownedLabel.remove();
        }

        return super.remove();
    }

    public Reward getReward() {
        return reward;
    }

    public Texture getImage() {
        return getImage(false);
    }
    public Texture getImage(boolean raw) {
        if (raw)
            return image;
        if (Reward.Type.CardPack.equals(reward.type)) {
            if (pendingPackImagePath != null)
                return image; //still loading asynchronously, don't force a blocking decode
            Texture cached = ImageCache.getInstance().getImage(imageKey, false, true);
            return cached == null ? image : cached;
        }
        return image;
    }

    @Override
    public void onImageFetched() {
        ImageCache.getInstance().clear();

        if (reward.type.equals(Reward.Type.Card)) {
            imageKey = reward.getCard().getImageKey(false);
            PaperCard card = ImageUtil.getPaperCardFromImageKey(imageKey);
            imageKey = card.getCardImageKey();

            if (Forge.enableUIMask.equals("Art")) {
                // Art mode draws the card frame itself, so a finished download only means the art may be
                // available now. Render the frame again on the GL thread (this callback may run on another
                // thread) and only swap it in once it exists, so the tile is never left without a texture.
                final PaperCard artCard = reward.getCard();
                Runnable rerender = () -> {
                    if (artCard == null)
                        return;
                    CardRenderer.clearcardArtCache();
                    // Have the scan resident before rendering. The frame cache is keyed on the art object, so if the art
                    // finished loading between renderPlaceholder's warm-up pass and its real pass, the second pass would
                    // build a new frame inside our buffer and the tile would stay black.
                    try {
                        String artPath = ImageUtil.getImageRelativePath(artCard, "", true, false);
                        File artFile = artPath == null ? null : ImageKeys.getImageFile(artPath);
                        if (artFile != null && artFile.exists()) {
                            String artFilePath = artFile.getPath();
                            if (Forge.getAssets().manager().get(artFilePath, Texture.class, false) == null) {
                                Forge.getAssets().manager().load(artFilePath, Texture.class, ImageCache.textureParameterFor(artFilePath));
                                Forge.getAssets().manager().finishLoadingAsset(artFilePath);
                            }
                            ImageCache.getInstance().updateSynqCount(artFile, 1);
                        }
                    } catch (Exception ignored) {}
                    Texture fresh = renderPlaceholder(artCard, false);
                    if (fresh == null)
                        return;
                    Texture old = T;
                    T = fresh;
                    setCardImage(fresh);
                    loaded = false;
                    // The tooltip still shows the old texture, which is released below
                    if (toolTipImage != null && tooltip != null) {
                        toolTipImage.remove();
                        toolTipImage = new RewardImage(processDrawable(image));
                        tooltip.setActor(new ComplexTooltip(toolTipImage));
                    }
                    if (old != null && old != fresh)
                        releaseBuffer(old, false);
                    Gdx.graphics.requestRendering();
                };
                // Always deferred: this callback runs while ImageFetcher iterates its observers, and rendering the
                // frame can request another fetch that adds to that same set.
                Gdx.app.postRunnable(rerender);
                return;
            }

            if (StringUtils.isBlank(imageKey))
                return;
            File imageFile = ImageKeys.getImageFile(imageKey);

            if (imageFile == null || !imageFile.exists())
                return;

            final String filePath = imageFile.getPath();
            Texture replacement = Forge.getAssets().manager().get(filePath, Texture.class, false);

            // Queue the texture non-blocking if it isn't ready in memory yet
            if (replacement == null) {
                try {
                    if (!Forge.getAssets().manager().isLoaded(filePath, Texture.class)) {
                        if (!Forge.getAssets().manager().contains(filePath)) {
                            Forge.getAssets().manager().load(filePath, Texture.class, ImageCache.textureParameterFor(filePath));
                        }
                    }
                } catch (Exception ignored) {}
                return;
            }

            image = replacement;
            loaded = true;
            if (toolTipImage != null) {
                toolTipImage.remove();
                toolTipImage = new RewardImage(processDrawable(image));
                tooltip.setActor(new ComplexTooltip(toolTipImage));
            }
            ImageCache.getInstance().updateSynqCount(imageFile, 1);
            if (Forge.getCurrentScene() instanceof RewardScene)
                RewardScene.instance().reactivateInputs();
            else if (Forge.getCurrentScene() instanceof UIScene) {
                (Forge.getCurrentScene()).updateInput();
            }
        }

        if (reward.type.equals(Reward.Type.CardPack)) {
            File imageFile = ImageKeys.getImageFile(imageKey);
            if (imageFile == null || !imageFile.exists()) return;

            final String filePath = imageFile.getPath();
            Texture t = Forge.getAssets().manager().get(filePath, Texture.class, false);

            if (t == null) {
                Sprite backSprite = Config.instance().getItemSprite("CardBack");
                Sprite fallbackItem = Config.instance().getItemSprite("Deck");

                if (!Gdx.app.getType().equals(Application.ApplicationType.HeadlessDesktop) && !FThreads.isGuiThread()) {
                    Gdx.app.postRunnable(() -> {
                        setItemTooltips(fallbackItem, backSprite, true);
                        processSprite(backSprite, fallbackItem, Controls.newTextraLabel("[%200]" + reward.getDeck().getComment() + " Booster"), 0, -10, true);
                    });
                } else {
                    setItemTooltips(fallbackItem, backSprite, true);
                    processSprite(backSprite, fallbackItem, Controls.newTextraLabel("[%200]" + reward.getDeck().getComment() + " Booster"), 0, -10, true);
                }
                return;
            }

            applyPackTexture(t);
        }
        Gdx.graphics.requestRendering();
    }

    /** Shows a decoded booster texture on this pack reward and rebuilds its tooltip. */
    private void applyPackTexture(Texture t) {
        image = t;
        loaded = true;

        Sprite backSprite = Config.instance().getItemSprite("CardBack");
        Sprite item = new Sprite(new TextureRegion(t));

        if (!Gdx.app.getType().equals(Application.ApplicationType.HeadlessDesktop) && !FThreads.isGuiThread()) {
            Gdx.app.postRunnable(() -> setItemTooltips(item, backSprite, true));
        } else {
            setItemTooltips(item, backSprite, true);
        }
    }

    public void setAutoSell(boolean sell) {
        if (!canAutoSell)
            return;
        if (autoSell == null)
            return;
        if (reward == null)
            return;
        if (!Reward.Type.Card.equals(reward.type))
            return;
        if (reward.isNoSell)
            return;
        if (flipProcess < 1)
            return;
        if ((!reward.isAutoSell && sell) || (reward.isAutoSell && !sell)) {
            updateAutoSell();
        }
    }

    private void updateAutoSell() {
        reward.setAutoSell(!reward.isAutoSell());
        autoSell.setText(reward.isAutoSell() ? "[%85][+Sell]" + priceTag : "[%85][GRAY] " + priceTag);
        autoSell.getColor().a = reward.isAutoSell() ? 1f : 0.7f;

        calcAutoSellWidth();
    }

    private void calcAutoSellWidth() {
        float btnHeight = autoSell.getTextraLabel().layout.getHeight() * 1.8f;
        float width = btnHeight - 2f;
        if (FModel.getPreferences().getPrefBoolean(FPref.ADV_DISPLAY_PRICE_IN_REWARD_SCREEN)) {
            width = Math.max(autoSell.getTextraLabel().layout.getWidth() + 6f, width);
        }
        autoSell.setSize(width, btnHeight);
    }

    public RewardActor(Reward reward, boolean flippable, RewardScene.Type type, boolean showOverlay) {
        this.flipOnClick = flippable;
        this.reward = reward;
        this.isRewardShop = RewardScene.Type.Shop.equals(type);
        this.canAutoSell = (RewardScene.Type.EventReward.equals(type) || RewardScene.Type.Loot.equals(type) || RewardScene.Type.QuestReward.equals(type));
        this.showOverlay = showOverlay;


        if (backTexture == null) {
            backTexture = FSkin.getSleeves().get(0);
        }
        switch (reward.type) {
            case Card: {
                foilIndex = reward.getCard().isFoil() ? MyRandom.getRandom().nextInt(50) + 1 : 0;
                if (!reward.isNoSell) {
                    int sellPrice = AdventurePlayer.current().cardSellPrice(reward.getCard());
                    priceTag = FModel.getPreferences().getPrefBoolean(FPref.ADV_DISPLAY_PRICE_IN_REWARD_SCREEN) && sellPrice > 0 ? String.valueOf(sellPrice) : "";
                    autoSell = Controls.newTextButton("[%85][GRAY] " + priceTag);
                    autoSell.getColor().a = 0.7f; // semi-transparent by default
                    autoSell.addListener(new InputListener() {
                        @Override
                        public void enter(InputEvent event, float x, float y, int pointer, Actor fromActor) {
                            if (!reward.isAutoSell()) autoSell.getColor().a = 1f;
                        }
                        @Override
                        public void exit(InputEvent event, float x, float y, int pointer, Actor toActor) {
                            if (!reward.isAutoSell()) autoSell.getColor().a = 0.7f;
                        }
                    });
                    calcAutoSellWidth();
                    autoSell.addListener(new ClickListener() {
                        public void clicked(InputEvent event, float x, float y) {
                            updateAutoSell();
                        }
                    });
                }
                
                int ownedCount = AdventurePlayer.current().getCollectionCards(true).count(reward.card);
                this.isNew = ownedCount == 0;
                String textContent = this.isNew
                    ? "{WAVE}{STYLE=SHADOW}{COLOR=LIME}[%85]" + Forge.getLocalizer().getMessage("lblNew")
                    : "{COLOR=WHITE}{STYLE=BLACKEN}[%65]" + Forge.getLocalizer().getMessage("lblOwned")  + ": " + ownedCount;
                ownedLabel = Controls.newTypingLabel(textContent);

                hasbackface = reward.getCard().hasBackFace();

                if (ImageCache.getInstance().imageKeyFileExists(reward.getCard().getImageKey(false)) && !Forge.enableUIMask.equals("Art")) {
                    int count = 0;
                    try {
                        PaperCard card = ImageUtil.getPaperCardFromImageKey(reward.getCard().getImageKey(false));
                        File frontFace = ImageKeys.getImageFile(card.getCardImageKey());
                        if (frontFace != null) {
                            try {
                                Texture front = Forge.getAssets().manager().get(frontFace.getPath(), Texture.class, false);
                                if (front == null) {
                                    Forge.getAssets().manager().load(frontFace.getPath(), Texture.class, ImageCache.textureParameterFor(frontFace.getPath()));
                                    Forge.getAssets().manager().finishLoadingAsset(frontFace.getPath());
                                    front = Forge.getAssets().manager().get(frontFace.getPath(), Texture.class, false);
                                }
                                if (front != null) {
                                    count += 1;
                                    setCardImage(front);
                                } else {
                                    loaded = false;
                                }
                            } catch (Exception e) {
                                System.err.println("Failed to load image: " + frontFace.getPath());
                                loaded = false;
                            }
                        } else {
                            loaded = false;
                        }
                        ImageCache.getInstance().updateSynqCount(frontFace, count);
                    } catch (Exception e) {
                        System.err.println("Failed to load image: " + reward.getCard());
                        loaded = false;
                    }
                } else {
                    String imagePath = ImageUtil.getImageRelativePath(reward.getCard(), "", true, false);
                    File lookup = ImageKeys.hasSetLookup(imagePath) ? ImageKeys.setLookUpFile(imagePath, imagePath + "border") : null;
                    int count = 0;
                    if (lookup != null && !Forge.enableUIMask.equals("Art")) {
                        try {
                            Texture replacement = Forge.getAssets().manager().get(lookup.getPath(), Texture.class, false);
                            if (replacement == null) {
                                Forge.getAssets().manager().load(lookup.getPath(), Texture.class, ImageCache.textureParameterFor(lookup.getPath()));
                                Forge.getAssets().manager().finishLoadingAsset(lookup.getPath());
                                replacement = Forge.getAssets().manager().get(lookup.getPath(), Texture.class, false);
                            }
                            if (replacement != null) {
                                count += 1;
                                setCardImage(replacement);
                            } else {
                                loaded = false;
                            }
                            ImageCache.getInstance().updateSynqCount(lookup, count);
                        } catch (Exception e) {
                            System.err.println("Failed to load image: " + lookup.getPath());
                            loaded = false;
                        }
                    } else {
                        //Cannot find an image file, set up a rendered card until (if) a file is downloaded.
                        String imageRelativePath = ImageUtil.getImageRelativePath(reward.getCard(), "", true, false);
                        if (imageRelativePath != null) {
                            File file = ImageKeys.getImageFile(imagePath);
                            try {
                                if (file != null) {
                                    Texture check = Forge.getAssets().manager().get(file.getPath(), Texture.class, false);
                                    if (check == null) {
                                        Forge.getAssets().manager().load(file.getPath(), Texture.class, ImageCache.textureParameterFor(file.getPath()));
                                        Forge.getAssets().manager().finishLoadingAsset(file.getPath());
                                    }
                                    ImageCache.getInstance().updateSynqCount(file, 1);
                                }
                            } catch (Exception ignored) {}
                        }
                        T = renderPlaceholder(reward.getCard(), false); //Now we can render the card.
                        setCardImage(T);
                        loaded = false;
                        if (!ImageCache.getInstance().imageKeyFileExists(reward.getCard().getImageKey(false)))
                            GuiBase.getInterface().getImageFetcher().fetchImage(reward.getCard().getImageKey(false), this);
                    }
                }

                //preload card back for performance
                if (hasbackface) {
                    generateBackFace(reward, getRenderedBackface(reward));

                    String altKey = reward.getCard().getImageKey(true);

                    if (ImageCache.getInstance().imageKeyFileExists(altKey)) {
                        updateBackFace(altKey);
                    } else {
                        GuiBase.getInterface().getImageFetcher().fetchImage(altKey, () -> {
                            System.out.println("Backface fetched: " + altKey);
                            updateBackFace(altKey);
                        });
                    }
                }
                break;
            }
            case Item: {
                Sprite backSprite = Config.instance().getItemSprite("CardBack");
                if (reward.getItem() == null) {
                    needsToBeDisposed = true;
                    processSprite(backSprite, null, null, 0, 0, false);
                    break;
                }
                Sprite item = reward.getItem().sprite();
                setItemTooltips(item, backSprite, false);
                boolean isQuestItemLoot = RewardScene.Type.Loot.equals(type) && reward.getItem().questItem;
                processSprite(backSprite, item, isQuestItemLoot ? Controls.newTextraLabel("[%200]" + reward.getItem().getDisplayName()) : null, 0, isQuestItemLoot ? -10 : 0, false);
                needsToBeDisposed = true;
                break;
            }
            case CardPack: {
                Sprite backSprite = Config.instance().getItemSprite("CardBack");
                if (reward.getDeck() == null) {
                    needsToBeDisposed = true;
                    processSprite(backSprite, null, null, 0, 0, false);
                    break;
                }
                if (isDeckReward()) {
                    List<PaperCard> commanders = reward.getDeck().getCommanders();
                    deckCover = commanders.isEmpty()
                            ? new DeckProxy(reward.getDeck(), "Constructed", GameType.Constructed, null).getHighestCMCCard()
                            : commanders.get(0);
                    renderDeckReward();
                    needsToBeDisposed = true;
                    break;
                }
                boolean isBooster = false;
                imageKey = "";
                String editionCode = "";
                try {
                    editionCode = reward.getDeck().getComment();

                    artIndex = 1;
                    if (SealedProduct.specialSets.contains(editionCode) || editionCode.equals("?")) {
                        imageKey = "b:" + reward.getDeck().getName().substring(0, reward.getDeck().getName().indexOf("Booster Pack") - 1);
                        artIndex = 0;

                    } else {
                        // Collect all available booster image URLs for this edition
                        List<String> available = new ArrayList<>();
                        for (String line : getBoosterImageList()) {
                            String filename = line.substring(line.lastIndexOf('/') + 1);
                            if (filename.startsWith(editionCode + "_") || filename.startsWith(editionCode + ".")) {
                                available.add(line);
                            }
                        }

                        if (!available.isEmpty()) {
                            String chosen = available.get(MyRandom.getRandom().nextInt(available.size()));
                            String chosenFile = chosen.substring(chosen.lastIndexOf('/') + 1);
                            String name = chosenFile.substring(0, chosenFile.lastIndexOf('.'));
                            imageKey = ImageKeys.BOOSTER_PREFIX + name + chosenFile.substring(chosenFile.lastIndexOf('.'));
                        } else {
                            imageKey = ImageKeys.BOOSTER_PREFIX + editionCode;
                        }
                    }
                } catch (Exception e) {
                    //Comment did not contain the edition code, this is not a basic booster pack
                }

                Sprite item;
                boolean found = !imageKey.isEmpty();
                if(found) {
                    isBooster = true;
                    // Don't decode the booster image here: that blocks the render thread once per pack when a
                    // shop opens. Queue it on the asset manager like card images and swap it in from act().
                    Texture t = null;
                    File packFile = ImageKeys.getImageFile(imageKey);
                    if (packFile != null && packFile.exists()) {
                        final String packPath = packFile.getPath();
                        t = Forge.getAssets().manager().get(packPath, Texture.class, false);
                        if (t == null) {
                            try {
                                if (!Forge.getAssets().manager().contains(packPath))
                                    Forge.getAssets().manager().load(packPath, Texture.class, ImageCache.textureParameterFor(packPath));
                                pendingPackImagePath = packPath;
                            } catch (Exception ignored) {}
                        }
                    }
                    if (t != null) {
                        item = new Sprite(new TextureRegion(t));
                        applyPackTexture(t);
                    }
                    else {
                        if (pendingPackImagePath == null)
                            GuiBase.getInterface().getImageFetcher().fetchImage(imageKey, this);
                        item = Config.instance().getItemSprite("Deck");
                        setItemTooltips(item, backSprite, isBooster);
                    }
                } else {
                    item = Config.instance().getItemSprite("Deck");
                    setItemTooltips(item, backSprite, isBooster);
                }
                processSprite(backSprite, item, isBooster
                    ? Controls.newTextraLabel("[%200]" + editionCode + " Booster")
                    : Controls.newTextraLabel("[%200]Event Reward Pack"), 0, -10, isBooster);
                needsToBeDisposed = true;
                break;
            }
            case Life:
            case Shards:
            case Gold: {
                Sprite backSprite = Config.instance().getItemSprite("CardBack");
                Sprite item = Config.instance().getItemSprite(reward.type.toString());
                setItemTooltips(item, backSprite, false);
                processSprite(backSprite, item, isRewardShop ? null :
                        Controls.newTextraLabel("[%200]" + reward.getCount() + " " + reward.type), 0, isRewardShop ? 0 : -10, false);
                needsToBeDisposed = true;
                break;
            }
        }
        ClickListener clickListener = new ClickListener() {
            @Override
            public void clicked(InputEvent event, float x, float y) {
                processListenerEvent(ListenerEventType.CLICKED, event.getStageX(), event.getStageY());
            }

            @Override
            public void enter(InputEvent event, float x, float y, int pointer, Actor fromActor) {
                processListenerEvent(ListenerEventType.ENTER, event.getStageX(), event.getStageY());
            }

            @Override
            public void exit(InputEvent event, float x, float y, int pointer, Actor fromActor) {
                processListenerEvent(ListenerEventType.EXIT, event.getStageX(), event.getStageY());
            }

            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, int button) {
                processListenerEvent(ListenerEventType.TOUCH_DOWN, event.getStageX(), event.getStageY());
                return super.touchDown(event, x, y, pointer, button);
            }

            @Override
            public void touchUp(InputEvent event, float x, float y, int pointer, int button) {
                processListenerEvent(ListenerEventType.TOUCH_UP, event.getStageX(), event.getStageY());
                super.touchUp(event, x, y, pointer, button);
            }
        };
        addListener(clickListener);
        if (isAndroidorHasGamepad()) {
            // Mobile: restore longPress and process as click event
            ActorGestureListener gestureListener = new ActorGestureListener() {
                @Override
                public boolean longPress(Actor actor, float x, float y) {
                    processListenerEvent(ListenerEventType.LONG_PRESS, x, y);
                    return true;
                }

                @Override
                public void fling(InputEvent event, float velocityX, float velocityY, int button) {
                    if (Math.abs(velocityX) > 30f && Math.abs(velocityX) >= Math.abs(velocityY))
                        super.fling(event, velocityX, velocityY, button);
                }
            };
            gestureListener.getGestureDetector().setLongPressSeconds(0.5f);
            addListener(gestureListener);
        } else {
            // Desktop: vertical drag while hovering toggles Oracle text in the tooltip.
            if (Reward.Type.Card.equals(reward.type)) {
                addListener(new DragListener() {
                    private float startY;

                    @Override
                    public void dragStart(InputEvent event, float x, float y, int pointer) {
                        startY = y;
                    }

                    @Override
                    public void drag(InputEvent event, float x, float y, int pointer) {
                        isDragging = true;
                    }

                    @Override
                    public void dragStop(InputEvent event, float x, float y, int pointer) {
                        if (!frontSideUp() || !hover) {
                            isDragging = false;
                            return;
                        }

                        float deltaY = y - startY;
                        if (Math.abs(deltaY) > 10f) {
                            shouldDisplayText = !shouldDisplayText;
                            switchTooltip();
                        }
                        // Leave isDragging true so the ensuing click is ignored; cleared on next click.
                    }
                });
            }
        }
    }

    enum ListenerEventType {
        CLICKED,
        TOUCH_DOWN,
        TOUCH_UP,
        ENTER,
        EXIT,
        LONG_PRESS

    }
    private void processListenerEvent(ListenerEventType event, float x, float y) {
        switch (event) {
            case LONG_PRESS -> {
                if (!frontSideUp())
                    return;
                try {
                    List<RewardActor> rewards = RewardScene.instance().getGeneratedRewards();
                    int index = rewards.indexOf(this);
                    Forge.switchScene(ViewRewardsScene.getInstance(rewards, index));
                } catch (Exception ignored) {}
            }
            case CLICKED -> {
                if (isDragging) {
                    isDragging = false;
                    return;
                }
                if (isAndroidorHasGamepad()) {
                    if (!frontSideUp() && flipOnClick) {
                        flip();
                        return;
                    }
                    Forge.switchScene(ViewRewardsScene.getInstance(List.of(RewardActor.this), 0));
                } else {
                    if (flipOnClick)
                        flip();
                    if (frontSideUp())
                        alternate = !alternate;
                    switchTooltip();
                }
            }
            case ENTER -> hover = true;
            case EXIT -> {
                //don't exit hover if the pointer is still hovering
                if (Controls.actorContainsVector(this, x, y))
                    return;
                hover = false;
            }
            case TOUCH_DOWN -> {
                if (isAndroidorHasGamepad()) {
                    isDragging = false;
                    hover = true;
                }
            }
            case TOUCH_UP -> {
                if (isAndroidorHasGamepad()) {
                    hover = false;
                }
            }
        }

    }
    private Texture getRenderedBackface(Reward r) {
        if (Talt == null)
            Talt = renderPlaceholder(r.getCard(), true);
        return Talt;
    }

    private void generateBackFace(Reward r, Texture t) {
        generateBackFace(r, t, false);
    }

    private void generateBackFace(Reward r, Texture t, boolean displayFlipped) {
        try {
            alternateToolTipImage = new RewardImage(processDrawable(t, displayFlipped));
        } catch (Exception e) {
            System.err.println("Failed to load alternate image: " + r.getCard());
        }
    }

    private void updateBackFace(String key) {
        PaperCard cardBack = ImageUtil.getPaperCardFromImageKey(key);
        File backFace = ImageKeys.getImageFile(cardBack.getCardAltImageKey());
        if (backFace != null) {
            try {
                Texture back = Forge.getAssets().manager().get(backFace.getPath(), Texture.class, false);
                if (back == null) {
                    Forge.getAssets().manager().load(backFace.getPath(), Texture.class, ImageCache.textureParameterFor(backFace.getPath()));
                    Forge.getAssets().manager().finishLoadingAsset(backFace.getPath());
                    back = Forge.getAssets().manager().get(backFace.getPath(), Texture.class, false);
                }
                if (back != null) {
                    ImageCache.getInstance().updateSynqCount(backFace, 1);
                    generateBackFace(reward, back, reward.getCard().getRules().getSplitType() == CardSplitType.Flip);
                } else {
                    generateBackFace(reward, getRenderedBackface(reward));
                }
            } catch (Exception e) {
                System.err.println("Failed to load image: " + backFace.getPath());
            }
        }
    }

    private RewardImage getTooltipFaceImage(boolean backFace) {
        if (shouldDisplayText) {
            if (backFace) {
                if (Taltnotext == null)
                    Taltnotext = renderPlaceholder(reward.getCard(), true, false);
                boolean flip = reward.getCard().getRules().getSplitType() == CardSplitType.Flip;
                return new RewardImage(processDrawable(Taltnotext, flip));
            }
            if (Tnotext == null)
                Tnotext = renderPlaceholder(reward.getCard(), false, false);
            return new RewardImage(processDrawable(Tnotext));
        }
        return backFace ? alternateToolTipImage : toolTipImage;
    }

    private void switchTooltip() {
        if (!Reward.Type.Card.equals(reward.type))
            return;
        if (!hover)
            return;
        if (reward.getCard().hasBackFace() && alternate) {
            RewardImage altImage = getTooltipFaceImage(true);
            if (altImage == null)
                return;
            tooltip.setActor(new ComplexTooltip(altImage));
        } else {
            RewardImage image = getTooltipFaceImage(false);
            if (image == null)
                return;
            tooltip.setActor(new ComplexTooltip(image));
        }
    }

    private TextureRegionDrawable processDrawable(Texture texture) {
        return processDrawable(texture, false);
    }

    private TextureRegionDrawable processDrawable(Texture texture, boolean displayFlipped) {
        TextureRegion textureRegion = ImageCache.getInstance().croppedBorderImage(texture);
        if (displayFlipped) {
            textureRegion.flip(true, true);
        }
        TextureRegionDrawable drawable = new TextureRegionDrawable(textureRegion);
        float origW = texture.getWidth();
        float origH = texture.getHeight();
        float mod = Forge.extrawide.equals("extrawide") ? 0.85f : 0.9f;
        float boundW = GuiBase.isAndroid() ? Scene.getUIWidth() * mod : Scene.getUIWidth() * 0.7f; // Use smaller size for Desktop
        float boundH = GuiBase.isAndroid() ? Scene.getUIHeight() * mod : Scene.getUIHeight() * 0.7f; // Use smaller size for Desktop
        float newW = origW;
        float newH = origH;
        if (origW > boundW) {
            newW = boundW;
            newH = (newW * origH) / origW;
        }
        if (newH > boundH) {
            newH = boundH;
            newW = (newH * origW) / origH;
        }
        // Undo the stretch of the UI viewport so the card keeps its real ratio on any window/screen size
        float correction = ScreenAspectCorrection.widthCorrection(Scene.getUIWidth(), Scene.getUIHeight(),
                Gdx.graphics.getWidth(), Gdx.graphics.getHeight());
        if (Forge.isLandscapeMode())
            drawable.setMinSize(newW * correction, newH);
        else
            drawable.setMinSize(newW, newH / correction);
        return drawable;
    }

    private void setCardImage(Texture img) {
        if (img == null)
            return;
        image = img;
        if (Forge.isTextureFilteringEnabled()) {
            // ImageCache loads card art without mipmaps. Applying a mipmap
            // min filter to those textures makes OpenGL sample missing mip levels → solid black.
            boolean useMipMaps = false;
            try {
                useMipMaps = img.getTextureData() != null && img.getTextureData().useMipMaps();
            } catch (Exception ignored) {}

            TextureFilter filter = useMipMaps 
                ? Texture.TextureFilter.MipMapLinearLinear
                : Texture.TextureFilter.Linear;
                
            image.setFilter(filter, Texture.TextureFilter.Linear);
        }
        if (toolTipImage == null)
            toolTipImage = new RewardImage(processDrawable(image));
        if (tooltip == null)
            tooltip = new ImageToolTip(new ComplexTooltip(toolTipImage));
        tooltip.setInstant(true);
        addListener(tooltip);
    }

    private Texture renderPlaceholder(PaperCard card, boolean alternate) {
        return renderPlaceholder(card, alternate, true);
    }

    private Texture renderPlaceholder(PaperCard card, boolean alternate, boolean displayArt) {
        if (!Gdx.app.getType().equals(Application.ApplicationType.HeadlessDesktop) && !FThreads.isGuiThread()) {
            return null;
        }

        //CardImageRenderer draws a card's frame into a buffer of its own the first time that card is drawn with these
        //settings, and ending that buffer binds the screen, not ours. Drawn for the first time inside our buffer the card
        //would go to the screen and our texture would stay black, so draw it once out of view first to fill that cache.
        //Every face and text mode needs its own pass: the same card without art or on its back side is cached apart.
        Forge.getGraphics().begin(preview_w, preview_h);
        try {
            CardImageRenderer.drawCardImage(Forge.getGraphics(), CardView.getCardForUi(card), alternate, -(preview_w + 20), 0, preview_w, preview_h, CardRenderer.CardStackPosition.Top, Forge.allowCardBG, false, false, true, displayArt, false);
        } finally {
            Forge.getGraphics().end();
        }
        FrameBuffer frameBuffer = obtainBuffer(preview_w, preview_h, true);
        // safety check: escape gracefully if the context is uninitialized
        if (frameBuffer == null) {
            return null;
        }
        Matrix4 m = new Matrix4();
        frameBuffer.begin();
        Gdx.gl.glClearColor(0, 0, 0, 0);
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
        m.setToOrtho2D(0, preview_h, preview_w, -preview_h); //So it renders flipped directly.

        Forge.getGraphics().begin(preview_w, preview_h);
        Forge.getGraphics().setProjectionMatrix(m);
        Forge.getGraphics().startClip();
        CardImageRenderer.drawCardImage(Forge.getGraphics(), CardView.getCardForUi(card), alternate, 0, 0, preview_w, preview_h, CardRenderer.CardStackPosition.Top, Forge.allowCardBG, false, false, true, displayArt, false);
        Forge.getGraphics().endClip();
        Forge.getGraphics().end();
        frameBuffer.end();
        // Rendering ends here. Grab the rendered framebuffer and bind to texture (faster method than initializing new texture)
        Texture result = frameBuffer.getColorBufferTexture();
        result.bind();
        // Generate Mipmaps if Texture Filtering is enabled
        if (Forge.isTextureFilteringEnabled())
            Gdx.gl.glGenerateMipmap(GL20.GL_TEXTURE_2D);
        return result;
    }

    private void processSprite(Sprite sprite, Sprite item, TextraLabel itemText, int modX, int modY, boolean isBooster) {
        if (!Gdx.app.getType().equals(Application.ApplicationType.HeadlessDesktop) && !FThreads.isGuiThread()) {
            return;
        }

        int pw = 192;
        int ph = 256;
        FrameBuffer frameBuffer = obtainBuffer(pw, ph, false);
        if (frameBuffer == null) {
            return;
        }
        Matrix4 matrix = new Matrix4();
        matrix.setToOrtho2D(0, ph, pw, -ph);
        frameBuffer.begin();
        Gdx.gl.glClearColor(0, 0, 0, 0);
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
        Forge.getGraphics().begin(pw, ph);
        Forge.getGraphics().setProjectionMatrix(matrix);
        Forge.getGraphics().startClip();
        Forge.getGraphics().getBatch().setColor(Color.WHITE);
        Forge.getGraphics().getBatch().draw(sprite, 0, 0, pw, ph);
        if (item != null) {
            if (!isBooster) {
                float iw = item.getWidth() * 4;
                float ih = item.getHeight() * 4;
                Forge.getGraphics().getBatch().draw(item, pw / 2f - iw / 2f, (ph / 2f - ih / 2f), iw, ih);
            } else
                Forge.getGraphics().getBatch().draw(item, pw / 4f, ph / 4f, pw / 2f, ph / 2f);
        }
        if (itemText != null) {
            // Keeps wrapped text inside the card back's ornamented border
            float inset = pw / 8f;
            itemText.setWrap(true);
            itemText.setAlignment(1);
            itemText.setWidth(pw - inset * 2);
            itemText.setHeight(ph);
            itemText.setX(itemText.getX() + inset + (modX * 4));
            itemText.setY(itemText.getY() + (modY * 8));
            itemText.draw(Forge.getGraphics().getBatch(), 1);
        }
        Forge.getGraphics().endClip();
        Forge.getGraphics().end();
        frameBuffer.end();
        releaseBuffer(image, false); //the tile is drawn again, the buffer of the old one is not needed any more
        image = frameBuffer.getColorBufferTexture();
        image.bind();
    }

    private boolean isDeckReward() {
        return reward.getDeck() != null && reward.getDeck().getTags().contains(Reward.DECK_TAG);
    }

    /** Draws a deck reward's tile and hover preview, again once its cover art has loaded. */
    private void renderDeckReward() {
        Sprite back = Config.instance().getItemSprite("CardBack");
        processDeckBox(back);
        if (generatedTooltip != null) {
            releaseBuffer(generatedTooltip, true);
            generatedTooltip = null;
        }
        setItemTooltips(null, back, false);
    }

    /** Draws a deck reward's tile: the deck box on a card back. */
    private void processDeckBox(Sprite back) {
        if (!Gdx.app.getType().equals(Application.ApplicationType.HeadlessDesktop) && !FThreads.isGuiThread()) {
            return;
        }
        FImageComplex art = CardRenderer.getCardArt(deckCover);
        // The art may still be downloading, so act() redraws the tile once it arrives
        deckCoverPending = deckCover != null && art == CardImageRenderer.forgeArt;

        int pw = 192;
        int ph = 256;
        FrameBuffer frameBuffer = obtainBuffer(pw, ph, false);
        if (frameBuffer == null) {
            return;
        }
        Matrix4 matrix = new Matrix4();
        matrix.setToOrtho2D(0, ph, pw, -ph);
        frameBuffer.begin();
        Gdx.gl.glClearColor(0, 0, 0, 0);
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
        Forge.getGraphics().begin(pw, ph);
        Forge.getGraphics().setProjectionMatrix(matrix);
        Forge.getGraphics().startClip();
        Batch batch = Forge.getGraphics().getBatch();
        batch.setColor(Color.WHITE);
        batch.draw(back, 0, 0, pw, ph);
        drawDeckBox(batch, art, pw, ph);
        Forge.getGraphics().endClip();
        Forge.getGraphics().end();
        frameBuffer.end();
        releaseBuffer(image, false); //the tile is drawn again, the buffer of the old one is not needed any more
        image = frameBuffer.getColorBufferTexture();
        image.bind();
    }

    /** Draws the deck box with its cover art, colour symbols and name centred on a card back of the given size, laid out for a 192-wide tile. */
    private void drawDeckBox(Batch batch, FImageComplex art, float pw, float ph) {
        float scale = pw / 192;
        // y runs upward here. Box and window proportions match the deck award dialog: a 60x80 box with a 58x46 window 1 below its top
        float boxW = 120 * scale, boxH = boxW * 80 / 60, boxX = (pw - boxW) / 2, boxY = (ph - boxH) / 2;
        if (!deckCoverPending && art.getTextureRegion() != null)
            batch.draw(art.getTextureRegion(), boxX + boxW / 60, boxY + boxH * 33 / 80, boxW * 58 / 60, boxH * 46 / 80);
        batch.draw(FSkinImage.ADV_DECKBOX.getTextureRegion(), boxX, boxY, boxW, boxH);
        // Colour symbols run down the left edge of the window, as in the deck award dialog
        // Textra caps inline sizes well below what the preview needs, so the symbols are scaled with the batch instead
        TextraLabel colors = Controls.newTextraLabel("[%200]" + Controls.colorIdToTypingString(DeckProxy.getColorIdentity(reward.getDeck()), true));
        colors.setAlignment(Align.top);
        colors.setBounds(0, 0, 28, boxH * 46 / 80 / scale);
        Matrix4 transform = batch.getTransformMatrix().cpy();
        batch.setTransformMatrix(transform.cpy().translate(boxX - 12 * scale, boxY + boxH * 33 / 80, 0).scale(scale, scale, 1));
        colors.draw(batch, 1);
        batch.setTransformMatrix(transform);
        // The name fills the box's front panel, the part below the window
        TextraLabel name = Controls.newTextraLabel("[%" + Math.round(160 * scale) + "]" + reward.getDeck().getName().replace("[", "[["));
        float panelInset = boxW / 20;
        name.setWrap(true);
        name.setAlignment(1);
        name.setWidth(boxW - panelInset * 2);
        name.setHeight(ph);
        name.setX(boxX + panelInset);
        name.setY(boxY + boxH * 33 / 160 - ph / 2f);
        name.draw(batch, 1);
    }

    private void setItemTooltips(Sprite icon, Sprite backSprite, boolean isBooster) {
        int align = Align.left;

        if (tooltip != null) {
            removeListener(tooltip);
            hideTooltip(tooltip);
            tooltip = null;
        }
        if (toolTipImage != null) {
            toolTipImage.remove();
            toolTipImage = null;
        }

        if (loaded && Reward.Type.CardPack.equals(reward.getType())) {
            // Let the engine dispose of the old texture pointer handle safely first
            if (generatedTooltip != null) {
                releaseBuffer(generatedTooltip, true);
                generatedTooltip = null;
            }
        }

        if (generatedTooltip == null) {
            // If this method was invoked from a background thread,
            // immediately defer the FrameBuffer compilation onto libGDX's main OpenGL rendering thread
            if (!Gdx.app.getType().equals(Application.ApplicationType.HeadlessDesktop) && !FThreads.isGuiThread()) {
                Gdx.app.postRunnable(() -> setItemTooltips(icon, backSprite, isBooster));
                return;
            }

            FrameBuffer frameBuffer = obtainBuffer(preview_w, preview_h, true);
            // safety check: If the context hasn't fully caught up yet, escape gracefully
            if (frameBuffer == null) {
                return;
            }
            Matrix4 m = new Matrix4();
            GlyphLayout layout = new GlyphLayout();
            ItemData item = getReward().getItem();
            boolean itemExists = item != null;
            frameBuffer.begin();
            Gdx.gl.glClearColor(0, 0, 0, 0);
            Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
            boolean batchStarted = false;
            try {
                m.setToOrtho2D(0, preview_h, preview_w, -preview_h); //So it renders flipped directly.
                Forge.getGraphics().begin(preview_w, preview_h);
                batchStarted = true;
                Forge.getGraphics().setProjectionMatrix(m);
                Forge.getGraphics().startClip();
                Forge.getGraphics().drawImage(backSprite, 0, 0, preview_w, preview_h);
                if (isDeckReward())
                    drawDeckBox(Forge.getGraphics().getBatch(), CardRenderer.getCardArt(deckCover), preview_w, preview_h);
                else if (!isBooster)
                    Forge.getGraphics().drawImage(icon, preview_w / 2f - 75, 160, 160, 160);
                else
                    Forge.getGraphics().drawImage(icon, 74, 100, 345, 480);

                float div = (float) preview_h / preview_w;
                BitmapFont font = Controls.getBitmapFont("default", 4 / div);
                if(reward.getType().equals(Reward.Type.CardPack)) {
                    layout.setText(font, reward.getDeck().getAllCardsInASinglePool(true, true).countAll() +" Cards",
                            Color.WHITE,
                            preview_w - 64,
                            Align.center, true);
                }
                else
                    layout.setText(font, itemExists ? item.getDisplayName() : getReward().type.name(), Color.WHITE, preview_w - 64, Align.center, true);
                Forge.getGraphics().drawText(font, layout, 32, preview_h - 70);
                align = itemExists ? Align.topLeft : Align.top;
                if (itemExists) {
                    description = item.getDescription();
                    layout.reset();
                } else if (isDeckReward()) {
                    description = "";
                } else if (getReward().getDeck() != null) {
                    description = getReward().getDeck().getName().replace("[", "[[");
                } else {
                    description = "Adds " + getReward().getCount() + " " + getReward().type;
                }
                if (itemExists && description.isEmpty() && item.questItem)
                    description = "Quest Item";
                Forge.getGraphics().endClip();
            } catch (Exception e) {
                e.printStackTrace();
            } finally {
                // end the shared batch even when drawing failed, otherwise the next begin() throws
                if (batchStarted) {
                    Forge.getGraphics().end();
                }
                frameBuffer.end();
                generatedTooltip = frameBuffer.getColorBufferTexture();
                generatedTooltip.bind();
                //reset bitmapfont to default
                Controls.getBitmapFont("default");
            }
        }

        // Rendering code ends here.
        if (toolTipImage == null) {
            toolTipImage = new RewardImage(processDrawable(generatedTooltip));
        }

        if (tooltip == null) {
            tooltip = new ImageToolTip(new ComplexTooltip(toolTipImage, align));
            tooltip.setInstant(true);
        }
        addListener(tooltip);
    }

    public boolean frontSideUp() {
        return (flipProcess >= 0.5f) == flipOnClick;
    }

    public boolean isFlipped() {
        return (clicked && flipProcess >= 1);
    }

    private void hideTooltip(ImageToolTip t) {
        if (t == null)
            return;
        RewardTooltipManager.getInstance().hide(t);
        if (t.getContainer() != null)
            t.getContainer().remove();
    }

    public void removeTooltip() {
        hideTooltip(tooltip);
        dispose();
    }

    public void addTooltipTo(Actor actor) {
        if (tooltip != null)
            actor.addListener(tooltip);
    }

    public void clearLabel() {
        if (autoSell != null)
            autoSell.remove();

        if (ownedLabel != null)
            ownedLabel.remove();
    }

    public void flip() {
        // A scheduled flip can arrive after the reward screen has closed and removed this card
        if (clicked || getParent() == null)
            return;
        clicked = true;
        flipProcess = 0;
        SoundSystem.instance.play(SoundEffectType.FlipCard, false);
        if (canAutoSell && autoSell != null) {
            autoSell.setPosition(this.getX(), this.getY());
            getParent().addActor(autoSell);
            autoSell.setVisible(false);
        }

        if (reward.type.equals(Reward.Type.Card) && ownedLabel != null) {
            if (isNew) {
                if (canAutoSell && autoSell != null) {
                    ownedLabel.setPosition(
                        autoSell.getX() + autoSell.getWidth() / 2 - ownedLabel.layout.getWidth() / 2,
                        autoSell.getY() + autoSell.getHeight());
                } else {
                    ownedLabel.setPosition(this.getX(), this.getY() + 5);
                }
            } else {
                ownedLabel.setPosition(this.getX(), this.getY() - ownedLabel.layout.getHeight() / 2);
            }
            
            ownedLabel.setVisible(false);
            getParent().addActor(ownedLabel);
        }
    }

    public void sold() {
        // TODO add new card to be sold???
        if (sold)
            return;
        sold = true;
        getColor().a = 0.5f;
    }

    private static boolean inCollectionLike(PaperCard pc) {
        var coll = AdventurePlayer.current().getCollectionCards(true).toFlatList();
        String name = pc.getName();
        for (PaperCard c : coll) {
            if (c.equals(pc) || c.getName().equals(name))
                return true;
        }
        return false;
    }

    @Override
    public void act(float delta) {
        super.act(delta);
        if (tooltip != null && !hover && tooltip.getContainer() != null && tooltip.getContainer().hasParent())
            hideTooltip(tooltip);
        if (Forge.getAssets() != null && Forge.getAssets().manager() != null) {
            Forge.getAssets().manager().update(16);
            if (deckCoverPending && (deckCoverRetry -= delta) <= 0) {
                deckCoverRetry = 0.5f;
                if (CardRenderer.getCardArt(deckCover) != CardImageRenderer.forgeArt)
                    renderDeckReward();
            }
            if (pendingPackImagePath != null) {
                Texture packTexture = Forge.getAssets().manager().get(pendingPackImagePath, Texture.class, false);
                if (packTexture != null) {
                    pendingPackImagePath = null;
                    applyPackTexture(packTexture);
                    Gdx.graphics.requestRendering();
                }
            }
        }

        if (clicked) {
            if (flipProcess < 1)
                flipProcess += delta * 4;
            else
                flipProcess = 1;

            if (!isAndroidorHasGamepad()) {
                if (tooltip != null && !getListeners().contains(tooltip, true)) {
                    addListener(tooltip);
                }
            }

            if (autoSell != null && !autoSell.isVisible() && flipProcess == 1) {
                autoSell.setVisible(true);

                PaperCard pc = reward.getCard();

                if (pc != null) {
                    DeckFormat deckFormat = AdventurePlayer.current().isCommanderMode() 
                        ? DeckFormat.named(DeckFormat.ADVENTURE_COMMANDER)
                        : DeckFormat.named(DeckFormat.ADVENTURE);
                    int maxCopies = deckFormat.getMaxCardCopies(pc);
                    boolean autoSellVariantCommanderMode = FModel.getPreferences().getPrefBoolean(FPref.ADV_COMMANDER_AUTOSELL_VARIANT);
                    boolean isPresentAutoSell = AdventurePlayer.current().getAutoSellCards().contains(pc);

                    if (isPresentAutoSell) {
                        setAutoSell(true);
                    } else if (deckFormat.hasCommander() && autoSellVariantCommanderMode) {
                        setAutoSell(maxCopies == 1 && inCollectionLike(pc));
                    } else {
                        int ownedCount = AdventurePlayer.current().getCollectionCards(true).count(pc);

                        setAutoSell(ownedCount >= maxCopies);
                    }
                }
            }

            if (ownedLabel != null && !ownedLabel.isVisible() && flipProcess == 1) {
                ownedLabel.setVisible(true);
            }
        }
    }

    @Override
    public void draw(Batch batch, float parentAlpha) {
        matrixCpy.set(batch.getTransformMatrix());
        applyTransform(batch, computeTransform(matrixCpy));

        oldProjectionTransform.set(batch.getProjectionMatrix());
        applyProjectionMatrix(batch);

        if (hover | hasKeyboardFocus())
            batch.setColor(0.5f, 0.5f, 0.5f, 1);

        if (!frontSideUp()) {
            if (flipOnClick) {
                batch.draw(backTexture, -getWidth() / 2, -getHeight() / 2, getWidth(), getHeight());
            } else {
                batch.draw(backTexture, getWidth() / 2, -getHeight() / 2, -getWidth(), getHeight());
            }
        } else {
            drawFrontSide(batch);
        }

        batch.setColor(1, 1, 1, 1);
        resetTransform(batch);
        batch.setProjectionMatrix(oldProjectionTransform);

        if (showOverlay && Config.instance().getSettingData().showShopOverlay && reward.getType() != Reward.Type.CardPack) {
            if (overlayLabel == null) {
                setOverlayLabel();
            }
            if (overlayLabel != null) {
                overlayLabel.draw(batch, parentAlpha);
            }
        }
    }

    private void setOverlayLabel() {
        String display = "";
        int alignment = Align.top;
        String labelStyle = "background";
        if (reward == null)
            return;
        Reward.Type rewardType = reward.getType();
        switch (rewardType) {
            case Card:
                display = reward.getCard() != null ? CardTranslation.getTranslatedName(reward.getCard().getDisplayName()) : "";
                //alignment = Align.topLeft;
                labelStyle = "dialog";
                break;
            case Life:
            case Gold:
            case Shards:
                display = reward.type.toString();
                break;
            case Item:
                display = reward.getItem() != null ? reward.getItem().getDisplayName() : "";
                break;
            case CardPack:
                display = reward.getDeck() != null ? "Card Pack (" + reward.getDeck().getComment() + ")" : "";
                break;
            default:
                break;
        }
        overlayLabel = Controls.newRewardLabel("[%98]" + display);
        overlayLabel.setWidth(this.getWidth());
        overlayLabel.setWrap(true);
        overlayLabel.setAlignment(alignment);
        overlayLabel.style = Controls.getLabelStyle(labelStyle);
        //compute layout
        overlayLabel.layout();
        //get the layout values and apply
        overlayLabel.setHeight(overlayLabel.layout.getHeight());
        overlayLabel.setPosition(this.getX(), (this.getY(Align.top) - overlayLabel.layout.getHeight()));
    }

    private void drawFrontSide(Batch batch) {
        float width;
        float x;
        if (flipOnClick) {
            width = -getWidth();
            x = -getWidth() / 2 + getWidth();
        } else {
            width = getWidth();
            x = -getWidth() / 2;
        }

        // Deffered Rerenders
        if (reward != null && !isUpdating) {
            if (Reward.Type.CardPack.equals(reward.type) && imageKey != null && !imageKey.isEmpty()) {
                File targetFile = ImageKeys.getImageFile(imageKey);
                if (targetFile != null) {
                    final String path = targetFile.getPath();

                    if (!boosterTriggered) {
                        boosterTriggered = true;
                        ImageCache.getInstance().getImage(imageKey, false, true);

                        if (!Forge.getAssets().manager().isLoaded(path, Texture.class)) {
                            isUpdating = true;
                            Gdx.app.postRunnable(() -> {
                                onImageFetched();
                                isUpdating = false;
                            });
                        }
                    }

                    if (Forge.getAssets().manager().isLoaded(path, Texture.class)) {
                        Texture realBoosterTexture = Forge.getAssets().manager().get(path, Texture.class, false);
                        if (realBoosterTexture != null && (image == null || image.getWidth() == 192)) {
                            isUpdating = true;
                            Gdx.app.postRunnable(() -> {
                                onImageFetched();
                                isUpdating = false;
                            });
                        }
                    }
                }
            } else if (Reward.Type.Card.equals(reward.type) && reward.getCard() != null && !Forge.enableUIMask.equals("Art")) {
                // In Art mode the tile stays the rendered card frame, so never swap in the downloaded scan
                String imgKey = reward.getCard().getCardImageKey();
                if (imgKey != null && !imgKey.isEmpty()) {
                    File targetFile = ImageKeys.getImageFile(imgKey);

                    // If card art lands on disk, defer the template swap safely
                    if (targetFile != null && Forge.getAssets().manager().isLoaded(targetFile.getPath(), Texture.class)) {
                        Texture realCardTexture = Forge.getAssets().manager().get(targetFile.getPath(), Texture.class, false);
                        if (realCardTexture != null && image != realCardTexture) {
                            isUpdating = true;
                            Gdx.app.postRunnable(() -> {
                                onImageFetched();
                                isUpdating = false;
                            });
                        }
                    }
                }
            }
        }

        if (Reward.Type.Card.equals(reward.getType())) {
            boolean isFoil = reward.getCard() != null && reward.getCard().isFoil();
            if (!loaded || image == null) {
                // If the placeholder texture 'T' isn't ready,
                // defer its generation to the next frame via postRunnable!
                // This ensures it never injects a nested begin() call inside an active draw loop pass.
                if (T == null) {
                    if (!isUpdating) {
                        isUpdating = true;
                        Gdx.app.postRunnable(() -> {
                            T = renderPlaceholder(reward.getCard(), false);
                            isUpdating = false;
                        });
                    }
                    return; // Skip drawing this frame, will draw perfectly on the next tick
                }
                drawCard(batch, T, x, width, false);
            } else {
                drawCard(batch, image, x, width, isFoil);
            }
        } else if (image != null) {
            batch.draw(image, x, -getHeight() / 2, width, getHeight());
        }
    }

    private void drawCard(Batch batch, Texture image, float x, float width, boolean isFoil) {
        if (image != null) {
            Color batchColor = batch.getColor();
            float radius = Forge.enableUIMask.equals("Full") && !shouldDisplayText && loaded ? (float) (image.getHeight() / image.getWidth()) * 20 : 0f;
            batch.end();
            if (hover | hasKeyboardFocus())
                batch.setColor(0.5f, 0.5f, 0.5f, 1);
            boolean shouldApplyHolo = isFoil && !shouldDisplayText && loaded;
            ShaderProgram shaderProgram = shouldApplyHolo ? ShaderUtil.getInstance().getShaderCardRoundedHolo() : ShaderUtil.getInstance().getShaderCardRounded();
            if (shouldApplyHolo) {
                shaderProgram.bind();
                shaderProgram.setUniformf("u_resolution", image.getWidth(), image.getHeight());
                shaderProgram.setUniformf("edge_radius", radius);
                shaderProgram.setUniformf("u_time", 0);
                shaderProgram.setUniformf("u_foilTilt", 0, foilIndex);
                shaderProgram.setUniformf("u_cardPosition", foilIndex, 0);
            } else {
                shaderProgram.bind();
                shaderProgram.setUniformf("u_resolution", image.getWidth(), image.getHeight());
                shaderProgram.setUniformf("edge_radius", radius);
                shaderProgram.setUniformf("u_gray", sold ? 1f : 0f);
            }
            batch.setShader(shaderProgram);
            batch.begin();
            if (Forge.enableUIMask.equals("Crop"))
                batch.draw(ImageCache.getInstance().croppedBorderImage(image), x, -getHeight() / 2, width, getHeight());
            else
                batch.draw(image, x, -getHeight() / 2, width, getHeight());
            //reset
            batch.end();
            batch.setColor(batchColor);
            batch.setShader(null);
            batch.begin();
            if (hasbackface) {
                float scale = getHeight() / 4f;
                batch.draw(FSkinImage.ADV_FLIPICON.getTextureRegion(), getOriginX() - scale / 2f, getOriginY() - scale / 2f, scale, scale);
            }
        }
    }

    private void applyProjectionMatrix(Batch batch) {
        projDirectionVec.set(0, 0, -1);
        projUpVec.set(0, 1, 0);
        projPosVec.set(Scene.getUIWidth() / 2f, Scene.getUIHeight() / 2f, 0);

        float fov = 67;
        float hy = Scene.getUIHeight() / 2f;
        float a = (float) ((hy) / Math.sin(MathUtils.degreesToRadians * (fov / 2f)));
        float height = (float) Math.sqrt((a * a) - (hy * hy));
        projPosVec.z = height * 1f;
        float far = height * 2f;
        float near = height * 0.8f;

        float aspect = (float) Scene.getUIWidth() / (float) Scene.getUIHeight();

        projectionMat.setToProjection(Math.abs(near), Math.abs(far), fov, aspect);
        viewMat.setToLookAt(projPosVec, projPosVec.cpy().add(projDirectionVec), projUpVec);
        Matrix4.mul(projectionMat.val, viewMat.val);

        batch.setProjectionMatrix(projectionMat);
    }

    private final Matrix4 computedTransform = new Matrix4();
    private final Vector3 projDirectionVec = new Vector3(0, 0, -1);
    private final Vector3 projUpVec = new Vector3(0, 1, 0);
    private final Vector3 projPosVec = new Vector3();
    private final Matrix4 projectionMat = new Matrix4();
    private final Matrix4 viewMat = new Matrix4();
    private final Matrix4 matrixCpy = new Matrix4();
    private final Matrix4 oldTransform = new Matrix4();
    private final Matrix4 oldProjectionTransform = new Matrix4();

    protected void applyTransform(Batch batch, Matrix4 transform) {
        oldTransform.set(batch.getTransformMatrix());
        batch.setTransformMatrix(transform);
    }

    /**
     * Restores the batch transform to what it was before {@link #applyTransform(Batch, Matrix4)}. Note this causes the batch to
     * be flushed.
     */
    protected void resetTransform(Batch batch) {
        batch.setTransformMatrix(oldTransform);
    }

    protected Matrix4 computeTransform(Matrix4 worldTransform) {
        float[] val = worldTransform.getValues();
        //val[Matrix4.M32]=0.0002f;
        worldTransform.set(val);
        worldTransform.translate(getX() + getWidth() / 2, getY() + getHeight() / 2, 0);
        if (clicked) {
            worldTransform.rotate(0, 1, 0, 180 * flipProcess);
        }
        computedTransform.set(worldTransform);
        return computedTransform;
    }

    /** Scroll offset of text that overflows its box: it rests at the top, scrolls down, rests at the bottom, then repeats. */
    public static float autoScrollOffset(float elapsed, float overflow, float boxHeight) {
        float scroll = overflow / boxHeight * 3f;
        float t = elapsed % (2.5f + scroll + 1.5f) - 2.5f;
        return MathUtils.clamp(t / scroll, 0f, 1f) * overflow;
    }

    /** Draws a 7x4 pixel down arrow centred on x that rises and falls over time. */
    public static void drawMoreArrow(Batch batch, float x, float y, float px, float elapsed, float alpha) {
        drawMoreArrow(batch, x, y, px, elapsed, alpha, Color.WHITE);
    }

    public static void drawMoreArrow(Batch batch, float x, float y, float px, float elapsed, float alpha, Color tint) {
        float bob = px * (1 - MathUtils.cos(elapsed * MathUtils.PI2 / 1.2f));
        float color = batch.getPackedColor();
        batch.setColor(tint.r, tint.g, tint.b, 0.9f * alpha);
        for (int row = 0; row < 4; row++)
            batch.draw(Forge.getAssets().getWhiteTexture(), x - 3.5f * px + row * px, y + bob + (3 - row) * px, (7 - row * 2) * px, px);
        batch.setPackedColor(color);
    }

    class ComplexTooltip extends Group {
        private TextraLabel cLabel;
        private Image cImage, altcImage, cBackDrop;
        private ScrollPane cPane;
        private float inset, width, x, y, overflow, elapsed;
        private int ARP;

        public ComplexTooltip(Image i) {
            this(i, Align.left);
        }

        public ComplexTooltip(Image i, int align) {
            cImage = i;
            setSize(cImage.getPrefWidth(), cImage.getPrefHeight());
            setPosition(0, 0, Align.center);
            inset = cImage.getPrefWidth() * 0.13f;
            width = cImage.getPrefWidth() - inset * 2;
            x = cImage.getX() + inset;
            y = cImage.getPrefHeight() / 2.3f;
            ARP = Forge.isLandscapeMode() ? 100 : 150;
            String text = reward.type.equals(Reward.Type.CardPack)
                ? "[%" + ARP + "][%?SHADOW]" + description
                : "[%" + ARP + "]" + description.stripTrailing();
            cLabel = Controls.newTextraLabel(text);
            cLabel.setAlignment(align);
            cLabel.setWrap(true);
            cLabel.setWidth(width);
            if (reward.type.equals(Reward.Type.CardPack)) {
                cLabel.setY(y - 30);
                cLabel.setX(x);
                //FIXME: this is needed until the cLabel.style = labelstyle override works for the description text backdrop
                cBackDrop = new Image(Forge.getAssets().getGrayTexture());
                cBackDrop.setBounds(cImage.getX(), 0, getWidth(), getHeight() / 3.5f);
                addActorAt(0, cImage);
                // A deck box already shows its name, so it has no name band
                if (!description.isEmpty()) {
                    addActorAt(1, cBackDrop);
                    addActorAt(2, cLabel);
                }
            } else {
                // the description fills the space between the icon and the corner ornaments of the 48x64 card back
                float top = cImage.getPrefHeight() / 2f;
                float bottom = cImage.getPrefHeight() * 8f / 64f;
                float px = getWidth() / 122f;
                float arrowY = bottom - 3 * px;
                cLabel.layout();
                cLabel.setHeight(cLabel.getPrefHeight());
                // overflowing text leaves room below it for the more-text arrow
                if (cLabel.getHeight() > top - bottom + 2f)
                    bottom += 6 * px;
                cPane = new ScrollPane(cLabel);
                cPane.setSmoothScrolling(false);
                cPane.setBounds(x, bottom, width, top - bottom);
                cPane.layout();
                overflow = cPane.getMaxY();
                addActorAt(0, cImage);
                addActorAt(1, cPane);
                Actor more = new Actor() {
                    @Override
                    public void draw(Batch batch, float parentAlpha) {
                        if (overflow > 2f && cPane.getScrollY() < overflow)
                            drawMoreArrow(batch, getX(), getY(), px, elapsed, parentAlpha);
                    }
                };
                more.setPosition(getWidth() / 2, arrowY);
                addActor(more);
            }
        }

        @Override
        protected void setStage(Stage stage) {
            super.setStage(stage);
            elapsed = 0;
        }

        @Override
        public void act(float delta) {
            super.act(delta);
            if (cPane == null || overflow <= 2f)
                return;
            elapsed += delta;
            cPane.setScrollY(autoScrollOffset(elapsed, overflow, cPane.getHeight()));
            cPane.updateVisualScroll();
        }

        public Image getStoredImage() {
            return cImage;
        }

        public TextraLabel getStoredLabel() {
            return cLabel;
        }

        @Override
        public void draw(Batch batch, float parentAlpha) {
            batch.setColor(1f, 1f, 1f, 1f); // Set color before drawing each actor, per libGDX docs
            super.draw(batch, parentAlpha);
        }
    }

    class ImageToolTip extends Tooltip<ComplexTooltip> {
        public ImageToolTip(ComplexTooltip contents) {
            super(contents, RewardTooltipManager.getInstance());
        }

        public Image getImage() {
            return getActor().getStoredImage();
        }

        @Override
        public void enter(InputEvent event, float x, float y, int pointer, Actor fromActor) {
            if (!frontSideUp())
                return;
            super.enter(event, x, y, pointer, fromActor);
        }
    }

    class RewardImage extends Image {
        public RewardImage(TextureRegionDrawable processDrawable) {
            setDrawable(processDrawable);
            setScaling(Scaling.stretch);
            setAlign(Align.center);
        }

        @Override
        public void draw(Batch batch, float parentAlpha) {
            try {
                if (getDrawable() instanceof TextureRegionDrawable) {
                    TextureRegion tr = ((TextureRegionDrawable) getDrawable()).getRegion();
                    Texture t = tr.getTexture();
                    if (t != null) {
                        float x = tooltip.getActor().getStoredImage().getImageX();
                        float y = tooltip.getActor().getStoredImage().getImageY();
                        float w = tooltip.getActor().getStoredImage().getPrefWidth();
                        float h = tooltip.getActor().getStoredImage().getPrefHeight();
                        float radius = Forge.enableUIMask.equals("Full") && !shouldDisplayText && loaded ? (float) (t.getHeight() / t.getWidth()) * 20 : 0f;
                        batch.end();
                        boolean shouldApplyHolo = reward.getCard() != null && reward.getCard().isFoil() && !shouldDisplayText && loaded;
                        ShaderProgram shaderProgram = shouldApplyHolo ? ShaderUtil.getInstance().getShaderCardRoundedHolo() : ShaderUtil.getInstance().getShaderCardRounded();
                        if (shouldApplyHolo) {
                            shaderProgram.bind();
                            shaderProgram.setUniformf("u_resolution", t.getWidth(), t.getHeight());
                            shaderProgram.setUniformf("edge_radius", radius);
                            shaderProgram.setUniformf("u_time", 0);
                            shaderProgram.setUniformf("u_foilTilt", 0, foilIndex);
                            shaderProgram.setUniformf("u_cardPosition", foilIndex, 0);
                        } else {
                            shaderProgram.bind();
                            shaderProgram.setUniformf("u_resolution", t.getWidth(), t.getHeight());
                            shaderProgram.setUniformf("edge_radius", radius);
                            shaderProgram.setUniformf("u_gray", sold ? 1f : 0f);
                        }
                        batch.setShader(shaderProgram);
                        batch.begin();
                        if (Forge.enableUIMask.equals("Crop"))
                            batch.draw(ImageCache.getInstance().croppedBorderImage(t), x, y, w, h);
                        else
                            batch.draw(t, x, y, w, h);
                        //reset
                        batch.end();
                        batch.setShader(null);
                        batch.begin();
                        return;
                    }
                }
            } catch (Exception e) {
                //e.printStackTrace();
            }
            super.draw(batch, parentAlpha);
        }
    }

    /**
     * Extend and override TooltipManager to avoid the built-in default animations.
     */
    static class RewardTooltipManager extends TooltipManager {
        private static RewardTooltipManager instance;

        public static RewardTooltipManager getInstance() {
            if (instance == null) {
                instance = new RewardTooltipManager();
            }
            return instance;
        }

        @Override
        protected void showAction(Tooltip tooltip) {
            // Overriding showAction for instant tooltip display
        }

        @Override
        protected void hideAction(Tooltip tooltip) {
            tooltip.getContainer().addAction(Actions.sequence(
                    Actions.removeActor() // Remove tooltip without animation
            ));
        }
    }
}
