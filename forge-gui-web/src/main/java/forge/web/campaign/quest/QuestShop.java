package forge.web.campaign.quest;

import com.google.common.io.Files;
import forge.ImageKeys;
import forge.StaticData;
import forge.card.CardEdition;
import forge.gamemodes.quest.QuestController;
import forge.gamemodes.quest.QuestMode;
import forge.gamemodes.quest.QuestSpellShop;
import forge.gamemodes.quest.QuestUtil;
import forge.gamemodes.quest.QuestUtilCards;
import forge.gamemodes.quest.bazaar.IQuestBazaarItem;
import forge.gamemodes.quest.bazaar.QuestBazaarManager;
import forge.gamemodes.quest.bazaar.QuestItemBasic;
import forge.gamemodes.quest.bazaar.QuestItemPoundFlesh;
import forge.gamemodes.quest.bazaar.QuestPetController;
import forge.gamemodes.quest.bazaar.QuestStallDefinition;
import forge.gamemodes.quest.data.QuestAssets;
import forge.gui.util.SOptionPane;
import forge.item.BoosterPack;
import forge.item.InventoryItem;
import forge.item.PaperCard;
import forge.item.PreconDeck;
import forge.item.SealedProduct;
import forge.localinstance.skin.ISkinImage;
import forge.model.FModel;
import forge.util.ItemPool;
import forge.util.Localizer;
import forge.web.WebGuiBase.FileIcon;
import forge.web.WebGuiBase.SkinIcon;
import forge.web.deck.CardCatalog;
import forge.web.images.Foil;
import forge.web.protocol.CampaignProtocol.*;
import forge.web.protocol.FromBrowser.CatalogueQuery;
import forge.web.protocol.QuestProtocol.*;
import forge.web.protocol.ToBrowser.*;

import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Quest's two shops, as QuestGame offers them: the spell shop, which buys and sells cards, and the bazaar's stalls. */
final class QuestShop {
    private QuestShop() {
    }

    /** The bazaar with one stall open. Only Fantasy mode has a bazaar, as on desktop and mobile. */
    static QuestBazaar bazaar(final String wanted) {
        final QuestController quest = FModel.getQuest();
        if (quest.getMode() != QuestMode.Fantasy) {
            return new QuestBazaar(List.of(), null, List.of());
        }
        final QuestBazaarManager bazaar = quest.getBazaar();
        final List<QuestStallRow> stalls = new ArrayList<>();
        for (final String name : bazaar.getStallNames()) {
            final QuestStallDefinition stall = bazaar.getStall(name);
            stalls.add(new QuestStallRow(stall.getName(), stall.getDisplayName(), stall.getFluff(), stall.getIcon().name()));
        }
        final String open = stalls.stream().anyMatch(s -> s.name().equals(wanted)) ? wanted : stalls.isEmpty() ? null : stalls.get(0).name();
        final List<QuestItemRow> items = new ArrayList<>();
        if (open != null) {
            final QuestAssets assets = quest.getAssets();
            for (final IQuestBazaarItem item : bazaar.getItems(quest, open)) {
                items.add(itemRow(item, assets));
            }
        }
        return new QuestBazaar(stalls, open, items);
    }

    private static QuestItemRow itemRow(final IQuestBazaarItem item, final QuestAssets assets) {
        String icon = null;
        String card = null;
        final ISkinImage picture = item.getIcon(assets);
        if (picture instanceof SkinIcon image) {
            icon = image.prop().name();
        } else if (picture instanceof FileIcon image) {
            // A pet's picture is its token's picture
            card = ImageKeys.TOKEN_PREFIX + Files.getNameWithoutExtension(image.path());
        }
        if (item instanceof QuestPetController pet) {
            final int level = assets.getPetLevel(pet.getSaveFileKey());
            final boolean trains = level > 0 && level < pet.getMaxLevel();
            // A pet's purchase description repeats its stats. The row sends them as now and next instead
            return new QuestItemRow(item.getPurchaseName(), pet.getDescription(), icon, card, item.getBuyingPrice(assets), level,
                    pet.getMaxLevel(), pet.getStats(assets), pet.getUpgradedStats(assets), trains ? pet.getUpgradeDescription(assets) : null, -1);
        }
        // The description is written for desktop's label, with line breaks as markup
        final String description = item.getPurchaseDescription(assets).replaceAll("(?i)<br\\s*/?>", "\n").replaceAll("<[^>]+>", "").trim();
        final QuestItemBasic basic = (QuestItemBasic) item;
        final boolean sold = item instanceof QuestItemPoundFlesh;
        return new QuestItemRow(item.getPurchaseName(), description, icon, card, item.getBuyingPrice(assets), assets.getItemLevel(basic.getItemType()), basic.getMaxLevel(), null, null, null,
                sold ? item.getSellingPrice(assets) : -1);
    }

    /** Buys an item from a stall. It refuses first when the credits are short, because Quest's own purchase then does nothing. */
    static String buy(final String stall, final String name) {
        final QuestController quest = FModel.getQuest();
        if (quest.getMode() != QuestMode.Fantasy || stall == null || !quest.getBazaar().getStallNames().contains(stall)) {
            return null;
        }
        for (final IQuestBazaarItem item : quest.getBazaar().getItems(quest, stall)) {
            if (item.getPurchaseName().equals(name)) {
                final int price = item.getBuyingPrice(quest.getAssets());
                if (price < 0) {
                    return null;
                }
                final long missing = price - quest.getAssets().getCredits();
                if (missing > 0) {
                    return Localizer.getInstance().getMessage("lblWebQuestCreditsShort", missing);
                }
                QuestUtil.buyQuestItem(item);
                return null;
            }
        }
        return null;
    }

    private static String decksText(final int decks) {
        return decks == 0 ? null : decks == 1 ? Localizer.getInstance().getMessage("lblWebQuestInOneDeck") : Localizer.getInstance().getMessage("lblWebQuestInDecks", decks);
    }

    private static String setName(final PaperCard card) {
        final CardEdition edition = StaticData.instance().getEditions().get(card.getEdition());
        return edition == null ? card.getEdition() : edition.getName();
    }

    private static List<PaperCard> cardsIn(final ItemPool<? extends InventoryItem> pool) {
        final List<PaperCard> cards = new ArrayList<>();
        pool.forEach(e -> {
            if (e.getKey() instanceof PaperCard card) {
                cards.add(card);
            }
        });
        return cards;
    }

    /** A page of cards. A shop card has its price, stock and copies owned. One of the player's cards has its sale price, copies and decks. */
    static CataloguePage cards(final CatalogueQuery q) {
        final boolean shop = "shop".equals(q.source());
        final ItemPool<InventoryItem> stock = FModel.getQuest().getCards().getShopList();
        final ItemPool<PaperCard> owned = FModel.getQuest().getCards().getCardpool();
        // Without this the shop's statics are unset, and every card would sell for 1 credit
        QuestSpellShop.updateMultiplier();
        QuestSpellShop.updateDecksForEachCard();
        final List<PaperCard> listed = (shop ? cardsIn(stock) : cardsIn(owned)).stream().filter(c -> q.group() == null || q.group().equals(setName(c))).toList();
        final CataloguePage page = CardCatalog.of(listed).query(q.request(), new CardCatalog.Query(q.text(),
                q.colours(), q.type(), q.filters(), q.sort(), q.offset(), true, null), c -> null, null, name -> 0, c -> shop
                ? new CardCatalog.Extra(null, QuestSpellShop.getCardValue(c), stock.count(c), owned.count(c),
                        Localizer.getInstance().getMessage("lblWebQuestSellsFor", QuestSpellShop.getSellPrice(c)), null)
                : new CardCatalog.Extra(FModel.getQuest().getCards().isNew(c) ? Boolean.TRUE : null, QuestSpellShop.getSellPrice(c), owned.count(c), null,
                        decksText(QuestSpellShop.getDecksUsing(c)), null));
        return page.from(q.source());
    }

    /** The shop's two lists, what selling pays, the products for sale, and the copies Sell All Extras would sell. */
    static Trading trading() {
        final Localizer text = Localizer.getInstance();
        final ItemPool<InventoryItem> stock = FModel.getQuest().getCards().getShopList();
        final ItemPool<PaperCard> owned = FModel.getQuest().getCards().getCardpool();
        final double multiplier = QuestSpellShop.updateMultiplier();
        final int limit = FModel.getQuest().getCards().getSellPriceLimit();
        // Mobile's text, joined into one line
        final String note = (text.getMessage("lblSellCardsAt") + " " + new DecimalFormat("#.##").format(multiplier * 100) + text.getMessage("lblTheirValue")
                + (limit < Integer.MAX_VALUE ? String.format(text.getMessage("lblMaximumSellingCredits"), limit) : "")).replace('\n', ' ').trim();
        final List<Product> products = new ArrayList<>();
        stock.forEach(e -> {
            if (!(e.getKey() instanceof PaperCard)) {
                products.add(new Product(productKey(e.getKey()), e.getKey().getItemType(), e.getKey().getName(), e.getKey().getImageKey(false),
                        QuestSpellShop.getCardValue(e.getKey())));
            }
        });
        final ItemPool<InventoryItem> extras = QuestSpellShop.getExtras(owned);
        final List<CatalogueRow> extraRows = CardCatalog.rows(cardsIn(extras),
                c -> new CardCatalog.Extra(null, QuestSpellShop.getSellPrice(c), extras.count(c), null, null, null));
        // The sets of every card in either list, for the set filter
        final Set<String> sets = new TreeSet<>();
        cardsIn(stock).forEach(c -> sets.add(setName(c)));
        cardsIn(owned).forEach(c -> sets.add(setName(c)));
        // Copies, not distinct cards, so a trade of part of a stack changes the count and the page reloads its lists
        return new Trading(List.of(new TradeList("shop", stock.countAll(c -> true, PaperCard.class)), new TradeList("inventory", owned.countAll())), note, List.copyOf(sets),
                products, extraRows);
    }

    /** Buys picks from the shop, or sells picks from the player's cards, each limited to what its list holds. Returns why a purchase cannot be made, or null. */
    static String trade(final String source, final List<TradePick> picks) {
        final Localizer text = Localizer.getInstance();
        final boolean buying = "shop".equals(source);
        final ItemPool<InventoryItem> stock = FModel.getQuest().getCards().getShopList();
        final ItemPool<InventoryItem> chosen = new ItemPool<>(InventoryItem.class);
        for (final TradePick pick : picks) {
            final InventoryItem item = buying ? find(stock, pick.key()) : find(FModel.getQuest().getCards().getCardpool(), pick.key());
            final int held = item == null ? 0 : buying ? stock.count(item) : FModel.getQuest().getCards().getCardpool().count((PaperCard) item);
            final int count = Math.min(pick.count(), held - chosen.count(item));
            if (count > 0) {
                chosen.add(item, count);
            }
        }
        if (chosen.isEmpty()) {
            return null;
        }
        if (buying) {
            final long missing = QuestSpellShop.getTotalBuyCost(chosen) - FModel.getQuest().getAssets().getCredits();
            if (missing > 0) {
                return text.getMessage("lblWebQuestCreditsShort", missing);
            }
            if (hasHiddenCards(chosen) && !SOptionPane.showConfirmDialog(text.getMessage("lblPurchaseHasHiddenCards"), text.getMessage("lblBuy"),
                    text.getMessage("lblBuy"), text.getMessage("lblCancel"), false)) {
                return null;
            }
            QuestSpellShop.buyItems(chosen);
        } else {
            QuestSpellShop.updateMultiplier();
            QuestSpellShop.sellItems(chosen);
        }
        FModel.getQuest().save();
        return null;
    }

    private static boolean hasHiddenCards(final ItemPool<InventoryItem> chosen) {
        return chosen.toFlatList().stream().anyMatch(item -> item instanceof PreconDeck precon && QuestUtilCards.hasHiddenCards(precon.getDeck()));
    }

    /** How cards Forge shows outside a match are revealed. A product is still in stock while its cards are shown, so it opens as a pack. */
    static RewardStep reveal(final String title, final List<PaperCard> cards) {
        for (final Map.Entry<InventoryItem, Integer> e : FModel.getQuest().getCards().getShopList()) {
            if (e.getKey() instanceof SealedProduct product && product.getName().equals(title)) {
                return QuestRewards.pack(title, cards, product instanceof BoosterPack ? product.getImageKey(false) : null);
            }
        }
        return QuestRewards.cards(title, cards);
    }

    /** A product's name and picture, since packs of one name differ by art and are separate items. */
    private static String productKey(final InventoryItem item) {
        return "p:" + item.getName() + "|" + item.getImageKey(false);
    }

    /** Finds a card in a list by its key, or a product by its product key. */
    private static InventoryItem find(final ItemPool<? extends InventoryItem> pool, final String key) {
        if (key == null) {
            return null;
        }
        for (final Map.Entry<? extends InventoryItem, Integer> e : pool) {
            final InventoryItem item = e.getKey();
            if (item instanceof PaperCard card ? Foil.key(card).equals(key) : productKey(item).equals(key)) {
                return item;
            }
        }
        return null;
    }
}
