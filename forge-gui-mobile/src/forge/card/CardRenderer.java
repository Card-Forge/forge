package forge.card;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import forge.ImageKeys;
import forge.util.*;
import org.apache.commons.lang3.StringUtils;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.utils.Align;
import com.google.common.collect.Multiset;

import forge.CachedCardImage;
import forge.Forge;
import forge.Graphics;
import forge.assets.FImage;
import forge.assets.FImageComplex;
import forge.assets.FRotatedImage;
import forge.assets.FSkin;
import forge.assets.FSkinColor;
import forge.assets.FSkinFont;
import forge.assets.FSkinImage;
import forge.assets.FSkinImageInterface;
import forge.assets.FTextureRegionImage;
import forge.assets.ImageCache;
import forge.card.CardZoom.ActivateHandler;
import forge.card.mana.ManaCost;
import forge.game.card.CardView;
import forge.game.card.CardView.CardStateView;
import forge.game.card.CounterType;
import forge.game.keyword.Keyword;
import forge.game.zone.ZoneType;
import forge.gui.card.CardDetailUtil;
import forge.gui.card.CardDetailUtil.DetailColors;
import forge.interfaces.IGameController;
import forge.item.IPaperCard;
import forge.item.InventoryItem;
import forge.localinstance.properties.ForgeConstants.CounterDisplayType;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.localinstance.skin.FSkinProp;
import forge.model.FModel;
import forge.screens.match.MatchController;
import forge.toolbox.FList;
import forge.toolbox.FSelectionBox;

import static forge.assets.FSkin.getDefaultSkinFile;

public class CardRenderer {
    private static final ArrayList<String> listItemPtPieces = new ArrayList<>(8);
    private static final float[] listItemPtWidths = new float[8];
    private static final StringBuilder stringBuilder = new StringBuilder(128);
    private static final String HIDDEN_CARD_KEY = ImageKeys.getTokenKey(ImageKeys.HIDDEN_CARD);
    // Darkens only the top name region; shared colors avoid per-card allocations during rendering.
    private static final Color NAME_OVERLAY_SHADE_TOP = new Color(0f, 0f, 0f, 0.42f);
    private static final Color NAME_OVERLAY_SHADE_BOTTOM = new Color(0f, 0f, 0f, 0f);
    public enum CardStackPosition {
        Top,
        BehindHorz,
        BehindVert
    }

    /** Pref is normalized to 6 hex chars on the write side; this just parses,
     *  falling back to the FPref default if the stored value is malformed. */
    private static Color parseActionableHighlightColor() {
        String s = FModel.getPreferences().getPref(FPref.UI_ACTIONABLE_HIGHLIGHT_COLOR);
        try {
            if (s != null && s.length() == 6) return rgbFromHex(s);
        } catch (NumberFormatException ignored) {}
        return rgbFromHex(FPref.UI_ACTIONABLE_HIGHLIGHT_COLOR.getDefault());
    }

    private static Color rgbFromHex(String s) {
        int r = Integer.parseInt(s.substring(0, 2), 16);
        int g = Integer.parseInt(s.substring(2, 4), 16);
        int b = Integer.parseInt(s.substring(4, 6), 16);
        return FSkinColor.fromRGB(r, g, b);
    }

    /** Outset-only rings so the actionable border on the card edge stays visible underneath. */
    private static void drawAutoTapGlow(Graphics g, float cx, float cy, float cw, float ch) {
        final float outer = Utils.scale(3f);
        final float inner = Utils.scale(1.5f);
        g.drawRect(BORDER_THICKNESS, FSkinColor.alphaColor(Color.YELLOW, 0.30f),
                cx - outer, cy - outer, cw + outer * 2, ch + outer * 2);
        g.drawRect(BORDER_THICKNESS, FSkinColor.alphaColor(Color.YELLOW, 0.55f),
                cx - inner, cy - inner, cw + inner * 2, ch + inner * 2);
    }

    // class that simplifies the callback logic of CachedCardImage
    static class RendererCachedCardImage extends CachedCardImage {
        boolean clearcardArtCache = false;

        public RendererCachedCardImage(CardView card, boolean clearArtCache) {
            super(card);
            this.clearcardArtCache = clearArtCache;
        }

        public RendererCachedCardImage(InventoryItem ii, boolean clearArtCache) {
            super(ii);
            this.clearcardArtCache = clearArtCache;
        }

        public RendererCachedCardImage(String key, boolean clearArtCache) {
            super(key);
            this.clearcardArtCache = clearArtCache;
        }

        @Override
        public void onImageFetched() {
            ImageCache.getInstance().clear();
            if (clearcardArtCache) {
                clearcardArtCache();
            }
        }
    }

    private static float calcSymbolSize(FSkinProp skinProp) {
        if (skinProp == null)
            return 0f;
        FSkinImageInterface image = FSkin.getImages().get(skinProp);
        if (image == null)
            return 0f;
        return image.getNearestHQWidth(2 * (NAME_FONT.getCapHeight() - MANA_COST_PADDING));
    }

    private static final FSkinFont NAME_FONT = FSkinFont.get(16);
    public static final float NAME_BOX_TINT = 0.2f;
    public static final float TEXT_BOX_TINT = 0.1f;
    public static final float PT_BOX_TINT = 0.2f;
    private static final float MANA_COST_PADDING = Utils.scale(3);
    public static final float SET_BOX_MARGIN = Utils.scale(1);
    public static final float MANA_SYMBOL_SIZE = calcSymbolSize(FSkinProp.IMG_MANA_1);
    private static final float NAME_COST_THRESHOLD = Utils.scale(200);
    private static final float BORDER_THICKNESS = Utils.scale(1);
    public static final float PADDING_MULTIPLIER = 0.021f;
    public static final float CROP_MULTIPLIER = 0.96f;
    private static final Color counterBackgroundColor = new Color(0f, 0f, 0f, 0.7f);
    private static final Map<CounterType, Color> counterColorCache = new HashMap<>();
    private static final GlyphLayout glyphLayout = new GlyphLayout();

    private static Color fromDetailColor(DetailColors detailColor) {
        return FSkinColor.fromRGB(detailColor.r, detailColor.g, detailColor.b);
    }

    public static Color getRarityColor(CardRarity rarity) {
        if (rarity == null)// NPE from Rarity weird...
            return Color.CLEAR;
        switch (rarity) {
            case Uncommon:
                return fromDetailColor(DetailColors.UNCOMMON);
            case Rare:
                return fromDetailColor(DetailColors.RARE);
            case MythicRare:
                return fromDetailColor(DetailColors.MYTHIC);
            case Special: //"Timeshifted" or other Special Rarity Cards
                return fromDetailColor(DetailColors.SPECIAL);
            default: //case BasicLand: + case Common:
                return fromDetailColor(DetailColors.COMMON);
        }
    }

    public static boolean isModernFrame(IPaperCard c) {
        if (c == null)
            return false;

        CardEdition ed = FModel.getMagicDb().getEditions().get(c.getEdition());
        if (ed != null) {
            switch (ed.getCode()) {
                case "MED":
                case "ME2":
                case "ME3":
                case "ME4":
                case "TSB":
                    return false;
                default:
                    return ed.isModern();
            }
        }

        return false;
    }

    public static boolean isModernFrame(CardView c) {
        if (c == null)
            return false;

        CardView.CardStateView state = c.getCurrentState();
        CardEdition ed = FModel.getMagicDb().getEditions().get(state.getSetCode());
        if (ed != null) {
            switch (ed.getCode()) {
                case "MED":
                case "ME2":
                case "ME3":
                case "ME4":
                case "TSB":
                    return false;
                default:
                    return ed.isModern();
            }
        }

        return false;
    }

    public static float getCardListItemHeight(boolean compactMode) {
        if (compactMode) {
            return MANA_SYMBOL_SIZE + 2 * FList.PADDING;
        }
        return Math.round(MANA_SYMBOL_SIZE + FSkinFont.get(12).getLineHeight() + 3 * FList.PADDING + 1);
    }

    /** Tags of the prints whose card art needs another crop, listed in blockdata/printtags.txt. */
    private static final String FUTURE_SHIFTED_TAG = "FutureShifted"; // the future-shifted frame of Future Sight
    private static final String CLASSIC_CROP_TAG = "ClassicCrop"; // full art lands, cropped as in the classic module

    /** @param imageKey of a card, such as "c:Tarmogoyf|FUT|1" */
    private static boolean hasPrintTag(String imageKey, String tag) {
        if (imageKey == null || !imageKey.startsWith(ImageKeys.CARD_PREFIX)) {
            return false;
        }
        final String[] parts = imageKey.substring(ImageKeys.CARD_PREFIX.length()).split("\\|");
        if (parts.length < 2) {
            return false;
        }
        final CardEdition edition = FModel.getMagicDb().getEditions().get(parts[1]);
        if (edition == null) {
            return false;
        }
        final List<CardEdition.EditionEntry> entries = edition.getCardInSet(parts[0]);
        int index = 0;
        if (entries.size() > 1 && parts.length > 2) { // several prints of the card in the set: the art index tells which
            try {
                index = Integer.parseInt(parts[2].replaceAll("[^0-9].*", "")) - 1; // the key may end with .jpg
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return index >= 0 && index < entries.size() && edition.hasTag(tag, entries.get(index).collectorNumber());
    }

    public static final float CARD_ART_RATIO = 1.302f;
    public static final float CARD_ART_HEIGHT_PERCENTAGE = 0.43f;

    public static void clearcardArtCache() {
        Forge.getAssets().cardArtCache().clear();
    }

    //extract card art from the given card
    public static FImageComplex getCardArt(IPaperCard pc) {
        return getCardArt(pc, false);
    }

    public static FImageComplex getCardArt(IPaperCard pc, boolean backFace) {
        //missing papercard due to configchanges default to forgeart
        if (pc == null)
            return CardImageRenderer.forgeArt;
        //token?
        if (pc.getRules() == null)
            return getCardArt(pc.getImageKey(backFace), false, false, false, false, false, false, false, false, true, false, false);

        if (pc.getRules().isUnsupported()) {
            return CardImageRenderer.forgeArt;
        }

        CardType type = pc.getRules().getType();
        return getCardArt(pc.getImageKey(backFace), pc.getRules().getSplitType() == CardSplitType.Split,
                type.isPlane() || type.isPhenomenon(), pc.getRules().getOracleText().contains("Aftermath"),
                type.hasSubtype("Saga"), type.hasSubtype("Class") || type.hasSubtype("Case"), type.isDungeon(), CardSplitType.Flip.equals(pc.getRules().getSplitType()),
                type.isPlaneswalker(), isModernFrame(pc), type.isBattle(), type.hasSubtype("Saga") && type.isCreature());
    }

    public static FImageComplex getCardArt(CardView card) {
        CardTypeView type = card.getCurrentState().getType();
        return getCardArt(card.getCurrentState().getImageKey(), card.isSplitCard(), type.isPlane() || type.isPhenomenon(),
                card.getText().contains("Aftermath"), type.hasSubtype("Saga"), type.hasSubtype("Class") || type.hasSubtype("Case"), type.isDungeon(),
                card.isFlipCard(), type.isPlaneswalker(), isModernFrame(card), type.isBattle(),
                type.hasSubtype("Saga") && type.isCreature());
    }

    public static FImageComplex getCardArt(String imageKey, boolean isSplitCard, boolean isHorizontalCard, boolean isAftermathCard, boolean isSaga, boolean isClass, boolean isDungeon, boolean isFlipCard, boolean isPlanesWalker, boolean isModernFrame, boolean isBattle, boolean isSagaCreature) {
        FImageComplex cardArt = Forge.getAssets().cardArtCache().get(imageKey);
        if (cardArt == null) {
            Texture image = new RendererCachedCardImage(imageKey, true).getImage();
            if (image != null) {
                if (image == ImageCache.getInstance().getDefaultImage()) {
                    cardArt = CardImageRenderer.forgeArt;
                } else {
                    float x, y;
                    float w = image.getWidth();
                    float h = image.getHeight();
                    if (hasPrintTag(imageKey, CLASSIC_CROP_TAG)) {
                        x = w * 0.09f;
                        y = h * 0.2f;
                        w -= 2f * x;
                        h -= 3f * y;
                    } else if (isPlanesWalker) {
                        x = w * 0.09f;
                        y = h * 0.11f;
                        w -= 2f * x;
                        h -= 5.71f * y;
                    } else if (isFlipCard) {
                        x = w * 0.09f;
                        y = h * 0.32f;
                        w -= 2f * x;
                        h -= 2.1f * y;
                    } else if (isDungeon) {
                        x = w * 0.09f;
                        y = h * 0.1f;
                        w -= 2f * x;
                        h -= 2.2f * y;
                    } else if (isClass) {
                        x = w * 0.09f;
                        y = h * 0.11f;
                        w -= 1.1f * x + w / 2;
                        h -= 2.45f * y;
                    } else if (isBattle) {
                        x = w * 0.14f;
                        y = h * 0.1f;
                        w -= 0.5f * x + w / 2;
                        h -= 2.35f * y;
                        cardArt = new FRotatedImage(image, Math.round(x), Math.round(y), Math.round(w), Math.round(h), true);
                        Forge.getAssets().cardArtCache().put(imageKey, cardArt);
                        return cardArt;
                    } else if (isSagaCreature) {
                        // the reminder text of these spans the whole card above the art and the type line is higher up
                        // than on other cards, so the art is shorter; it is also narrower to keep the proportions
                        x = w * 0.553f;
                        y = h * 0.205f;
                        w *= 0.314f;
                        h *= 0.545f;
                    } else if (isSaga) {
                        x = (w * 0.1f) + (w * 0.8f / 2);
                        y = h * 0.11f;
                        w -= 1.16f * x;
                        h -= 2.45f * y;
                    } else if (isSplitCard && !isAftermathCard) { //allow rotated image for split cards
                        x = w * 33f / 250f;
                        y = 0; //delay adjusting y and h until drawn
                        w *= 106f / 250f;
                    } else if (isHorizontalCard) { //allow rotated image for horizontal cards
                        float artX = 40f, artY = 40f;
                        float artW = 350f, artH = 156f;
                        float srcW = 430f, srcH = 300f;
                        if (w > h) {
                            x = w * 40f / 430f;
                            y = h * 40f / srcH;
                            w *= artW / srcW;
                            h *= artH / srcH;
                        } else { //rotate art clockwise if its not the correct orientation
                            x = w * artY / srcH;
                            y = h * (srcW - artW - artX) / srcW;
                            w *= artH / srcH;
                            h *= artW / srcW;
                            cardArt = new FRotatedImage(image, Math.round(x), Math.round(y), Math.round(w), Math.round(h), true);
                            Forge.getAssets().cardArtCache().put(imageKey, cardArt);
                            return cardArt;
                        }
                    } else {
                        //adjust smaller crop
                        x = isModernFrame ? w * 0.1f : w * 0.12f;
                        y = isModernFrame ? h * 0.12f : h * 0.11f;
                        w -= isModernFrame ? 2 * x : 2.1f * x;
                        h *= CARD_ART_HEIGHT_PERCENTAGE;
                        float ratioRatio = w / h / CARD_ART_RATIO;
                        if (ratioRatio > 1) { //if too wide, shrink width
                            float dw = w * (ratioRatio - 1);
                            w -= dw;
                            x += dw / 2;
                        } else { //if too tall, shrink height
                            float dh = h * (1 - ratioRatio);
                            h -= dh;
                            y += dh / 2;
                        }
                        if (hasPrintTag(imageKey, FUTURE_SHIFTED_TAG)) {
                            // the mana cost of these runs down the left side of the art: cut that off, and as much
                            // from the height to keep the proportions
                            x += w * 0.12f;
                            y += h * 0.0625f;
                            w *= 0.875f;
                            h *= 0.875f;
                        }
                    }
                    cardArt = new FTextureRegionImage(new TextureRegion(image, Math.round(x), Math.round(y), Math.round(w), Math.round(h)));
                }
                if (!CardImageRenderer.forgeArt.equals(cardArt))
                    Forge.getAssets().cardArtCache().put(imageKey, cardArt);
            }
        }
        //fix display for effect
        if ("".equals(imageKey) && cardArt == null)
            return CardImageRenderer.forgeArt;
        return cardArt;
    }

    public static FImageComplex getAftermathSecondCardArt(final String imageKey) {
        FImageComplex cardArt = Forge.getAssets().cardArtCache().get("Aftermath_second_" + imageKey);
        if (cardArt == null) {
            Texture image = new CachedCardImage(imageKey) {
                @Override
                public void onImageFetched() {
                    ImageCache.getInstance().clear();
                    Forge.getAssets().cardArtCache().remove("Aftermath_second_" + imageKey);
                }
            }.getImage();
            if (image != null) {
                if (image == ImageCache.getInstance().getDefaultImage()) {
                    cardArt = CardImageRenderer.forgeArt;
                } else {
                    float x, y;
                    float w = image.getWidth();
                    float h = image.getHeight();
                    //allow rotated image for split cards
                    x = w * 138f / 250f;
                    y = h * 210f / 370f; //delay adjusting y and h until drawn
                    w *= 68f / 250f;
                    h *= 128f / 370f;

                    cardArt = new FTextureRegionImage(new TextureRegion(image, Math.round(x), Math.round(y), Math.round(w), Math.round(h)));

                }
                if (!CardImageRenderer.forgeArt.equals(cardArt))
                    Forge.getAssets().cardArtCache().put("Aftermath_second_" + imageKey, cardArt);
            }
        }
        return cardArt;
    }

    public static FImageComplex getAlternateCardArt(final String imageKey, boolean isPlanesWalker) {
        stringBuilder.setLength(0);
        String compiledCacheKey = stringBuilder.append("Alternate_").append(imageKey).toString();

        FImageComplex cardArt = Forge.getAssets().cardArtCache().get(compiledCacheKey);
        if (cardArt == null) {
            Texture image = new CachedCardImage(imageKey) {
                @Override
                public void onImageFetched() {
                    ImageCache.getInstance().clear();
                    stringBuilder.setLength(0);
                    String clearKey = stringBuilder.append("Alternate_").append(imageKey).toString();
                    Forge.getAssets().cardArtCache().remove(clearKey);
                }
            }.getImage();
            if (image != null) {
                if (image == ImageCache.getInstance().getDefaultImage()) {
                    cardArt = CardImageRenderer.forgeArt;
                } else {
                    float x, y;
                    float w = image.getWidth();
                    float h = image.getHeight();
                    if (isPlanesWalker) {
                        x = w * 0.09f;
                        y = h * 0.11f;
                        w -= 2f * x;
                        h -= 5.71f * y;
                    } else {
                        x = w * 0.1f;
                        y = h * 0.11f;
                        w -= 2 * x;
                        h *= CARD_ART_HEIGHT_PERCENTAGE;
                        float ratioRatio = w / h / CARD_ART_RATIO;
                        if (ratioRatio > 1) { //if too wide, shrink width
                            float dw = w * (ratioRatio - 1);
                            w -= dw;
                            x += dw / 2;
                        } else { //if too tall, shrink height
                            float dh = h * (1 - ratioRatio);
                            h -= dh;
                            y += dh / 2;
                        }
                    }
                    cardArt = new FTextureRegionImage(new TextureRegion(image, Math.round(x), Math.round(y), Math.round(w), Math.round(h)));
                }
                if (!CardImageRenderer.forgeArt.equals(cardArt))
                    Forge.getAssets().cardArtCache().put("Alternate_" + imageKey, cardArt);
            }
        }
        return cardArt;
    }

    public static FImageComplex getMeldCardParts(final String imageKey, boolean bottom) {
        FImageComplex cardArt;
        if (!bottom) {
            cardArt = Forge.getAssets().cardArtCache().get("Meld_primary_" + imageKey);
        } else {
            cardArt = Forge.getAssets().cardArtCache().get("Meld_secondary_" + imageKey);
        }

        if (cardArt == null) {
            Texture image = new CachedCardImage(imageKey) {
                @Override
                public void onImageFetched() {
                    ImageCache.getInstance().clear();
                    Forge.getAssets().cardArtCache().remove("Meld_primary_" + imageKey);
                    Forge.getAssets().cardArtCache().remove("Meld_secondary_" + imageKey);
                }
            }.getImage();
            if (image != null) {
                if (image == ImageCache.getInstance().getDefaultImage()) {
                    cardArt = CardImageRenderer.forgeArt;
                } else {
                    float x = 0;
                    float w = image.getWidth();
                    float h = image.getHeight() / 2f;
                    float y = bottom ? h : 0;
                    cardArt = new FTextureRegionImage(new TextureRegion(image, Math.round(x), Math.round(y), Math.round(w), Math.round(h)));

                }
                if (!bottom && !CardImageRenderer.forgeArt.equals(cardArt))
                    Forge.getAssets().cardArtCache().put("Meld_primary_" + imageKey, cardArt);
                else if (!CardImageRenderer.forgeArt.equals(cardArt))
                    Forge.getAssets().cardArtCache().put("Meld_secondary_" + imageKey, cardArt);
            }
        }
        return cardArt;
    }

    public static void drawCardListItem(Graphics g, FSkinFont font, FSkinColor foreColor, CardView card, int count, String suffix, float x, float y, float w, float h, boolean compactMode) {
        final CardStateView state = card.getCurrentState();
        if (card.getId() > 0) {
            drawCardListItem(g, font, foreColor, getCardArt(card), card, state.getSetCode(),
                    state.getRarity(), state.getPower(), state.getToughness(),
                    state.getLoyalty(), count, suffix, x, y, w, h, compactMode);
        } else { //if fake card, just draw card name centered
            String name = CardTranslation.getTranslatedName(state.getName());
            if (count > 0) { //preface name with count if applicable
                name = count + " " + name;
            }
            if (suffix != null) {
                name += suffix;
            }
            g.drawText(name, font, foreColor, x, y, w, h, false, Align.center, true);
        }
    }

    public static void drawCardListItem(Graphics g, FSkinFont font, FSkinColor foreColor, IPaperCard pc, int count, String suffix, float x, float y, float w, float h, boolean compactMode) {
        final CardView card = CardView.getCardForUi(pc);
        final CardStateView state = card.getCurrentState();
        drawCardListItem(g, font, foreColor, getCardArt(pc), card, pc.getEdition(),
                pc.getRarity(), state.getPower(), state.getToughness(),
                state.getLoyalty(), count, suffix, x, y, w, h, compactMode);
    }

    public static void drawCardListItem(Graphics g, FSkinFont font, FSkinColor foreColor, FImageComplex cardArt, CardView card, String set, CardRarity rarity, int power, int toughness, String loyalty, int count, String suffix, float x, float y, float w, float h, boolean compactMode) {
        float cardArtHeight = h + 2 * FList.PADDING;
        float cardArtWidth = cardArtHeight * CARD_ART_RATIO;
        CardView.CardStateView cardCurrentState = card.getCurrentState();
        if (cardArt != null) {
            float artX = x - FList.PADDING;
            float artY = y - FList.PADDING;

            if (card.isSplitCard() && !CardRendererUtils.hasAftermath(card)) {
                //draw split art with proper orientation
                float srcY = cardArt.getHeight() * 13f / 354f;
                float srcHeight = cardArt.getHeight() * 150f / 354f;
                float dh = srcHeight * (1 - cardArt.getWidth() / srcHeight / CARD_ART_RATIO);
                srcHeight -= dh;
                srcY += dh / 2;
                g.drawRotatedImage(cardArt.getTexture(), artX, artY, cardArtHeight, cardArtWidth / 2, artX + cardArtWidth / 2, artY + cardArtWidth / 2, cardArt.getRegionX(), (int) srcY, (int) cardArt.getWidth(), (int) srcHeight, -90);
                g.drawRotatedImage(cardArt.getTexture(), artX, artY + cardArtWidth / 2, cardArtHeight, cardArtWidth / 2, artX + cardArtWidth / 2, artY + cardArtWidth / 2, cardArt.getRegionX(), (int) cardArt.getHeight() - (int) (srcY + srcHeight), (int) cardArt.getWidth(), (int) srcHeight, -90);
            } else if (CardRendererUtils.hasAftermath(card)) {
                FImageComplex secondArt = CardRenderer.getAftermathSecondCardArt(cardCurrentState.getImageKey());
                g.drawRotatedImage(cardArt.getTexture(), artX, artY, cardArtWidth, cardArtHeight / 2, artX + cardArtWidth, artY + cardArtHeight / 2, cardArt.getRegionX(), cardArt.getRegionY(), (int) cardArt.getWidth(), (int) cardArt.getHeight() / 2, 0);
                g.drawRotatedImage(secondArt.getTexture(), artX - cardArtHeight / 2, artY + cardArtHeight / 2, cardArtHeight / 2, cardArtWidth, artX, artY + cardArtHeight / 2, secondArt.getRegionX(), secondArt.getRegionY(), (int) secondArt.getWidth(), (int) secondArt.getHeight(), 90);
            } else {
                g.drawImage(cardArt, artX, artY, cardArtWidth, cardArtHeight);
            }
        }

        //render card name and mana cost on first line
        float manaCostWidth = 0;
        ManaCost mainManaCost = cardCurrentState.getManaCost();
        if (!mainManaCost.isNoCost() || (card.isSplitCard() && !card.getLeftSplitState().getManaCost().isNoCost())) {
            if (card.isSplitCard()) {
                //handle rendering both parts of split card
                mainManaCost = card.getLeftSplitState().getManaCost();
                ManaCost otherManaCost = card.getAlternateState().getManaCost();
                manaCostWidth = CardFaceSymbols.getWidth(otherManaCost, MANA_SYMBOL_SIZE) + MANA_COST_PADDING;
                CardFaceSymbols.drawManaCost(g, otherManaCost, x + w - manaCostWidth + MANA_COST_PADDING, y, MANA_SYMBOL_SIZE);
                //draw "//" between two parts of mana cost
                manaCostWidth += font.getBounds("//").width + MANA_COST_PADDING;
                g.drawText("//", font, foreColor, x + w - manaCostWidth + MANA_COST_PADDING, y, w, MANA_SYMBOL_SIZE, false, Align.left, true);
            }
            manaCostWidth += CardFaceSymbols.getWidth(mainManaCost, MANA_SYMBOL_SIZE);
            CardFaceSymbols.drawManaCost(g, mainManaCost, x + w - manaCostWidth, y, MANA_SYMBOL_SIZE);
        }
        else if(cardCurrentState.isAttraction()) {
            //For attractions, draw their lights instead of a mana cost.
            float lightWidth = (6 * MANA_SYMBOL_SIZE) + MANA_COST_PADDING;
            CardFaceSymbols.drawAttractionLights(g, cardCurrentState.getAttractionLights(), x + w - lightWidth, y, MANA_SYMBOL_SIZE, false);
        }

        x += cardArtWidth;
        String name = CardTranslation.getTranslatedName(card.getCurrentState().getName());
        if (count > 0) { //preface name with count if applicable
            name = count + " " + name;
        }
        if (suffix != null) {
            name += suffix;
        }
        g.drawText(name, font, foreColor, x, y, w - manaCostWidth - cardArtWidth - FList.PADDING, MANA_SYMBOL_SIZE, false, Align.left, true);

        if (compactMode) {
            return; //skip second line if rendering in compact mode
        }

        y += MANA_SYMBOL_SIZE + FList.PADDING + SET_BOX_MARGIN;

        //render card type, p/t, and set box on second line
        FSkinFont typeFont = FSkinFont.get(12);
        float availableTypeWidth = w - cardArtWidth;
        float lineHeight = typeFont.getLineHeight();
        if (!StringUtils.isEmpty(set)) {
            float setWidth = getSetWidth(typeFont, set);
            availableTypeWidth -= setWidth;
            drawSetLabel(g, typeFont, set, rarity, x + availableTypeWidth + SET_BOX_MARGIN, y - SET_BOX_MARGIN, setWidth, lineHeight + 2 * SET_BOX_MARGIN);
        }
        String type = CardDetailUtil.formatCardType(card.getCurrentState(), true);
        if (cardCurrentState.isCreature()) { //include P/T or Loyalty at end of type
            if (cardCurrentState.isAugment()) {
                type += " (" + cardCurrentState.getPowerModifier() + " / " + cardCurrentState.getToughnessModifier() + ")";
            } else {
                type += " (" + power + " / " + toughness + ")";
            }
        } else if (cardCurrentState.isPlaneswalker()) {
            type += " (" + loyalty + ")";
        } else if (cardCurrentState.isVehicle()) {
            type += String.format(" [%s / %s]", power, toughness);
        } else if (cardCurrentState.isBattle()) {
            type += " (" + cardCurrentState.getDefense() + ")";
        }
        g.drawText(type, typeFont, foreColor, x, y, availableTypeWidth, lineHeight, false, Align.left, true);
    }

    public static boolean cardListItemTap(List<?> cards, int selectedIndex, ActivateHandler activateHandler, float x, float y, int count, boolean compactMode) {
        if (x <= getCardListItemHeight(compactMode) * CARD_ART_RATIO) {
            CardZoom.show(cards, selectedIndex, activateHandler);
            return true;
        }
        return false;
    }

    public static boolean paperCardListItemTap(List<?> cards, int selectedIndex, ActivateHandler activateHandler, float x, float y, int count, boolean compactMode) {
        float cardArtHeight = getCardListItemHeight(compactMode);
        float cardArtWidth = cardArtHeight * CARD_ART_RATIO;
        if (x <= cardArtWidth && y <= cardArtHeight) {
            CardZoom.show(cards, selectedIndex, activateHandler);
            return true;
        }
        return false;
    }

    public static float getSetWidth(FSkinFont font, String set) {
        return font.getBounds(set).width + font.getCapHeight();
    }

    public static void drawSetLabel(Graphics g, FSkinFont font, String set, CardRarity rarity, float x, float y, float w, float h) {
        Color backColor = getRarityColor(rarity);
        Color foreColor = FSkinColor.getHighContrastColor(backColor);
        g.fillRect(backColor, x, y, w, h);
        g.drawText(set, font, foreColor, x, y, w, h, false, Align.center, true);
    }

    private static final Color LOGO_COMMON = new Color(0.10f, 0.10f, 0.10f, 1f);
    private static final Color LOGO_UNCOMMON = new Color(0.72f, 0.78f, 0.84f, 1f);
    private static final Color LOGO_RARE = new Color(0.89f, 0.70f, 0.20f, 1f);
    private static final Color LOGO_MYTHIC = new Color(0.91f, 0.39f, 0.12f, 1f);
    private static final Color LOGO_SPECIAL = new Color(0.56f, 0.31f, 0.79f, 1f);

    /**
     * Draws the logo of a set in the colour of the rarity. The logos are plain black, so they are painted with a
     * shader; all but the common ones get a black outline to stand out from the frame.
     */
    public static void drawSetLogo(Graphics g, TextureRegion logo, CardRarity rarity, float x, float y, float w, float h) {
        final Color fill = LOGO_COMMON;
        /*if (rarity == null) {
            fill = LOGO_SPECIAL;
        } else {
            fill = switch (rarity) {
                case Special -> LOGO_SPECIAL;
                case MythicRare -> LOGO_MYTHIC;
                case Rare -> LOGO_RARE;
                case Uncommon -> LOGO_UNCOMMON;
                default -> LOGO_COMMON;
            };
        }*/
        // keep the proportions of the logo, centred in the box
        final float aspect = (float) logo.getRegionWidth() / logo.getRegionHeight();
        float lw = w, lh = h;
        float mod = 0.8f;
        if (aspect > w / h) {
            lh = w / aspect;
        } else {
            lw = h * aspect;
        }
        lh *= mod;
        lw *= mod;
        g.drawSilhouette(logo, fill, fill == LOGO_COMMON ? null : Color.BLACK, x + (w - lw) / 2 - lw / 24, y + (h - lh) / 2, lw, lh);
    }

    public static void drawCard(Graphics g, IPaperCard pc, float x, float y, float w, float h, CardStackPosition pos) {
        Texture image = new RendererCachedCardImage(pc, false).getImage();
        final CardView card = CardView.getCardForUi(pc);
        float radius = (h - w) / 8;
        float croppedArea = isModernFrame(pc) ? CROP_MULTIPLIER : 0.97f;
        float minusxy = isModernFrame(pc) ? 0.0f : 0.13f * radius;
        if (pc.getEdition().equals("LEA") || pc.getEdition().equals("LEB")) {
            croppedArea = 0.975f;
            minusxy = 0.135f * radius;
        }
        if (pc.isFoil()) { //draw foil effect if needed
            if (card.getCurrentState().getFoilIndex() == 0) { //if foil finish not yet established, assign a random one
                card.getCurrentState().setFoilIndexOverride(-2);
            }
        }
        if (image != null) {
            if (image == ImageCache.getInstance().getDefaultImage() || (Forge.enableUIMask.equals("Art") || card.useCardArt())) {
                CardImageRenderer.drawCardImage(g, card, false, x, y, w, h, pos, true, true);
            } else {
                if (Forge.enableUIMask.equals("Full")) {
                    g.drawCardRoundRect(image, null, x, y, w, h, false, false, CardRendererUtils.getFoilIndex(card));
                } else if (Forge.enableUIMask.equals("Crop")) {
                    g.drawImage(ImageCache.getInstance().croppedBorderImage(image), x, y, w, h, CardRendererUtils.getFoilIndex(card));
                } else
                    g.drawImage(image, x, y, w, h, CardRendererUtils.getFoilIndex(card));
            }
        } else {
            //if card has invalid or no texture due to sudden changes in ImageCache, draw CardImageRenderer instead and wait for it to refresh automatically
            CardImageRenderer.drawCardImage(g, card, false, x, y, w, h, pos, true, true);
        }
    }

    //get crackoverlay by level of damage light 0, medium 1, heavy 2, max 3
    public static int getCrackOverlay(int damage) {
        return switch (damage) {
            case 0,1,2 -> 0;
            case 3,4 -> 1;
            case 5,6 -> 2;
            default -> 3;
        };
    }

    public static void drawCard(Graphics g, CardView card, float x, float y, float w, float h, CardStackPosition pos) {
        drawCard(g, card, x, y, w, h, pos, false, false, false);
    }
    public static void drawCard(Graphics g, CardView card, float x, float y, float w, float h, CardStackPosition pos, boolean showAltState, boolean isChoiceList, boolean magnify) {
        boolean canshow = MatchController.instance.mayView(card);
        boolean showsleeves = card.isFaceDown() && card.isInZone(EnumSet.of(ZoneType.Exile)); //fix facedown card image ie gonti lord of luxury
        TextureRegion crack_overlay = FSkin.getCracks().get(getCrackOverlay(card.getDamage()));
        FImage sleeves = MatchController.getPlayerSleeve(card.getOwner());
        final CardStateView drawnState = showAltState ? card.getAlternateState() : card.getCurrentState();
        final String imageKey = drawnState.getImageKey(MatchController.instance.getImageViewers(card));
        if (HIDDEN_CARD_KEY.equals(imageKey)) {
            g.drawCardImage(sleeves, crack_overlay, x, y, w, h,
                    CardRendererUtils.drawGray(card), CardRendererUtils.drawCracks(card, magnify));
            return;
        }
        Texture image = new RendererCachedCardImage(imageKey, false).getImage();
        float radius = (h - w) / 8;
        float croppedArea = isModernFrame(card) ? CROP_MULTIPLIER : 0.97f;
        float minusxy = isModernFrame(card) ? 0.0f : 0.13f * radius;
        if (card.getCurrentState().getSetCode().equals("LEA") || card.getCurrentState().getSetCode().equals("LEB")) {
            croppedArea = 0.975f;
            minusxy = 0.135f * radius;
        }
        if (image != null) {
            if (image == ImageCache.getInstance().getDefaultImage() || (Forge.enableUIMask.equals("Art") ||card.useCardArt())) {
                CardImageRenderer.drawCardImage(g, card, showAltState, x, y, w, h, pos, true, false, isChoiceList, !CardRendererUtils.showCardIdOverlay(card));
            } else if (showsleeves) {
                if (!card.isForeTold())
                    g.drawCardImage(sleeves, crack_overlay, x, y, w, h, CardRendererUtils.drawGray(card), CardRendererUtils.drawCracks(card, magnify));
                else
                    g.drawCardImage(image, crack_overlay, x, y, w, h, CardRendererUtils.drawGray(card), CardRendererUtils.drawCracks(card, magnify), CardRendererUtils.getFoilIndex(card));
            } else {
                if (card.isFlipped()) {
                    float rotation = card.isFlipped() ? 180 
                        : CardRendererUtils.hasAftermath(card) ? 90 : -90;
                    if (Forge.enableUIMask.equals("Full")) {
                        g.drawCardRoundRect(image, x, y, w, h, x + w / 2, y + h / 2, rotation, 1f, CardRendererUtils.getFoilIndex(card));
                    } else if (Forge.enableUIMask.equals("Crop")) {
                        g.drawCardRoundRect(ImageCache.getInstance().croppedBorderImage(image), x, y, w, h, x + w / 2, y + h / 2, rotation, 0f, CardRendererUtils.getFoilIndex(card));
                    } else
                        g.drawCardRoundRect(image, x, y, w, h, x + w / 2, y + h / 2, rotation, 0f, CardRendererUtils.getFoilIndex(card));
                } else {
                    if (Forge.enableUIMask.equals("Full") && canshow) {
                        g.drawCardRoundRect(image, crack_overlay, x, y, w, h, CardRendererUtils.drawGray(card), CardRendererUtils.drawCracks(card, magnify), CardRendererUtils.getFoilIndex(card));
                    } else if (Forge.enableUIMask.equals("Crop") && canshow) {
                        g.drawCardImage(ImageCache.getInstance().croppedBorderImage(image), crack_overlay, x, y, w, h, CardRendererUtils.drawGray(card), CardRendererUtils.drawCracks(card, magnify), CardRendererUtils.getFoilIndex(card));
                    } else {
                        if (canshow)
                            g.drawCardImage(image, crack_overlay, x, y, w, h, CardRendererUtils.drawGray(card), CardRendererUtils.drawCracks(card, magnify), CardRendererUtils.getFoilIndex(card));
                        else // draw card back sleeves
                            g.drawCardImage(sleeves, crack_overlay, x, y, w, h, CardRendererUtils.drawGray(card), CardRendererUtils.drawCracks(card, magnify));
                    }
                }
            }
        } else {
            //if card has invalid or no texture due to sudden changes in ImageCache, draw CardImageRenderer instead and wait for it to refresh automatically
            CardImageRenderer.drawCardImage(g, card, showAltState, x, y, w, h, pos, true, false, isChoiceList, !CardRendererUtils.showCardIdOverlay(card));
        }
    }

    public static void drawCardWithOverlays(Graphics g, CardView card, float x, float y, float w, float h, CardStackPosition pos) {
        drawCardWithOverlays(g, card, x, y, w, h, pos, false, false, false);
    }

    static float markersHeight = 0f;

    /** Whether a card drawn at this size gets the name shade. */
    public static boolean hasNameShade(CardView card, float w, float h) {
        return h - 2 * w * PADDING_MULTIPLIER <= NAME_COST_THRESHOLD
                && MatchController.instance.mayView(card) && CardRendererUtils.showCardNameOverlay(card);
    }

    public static void drawNameShade(Graphics g, float x, float y, float w, float h) {
        float padding = w * PADDING_MULTIPLIER;
        g.fillGradientRect(NAME_OVERLAY_SHADE_TOP, NAME_OVERLAY_SHADE_BOTTOM, true,
                x + padding * 0.5f, y + padding * 0.4f, w - padding, h * 0.4f);
    }

    public static void drawCardWithOverlays(Graphics g, CardView card, float x, float y, float w, float h, CardStackPosition pos, boolean stackview, boolean showAltState, boolean isChoiceList) {
        boolean canShow = MatchController.instance.mayView(card);
        float oldAlpha = g.getfloatAlphaComposite();
        boolean unselectable = !MatchController.instance.isSelectable(card) && MatchController.instance.isSelecting();
        float cx, cy, cw, ch;
        cx = x;
        cy = y;
        cw = w;
        ch = h;
        drawCard(g, card, x, y, w, h, pos, showAltState, isChoiceList, false);

        float padding = w * PADDING_MULTIPLIER; //adjust for card border
        x += padding;
        y += padding;
        w -= 2 * padding;
        h -= 2 * padding;

        // TODO: A hacky workaround is currently used to make the game not leak the color information for Morph cards.
        final CardStateView details = showAltState ? card.getAlternateState() : isChoiceList && card.isSplitCard() ? card.getLeftSplitState() : card.getCurrentState();
        final boolean isFaceDown = card.isFaceDown();
        final DetailColors borderColor = isFaceDown ? CardDetailUtil.DetailColors.FACE_DOWN : CardDetailUtil.getBorderColor(details, canShow); // canShow doesn't work here for face down Morphs
        Color color = FSkinColor.fromRGB(borderColor.r, borderColor.g, borderColor.b);
        color = FSkinColor.tintColor(Color.WHITE, color, CardRenderer.PT_BOX_TINT);

        //card name && manacost original position is here moved at the bottom...

        if (stackview)
            return; //override
        if (pos == CardStackPosition.BehindVert) {
            return;
        } //remaining rendering not needed if card is behind another card in a vertical stack
        boolean onTop = (pos == CardStackPosition.Top);
        // Paint the name shade before drawing counters, ability icons and other overlays,
        // so those indicators remain at their normal brightness.
        if (hasNameShade(card, cw, ch)) {
            drawNameShade(g, cx, cy, cw, ch);
        }
        if (canShow && ZoneType.Battlefield.equals(card.getZone())) {
            //locked room
            if (card.isSplitCard() && card.hasAlternateState() && !card.isFaceDown() && !CardStateName.Original.equals(details.getState())) {
                switch (details.getState()) {
                    case EmptyRoom -> {
                        g.drawImage(FSkinImage.PADLOCK, cx, cy + ch / 2, cw, ch);
                        g.drawImage(FSkinImage.PADLOCK, cx, cy, cw, ch);
                    }
                    case RightSplit -> g.drawImage(FSkinImage.PADLOCK, cx, cy + ch / 2, cw, ch);
                    case LeftSplit -> g.drawImage(FSkinImage.PADLOCK, cx, cy, cw, ch);
                }
            }
        }

        if (canShow && CardRendererUtils.showCardIdOverlay(card)) {
            FSkinFont idFont = FSkinFont.forHeight(h * 0.11f);
            float idHeight = idFont.getCapHeight();
            g.drawOutlinedText(String.valueOf(card.getId()), idFont, Color.WHITE, Color.BLACK, x + padding, y + h - idHeight - padding, w, h, false, Align.left, false);
        }

        if (card.getCounters() != null && !card.getCounters().isEmpty()) {
            switch (CounterDisplayType.from(FModel.getPreferences().getPref(FPref.UI_CARD_COUNTER_DISPLAY_TYPE))) {
                case OLD_WHEN_SMALL:
                case TEXT:
                    drawCounterTabs(card, g, x, y, w, h);
                    break;
                case IMAGE:
                    drawCounterImage(card, g, x, y, w, h);
                    break;
                case HYBRID:
                    drawCounterImage(card, g, x, y, w, h);
                    drawCounterTabs(card, g, x, y, w, h);
                    break;
            }
        }

        if(card.getMarkerText() != null) {
            List<String> markers = card.getMarkerText();
            if(markers.size() > 1) //Use smaller text for multi-line strings.
                drawMarkersTabs(markers, g, x, y, w, h, false);
            else
                drawMarkersTabs(markers, g, x, y - markersHeight, w, h, true);
        }

        float otherSymbolsSize = w / 4f;
        final float combatXSymbols = (x + (w / 4)) - otherSymbolsSize / 2 - 10;
        final float ySymbols = (y + h) - (h / 12) - otherSymbolsSize / 2;

        if (card.isAttacking()) {
            CardFaceSymbols.drawSymbol("attack", g, combatXSymbols, ySymbols, otherSymbolsSize, otherSymbolsSize);
        } else if (card.isBlocking()) {
            CardFaceSymbols.drawSymbol("defend", g, combatXSymbols, ySymbols, otherSymbolsSize, otherSymbolsSize);
        }

        if (MatchController.instance.isHighlighted(card)) {
            float sacSymbolSize = otherSymbolsSize * 1.2f;
            CardFaceSymbols.drawSymbol("sacrifice", g, (x + (w / 2)) - sacSymbolSize / 2, (y + (h / 2)) - sacSymbolSize / 2, otherSymbolsSize, otherSymbolsSize);
        }

        if (onTop && CardRendererUtils.showCardPowerOverlay(card) && (canShow || card.isFaceDown())) { //make sure card p/t box appears on top
            //only needed if on top since otherwise P/T will be hidden
            drawPtBox(g, card, details, color, x, y, w, h);
        }
        //Darken unselectable cards
        if (unselectable) {
            g.fillRect(FSkinColor.getStandardColor(Color.BLACK).alphaColor(0.6f), cx, cy, cw, ch);
        }
        //Solid outline when card is chosen, moving dashes when it can be chosen
        if (MatchController.instance.isHighlighted(card)) {
            FSelectionBox.drawChosen(g, BORDER_THICKNESS, cx, cy, cw, ch);
        } else {
            if (MatchController.instance.isSelectable(card)) {
                FSelectionBox.draw(g, cx, cy, cw, ch);
            }
            if (!unselectable && FModel.getPreferences().getPrefBoolean(FPref.UI_SHOW_ACTIONABLE_HIGHLIGHTS)
                    && MatchController.instance.isActionable(card)) {
                g.drawRect(BORDER_THICKNESS, parseActionableHighlightColor(), cx, cy, cw, ch);
            }
            if (FModel.getPreferences().getPrefBoolean(FPref.UI_SHOW_AUTOTAP_PREVIEW)
                    && MatchController.instance.getActionableStrength(card) >= 2) {
                drawAutoTapGlow(g, cx, cy, cw, ch);
            }
        }
        //Ability Icons
        if (unselectable) {
            g.setAlphaComposite(0.6f);
        }
        if (ZoneType.Battlefield.equals(card.getZone()) && onTop) {
            drawAbilityIcons(g, card, cx, cy, cw, ch, cx + ((cw * 2) / 2.3f), cy, cw / 5.5f, cw / 5.7f, CardRendererUtils.showAbilityIcons(card));
        } else if (canShow && !ZoneType.Battlefield.equals(card.getZone())) {
            float iconY = cy;
            //draw indicator for flash or can be cast at instant speed, enabled if show ability icons is enabled
            String abilityText = card.getCurrentState().getAbilityText();
            if (CardRendererUtils.showAbilityIcons(card) && ((card.getCurrentState().hasKeyword(Keyword.FLASH))
                    || ((abilityText.contains("May be played by"))
                    && (abilityText.contains("and as though it has flash"))))) {
                g.drawImage(FSkin.getImages().get(FSkinProp.IMG_ABILITY_FLASH), cx + ((cw * 2) / 2.3f), cy, cw / 5.5f, cw / 5.5f);
                iconY += cw / 5.5f;
            }
            drawIgnoredForAutoPass(g, card, cx + ((cw * 2) / 2.3f), iconY, cw / 5.5f);
        }
        //draw name and mana cost overlays if card is small or default card image being used
        if (h <= NAME_COST_THRESHOLD && canShow) {
            if (CardRendererUtils.showCardNameOverlay(card)) {
                float multiplier;
                switch (Forge.extrawide) {
                    case "default":
                        multiplier = 0.145f; //good for tablets with 16:10 or similar
                        break;
                    case "wide":
                        multiplier = 0.150f;
                        break;
                    case "extrawide":
                        multiplier = 0.155f; //good for tall phones with 21:9 or similar
                        break;
                    default:
                        multiplier = 0.150f;
                        break;
                }
                g.drawGlowingText(CardTranslation.getTranslatedName(details.getName()), FSkinFont.forHeight(h * multiplier), cx + padding - 1f, cy + padding, cw - 2 * padding, ch * 0.4f, true, Align.left, false);
            }
            if (CardRendererUtils.showCardManaCostOverlay(card)) {
                boolean showPerpetualManaCost = CardRendererUtils.showCardPerpetualManaCostOverlay();
                float manaSymbolSize = w / 4.5f;
                if (card.isSplitCard() && card.hasAlternateState() && !card.isFaceDown() && card.getZone() != ZoneType.Stack && card.getZone() != ZoneType.Battlefield) {
                    if (isChoiceList) {
                        ManaCost manaCost = showPerpetualManaCost ? details.getManaCost() : details.getOriginalManaCost();
                        drawManaCost(g, manaCost, x - padding, y, w + 2 * padding, h, manaSymbolSize);
                    } else {
                        ManaCost leftManaCost = showPerpetualManaCost ? card.getLeftSplitState().getManaCost() : card.getLeftSplitState().getOriginalManaCost();
                        ManaCost rightManaCost = showPerpetualManaCost ? card.getRightSplitState().getManaCost() : card.getRightSplitState().getOriginalManaCost();
                        drawManaCost(g, leftManaCost, x - padding, y-(manaSymbolSize/1.5f), w + 2 * padding, h, manaSymbolSize);
                        drawManaCost(g, rightManaCost, x - padding, y+(manaSymbolSize/1.5f), w + 2 * padding, h, manaSymbolSize);
                    }
                } else {
                    ManaCost manaCost;
                    if (showAltState) {
                        manaCost = showPerpetualManaCost ? card.getAlternateState().getManaCost() : card.getAlternateState().getOriginalManaCost();
                    } else {
                        manaCost = showPerpetualManaCost ? card.getCurrentState().getManaCost() : card.getCurrentState().getOriginalManaCost();
                    }
                    drawManaCost(g, manaCost, cx - padding, cy, cw + 2 * padding, ch, manaSymbolSize);
                }
            }
        }
        //reset alpha
        g.setAlphaComposite(oldAlpha);
    }

    public static void drawAbilityIcons(Graphics g, CardView card, float cx, float cy, float cw, float ch, float abiX, float abiY, float abiScale, float abiSpace, boolean showAbilityIcons) {
        float abiCount = 0;
        //show token indicator as status
        if (card.isToken()) {
            CardFaceSymbols.drawSymbol("token", g, abiX, abiY, abiScale, abiScale);
            abiY += abiSpace;
            abiCount += 1;
        }
        if (card.isSick()) {
            Texture spiral = Forge.getAssets().getTexture(getDefaultSkinFile("spiral.png"), false);
            if (spiral != null) {
                g.drawRotatedImage(spiral, cx, cy, cw, ch, cx + cw / 2f, cy + ch / 2f, -(Forge.deltaTime * 16f));
            } else {
                //old indicator
                CardFaceSymbols.drawSymbol("summonsick", g, abiX, abiY, cw / 4.7f, cw / 4.7f);
                abiY += abiSpace + 1.7f;
                abiCount += 1;
            }
        }
        if (card.isPhasedOut()) {
            CardFaceSymbols.drawSymbol("phasing", g, abiX, abiY, cw / 4.7f, cw / 4.7f);
            abiY += abiSpace + 1.7f;
            abiCount += 1;
        }
        if (!showAbilityIcons) {
            drawIgnoredForAutoPass(g, card, abiX, abiY, abiScale);
            return;
        }

        for (FSkinProp prop : FSkinProp.iconsFromCardState(card.getCurrentState())) {
            if (abiCount > 5) {
                abiY = cy + (abiSpace * (abiCount - 6));
                abiX = cx + ((cw * 2) / 1.92f);
            }
            g.drawImage(FSkin.getImages().get(prop), abiX, abiY, abiScale, abiScale);
            abiY += abiSpace;
            abiCount += 1;
        }
        if (abiCount > 5) {
            abiY = cy + (abiSpace * (abiCount - 6));
            abiX = cx + ((cw * 2) / 1.92f);
        }
        drawIgnoredForAutoPass(g, card, abiX, abiY, abiScale);
    }

    /** Drawn below the keyword icons, and even when they are hidden, so the mark is never lost. */
    private static void drawIgnoredForAutoPass(Graphics g, CardView card, float x, float y, float size) {
        IGameController controller = MatchController.instance.getGameController();
        if (controller != null && controller.getYieldController().isIgnoredForAutoPass(card.getId())) {
            g.drawImage(FSkin.getImages().get(FSkinProp.IMG_IGNORED_FOR_AUTO_PASS), x, y, size, size);
        }
    }

    private static void drawCounterTabs(final CardView card, final Graphics g, final float x, final float y, final float w, final float h) {
        int fontSize = Math.max(11, Math.min(22, (int) (h * 0.08)));
        BitmapFont font = Forge.getAssets().getCounterFont(fontSize);
        if (font == null)
            return;

        final float additionalXOffset = 3f * ((fontSize - 11) / 11f);
        final float variableWidth = ((fontSize - 11) / 11f) * 44f;

        float otherSymbolsSize = w / 3.5f;
        final float ySymbols = (h / 12) - otherSymbolsSize / 2;

        final float counterBoxHeight = 9 + fontSize;
        final float counterBoxBaseWidth = 50 + variableWidth + additionalXOffset * 2;
        final float counterBoxSpacing = -4;

        final float spaceFromTopOfCard = y + h - counterBoxHeight - counterBoxSpacing - otherSymbolsSize + ySymbols;

        Multiset<CounterType> countersSet = card.getCounters();
        if (countersSet == null || countersSet.isEmpty()) {
            return;
        }

        if (CounterDisplayType.from(FModel.getPreferences().getPref(FPref.UI_CARD_COUNTER_DISPLAY_TYPE)) == CounterDisplayType.OLD_WHEN_SMALL) {
            int maxCounters = 0;
            for (Multiset.Entry<CounterType> entry : countersSet.entrySet()) {
                if (entry != null && entry.getCount() > maxCounters) {
                    maxCounters = entry.getCount();
                }
            }

            if (font != null && !String.valueOf(maxCounters).isEmpty()) {
                glyphLayout.setText(font, String.valueOf(maxCounters));
                if (counterBoxBaseWidth + glyphLayout.width > w) {
                    drawCounterImage(card, g, x, y, w, h);
                    return;
                }
            }
        }

        int currentCounter = 0;
        int verticalLayout = 0;

        for (Multiset.Entry<CounterType> counterEntry : countersSet.entrySet()) {
            if (counterEntry == null) continue;

            final CounterType counter = counterEntry.getElement();
            final int numberOfCounters = counterEntry.getCount();

            if (font != null && numberOfCounters > 0) {
                String counterValueStr = String.valueOf(numberOfCounters);
                String displayName = counter.getCounterOnCardDisplayName();

                stringBuilder.setLength(0);

                if (displayName != null && !displayName.isEmpty()) {
                    int maxCharLimit = 7; // Enforces a tight text boundary limit
                    if (displayName.length() > maxCharLimit) {
                        stringBuilder.append(displayName, 0, maxCharLimit).append("..");
                    } else {
                        stringBuilder.append(displayName);
                    }
                }

                String finalDisplayName = stringBuilder.toString();

                glyphLayout.setText(font, counterValueStr);

                final float counterBoxRealWidth = counterBoxBaseWidth + glyphLayout.width + 4f;
                final float counterYOffset = spaceFromTopOfCard - (currentCounter * (counterBoxHeight + counterBoxSpacing));
                currentCounter++;

                g.fillRect(counterBackgroundColor, x - 3, counterYOffset, counterBoxRealWidth, counterBoxHeight);

                if (!counterColorCache.containsKey(counter)) {
                    counterColorCache.put(counter, new Color(counter.getRed() / 255.0f, counter.getGreen() / 255.0f, counter.getBlue() / 255.0f, 1.0f));
                }

                Color counterColor = counterColorCache.get(counter);

                drawText(g, finalDisplayName, font, counterColor, x + 2f + additionalXOffset, counterYOffset, counterBoxRealWidth, counterBoxHeight, Align.left);
                drawText(g, counterValueStr, font, counterColor, x + counterBoxBaseWidth - 4f - additionalXOffset, counterYOffset, counterBoxRealWidth, counterBoxHeight, Align.left);

                verticalLayout += counterBoxHeight;
            }
        }
        markersHeight = verticalLayout;
    }

    private static final int GL_BLEND = GL20.GL_BLEND;

    // libGDX crashes with index -1 when the string is non-empty but none of its characters exist in the font
    // and the font has no missing-glyph fallback. Likely source is the counter name from getCounterOnCardDisplayName(),
    // for example a translated name or odd characters in a font that can’t draw them
    private static String drawable(BitmapFont font, String text) {
        final BitmapFont.BitmapFontData data = font.getData();
        StringBuilder sb = null;
        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            if (data.hasGlyph(c)) {
                if (sb != null)
                    sb.append(c);
            }
            else if (sb == null) {
                sb = new StringBuilder(text.length());
                sb.append(text, 0, i);
            }
        }
        return sb == null ? text : sb.toString();
    }

    private static void drawText(Graphics g, String text, BitmapFont font, Color color, float x, float y, float w, float h, int horizontalAlignment) {
        if (font == null || text == null)
            return;
        text = drawable(font, text);
        if (text.isEmpty())
            return;
        if (color.a < 1) { // enable blending so alpha colored shapes work properly
            Gdx.gl.glEnable(GL_BLEND);
        }
        if (font != null && text != null && !text.isEmpty()) {
            glyphLayout.setText(font, text);

            float textHeight = glyphLayout.height;

            if (h > textHeight) {
                y += (h - textHeight) / 2;
            }

            font.setColor(color);
            // no wrapping: counter names and values are short and already sized to their box, and
            // GlyphLayout.wrap throws IndexOutOfBoundsException on runs it cannot break
            font.draw(g.getBatch(), text, g.adjustX(x), g.adjustY(y, 0), w, horizontalAlignment, false);

            if (color.a < 1) {
                Gdx.gl.glDisable(GL_BLEND);
            }
        }
    }

    private static void drawCounterImage(final CardView card, final Graphics g, final float x, final float y, final float w, final float h) {
        int number = 0;
        if (card.getCounters() != null) {
            number = card.getCounters().size();
        }

        final int counters = number;

        float countersSize = w / 2;
        final float xCounters = x - countersSize / 2;
        final float yCounters = y + h * 2 / 3 - countersSize;

        if (counters == 1) {
            CardFaceSymbols.drawSymbol("counters1", g, xCounters, yCounters, countersSize, countersSize);
        } else if (counters == 2) {
            CardFaceSymbols.drawSymbol("counters2", g, xCounters, yCounters, countersSize, countersSize);
        } else if (counters == 3) {
            CardFaceSymbols.drawSymbol("counters3", g, xCounters, yCounters, countersSize, countersSize);
        } else if (counters > 3) {
            CardFaceSymbols.drawSymbol("countersMulti", g, xCounters, yCounters, countersSize, countersSize);
        }
    }

    private static void drawMarkersTabs(final List<String> markers, final Graphics g, final float x, final float y, final float w, final float h, boolean larger) {
        if (markers == null || markers.isEmpty()) {
            return;
        }

        int fontSize = larger ? Math.max(9, Math.min(22, (int) (h * 0.08))) : Math.max(8, Math.min(22, (int) (h * 0.05)));
        BitmapFont font = Forge.getAssets().getCounterFont(fontSize);
        if (font == null)
            return;

        final float additionalXOffset = 3f * ((fontSize - 8) / 8f);

        float otherSymbolsSize = w / 3.5f;
        final float ySymbols = (h / 12) - otherSymbolsSize / 2;

        final float markerBoxHeight = 9 + fontSize;
        final float markerBoxBaseWidth = 8 + additionalXOffset * 2;
        final float markerBoxSpacing = -4;

        final float spaceFromTopOfCard = y + h - markerBoxHeight - markerBoxSpacing - otherSymbolsSize + ySymbols;

        int markerCounter = markers.size() - 1;
        final int markersCount = markers.size();

        for (int i = 0; i < markersCount; i++) {
            final String marker = markers.get(i);
            if (font != null && marker != null && !marker.isEmpty()) {
                glyphLayout.setText(font, marker);
                final float markerBoxRealWidth = markerBoxBaseWidth + glyphLayout.width + 4;

                final float markerYOffset = spaceFromTopOfCard - (markerCounter-- * (markerBoxHeight + markerBoxSpacing));

                g.fillRect(counterBackgroundColor, x - 3, markerYOffset, markerBoxRealWidth, markerBoxHeight);

                Color markerColor = new Color(200.0f / 255.0f, 200.0f / 255.0f, 200.0f / 255.0f, 1.0f);

                drawText(g, marker, font, markerColor, x + 2 + additionalXOffset, markerYOffset, markerBoxRealWidth, markerBoxHeight, Align.left);
            }
        }
    }

    private static void drawPtBox(Graphics g, CardView card, CardStateView details, Color color, float x, float y, float w, float h) {
        listItemPtPieces.clear();
        if (details.isAugment()) {
            listItemPtPieces.add(String.valueOf(details.getPowerModifier()));
            listItemPtPieces.add("/");
            listItemPtPieces.add(String.valueOf(details.getToughnessModifier()));
        } else if (details.isCreature()) {
            listItemPtPieces.add(String.valueOf(details.getPower()));
            listItemPtPieces.add("/");
            listItemPtPieces.add(String.valueOf(details.getToughness()));
        } else if (details.hasPrintedPT()) {
            listItemPtPieces.add("[");
            listItemPtPieces.add(String.valueOf(details.getPower()));
            listItemPtPieces.add("/");
            listItemPtPieces.add(String.valueOf(details.getToughness()));
            listItemPtPieces.add("]");
        }
        if (details.isPlaneswalker()) {
            if (listItemPtPieces.isEmpty()) {
                listItemPtPieces.add(String.valueOf(details.getLoyalty()));
            } else {
                listItemPtPieces.add("(" + details.getLoyalty() + ")");
            }
        }

        if (listItemPtPieces.isEmpty()) {
            return;
        }

        FSkinFont font = FSkinFont.forHeight(h * 0.15f);
        float padding = Math.round(font.getCapHeight() / 4f);
        float boxWidth = padding;

        int piecesCount = listItemPtPieces.size();
        for (int i = 0; i < piecesCount; i++) {
            float pieceWidth = font.getBounds(listItemPtPieces.get(i)).width + padding;
            listItemPtWidths[i] = pieceWidth;
            boxWidth += pieceWidth;
        }
        float boxHeight = font.getCapHeight() + font.getAscent() + 2 * padding;

        x += w - boxWidth;
        y += h - boxHeight;
        w = boxWidth;
        h = boxHeight;

        // draw card damage above P/T box if needed
        if (card.getDamage() > 0) {
            g.drawOutlinedText(">" + card.getDamage() + "<", font, Color.RED, Color.WHITE, x, y - h + padding, w, h, false, Align.center, true);
        }

        g.fillRect(details.isVehicle() ? CardImageRenderer.VEHICLE_PTBOX_COLOR[0] :
                details.isSpaceCraft() ? CardImageRenderer.SPACECRAFT_PTBOX_COLOR[0] : color, x, y, w, h);
        g.drawRect(BORDER_THICKNESS, Color.BLACK, x, y, w, h);

        x += padding;
        for (int i = 0; i < piecesCount; i++) {
            g.drawText(listItemPtPieces.get(i), font, details.isVehicle() || details.isSpaceCraft() ? Color.WHITE : Color.BLACK, x, y, w, h, false, Align.left, true);
            x += listItemPtWidths[i];
        }
    }

    private static void drawManaCost(Graphics g, ManaCost cost, float x, float y, float w, float h, float manaSymbolSize) {
        float manaCostWidth = CardFaceSymbols.getWidth(cost, manaSymbolSize);
        if (manaCostWidth > w) {
            manaCostWidth = w;
            manaSymbolSize = w / cost.getGlyphCount();
        }
        CardFaceSymbols.drawManaCost(g, cost, x + (w - manaCostWidth) / 2, y + (h - manaSymbolSize) / 2, manaSymbolSize);
    }
}
