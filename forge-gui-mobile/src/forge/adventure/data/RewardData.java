package forge.adventure.data;

import com.badlogic.gdx.utils.Array;
import forge.ImageKeys;
import forge.StaticData;
import forge.adventure.player.AdventurePlayer;
import forge.adventure.util.*;
import forge.adventure.world.WorldSave;
import forge.card.CardDb;
import forge.card.CardEdition;
import forge.deck.Deck;
import forge.gamemodes.quest.QuestController;
import forge.item.PaperCard;
import forge.item.PaperCardPredicates;
import forge.item.PreconDeck;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.util.IterableUtil;
import forge.util.StreamUtil;

import java.io.Serial;
import java.io.Serializable;
import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Data class that will be used to read Json configuration files
 * BiomeData
 * contains the information for a "reward"
 * that can be a random card, gold or items.
 * Also used for deck generation and shops
 */
public class RewardData implements Serializable {
    @Serial
    private static final long serialVersionUID = 3158932532013393718L;
    public String type; // TODO convert to enum
    public float probability;
    public int count;
    public int addMaxCount;
    public String cardName;
    public String itemName;
    public String[] itemNames;
    public String[] editions;
    public String[] colors;
    public int startDate;
    public int endDate;
    public String[] rarity;
    public String[] subTypes;
    public String[] cardTypes;
    public String[] superTypes;
    public int[] manaCosts;
    public String[] keyWords;
    public String colorType;
    public String cardText;
    public boolean matchAllSubTypes;
    public boolean matchAllColors;
    public RewardData[] cardUnion;
    public String[] deckNeeds;
    public RewardData[] rotation;
    public Deck cardPack;
    public String sourceDeck;
    public String precon;
    public String commanderPrecon;
    public int cost;
    public String minDate;

    public RewardData() { }

    public RewardData(RewardData rewardData) {
        if (rewardData == null)
            return;

        type             = rewardData.type;
        probability      = rewardData.probability;
        count            = rewardData.count;
        addMaxCount      = rewardData.addMaxCount;
        cardName         = rewardData.cardName;
        itemName         = rewardData.itemName;
        startDate        = rewardData.startDate;
        endDate          = rewardData.endDate;
        itemNames        = rewardData.itemNames == null ? null : rewardData.itemNames.clone();
        editions         = rewardData.editions == null ? null : rewardData.editions.clone();
        colors           = rewardData.colors == null ? null : rewardData.colors.clone();
        rarity           = rewardData.rarity == null ? null : rewardData.rarity.clone();
        subTypes         = rewardData.subTypes == null ? null : rewardData.subTypes.clone();
        cardTypes        = rewardData.cardTypes == null ? null : rewardData.cardTypes.clone();
        superTypes       = rewardData.superTypes == null ? null : rewardData.superTypes.clone();
        manaCosts        = rewardData.manaCosts == null ? null : rewardData.manaCosts.clone();
        keyWords         = rewardData.keyWords == null ? null : rewardData.keyWords.clone();
        colorType        = rewardData.colorType;
        cardText         = rewardData.cardText;
        matchAllSubTypes = rewardData.matchAllSubTypes;
        matchAllColors   = rewardData.matchAllColors;
        cardUnion        = rewardData.cardUnion == null ? null : rewardData.cardUnion.clone();
        rotation         = rewardData.rotation == null ? null : rewardData.rotation.clone();
        deckNeeds        = rewardData.deckNeeds == null ? null : rewardData.deckNeeds.clone();
        cardPack         = rewardData.cardPack;
        sourceDeck       = rewardData.sourceDeck;
        precon           = rewardData.precon;
        commanderPrecon  = rewardData.commanderPrecon;
        cost             = rewardData.cost;
        minDate          = rewardData.minDate;
    }

    private static volatile Iterable<PaperCard> allCards;
    private static volatile Iterable<PaperCard> allEnemyCards;
    // content whose author ignores excluded sets draws from its own pool
    private static volatile Iterable<PaperCard> allCardsWithExcluded;
    private static volatile Iterable<PaperCard> allEnemyCardsWithExcluded;

    static private synchronized void initializeAllCards() {
        boolean lifted = CardDb.areExclusionsLifted();
        if ((lifted ? allCardsWithExcluded : allCards) != null)
            return; // another thread finished first
        ConfigData configData = Config.instance().getConfigData();
        RewardData legals = configData.legalCards;

        List<Predicate<PaperCard>> filters = new ArrayList<>();

        if (legals != null)
            filters.add(new CardUtil.CardPredicate(legals, true));
        
        // Filter out by editions and obtainability
        if (configData.allowedEditions != null && configData.allowedEditions.length > 0)
            filters.add(PaperCardPredicates.printedInAnyEditions(configData.allowedEditions));
        else if (configData.restrictedEditions != null && configData.restrictedEditions.length > 0)
            filters.add(PaperCardPredicates.isObtainableNotRestricted(configData.restrictedEditions));
        else
            filters.add(PaperCardPredicates.isObtainableAnyEdition());

        if (!FModel.getPreferences().getPrefBoolean(FPref.UI_ANTE))
            filters.add(pc -> !pc.getRules().hasKeyword("Remove CARDNAME from your deck before playing if you're not playing for ante."));

        if (!AdventurePlayer.current().isCommanderMode())
            filters.add(pc -> !pc.getRules().getAiHints().getRemNonCommanderDecks());

        filters.add(pc -> !(pc.getRules().isCustom() && pc.getImageKey(false).startsWith(ImageKeys.ADVENTURECARD_PREFIX)));

        Set<String> restrictedCards = new HashSet<>(Arrays.asList(configData.restrictedCards));
        filters.add(pc -> !restrictedCards.contains(pc.getName()));

        Collection<PaperCard> source = CardUtil.getFullCardPool(false);
        if (Config.instance().appliesUserExclusions())
            source = CardUtil.withAllowedPrints(new ArrayList<>(source));

        // Filter out specific cards.
        List<PaperCard> pool = source.stream()
                .filter(IterableUtil.and(filters))
                .collect(Collectors.toList());

        //Filter AI cards for enemies. Evaluated once; a lazy filter re-runs the FlatMC check on every template scan.
        List<PaperCard> enemyPool = new ArrayList<>(pool.size());
        for (PaperCard input : pool) {
            if (input != null && !forge.card.CardAiHints.isRemovedFromAiDecks(input.getRules()))
                enemyPool.add(input);
        }
        // the full pool is assigned last: it being set implies the enemy pool is ready
        if (lifted) {
            allEnemyCardsWithExcluded = enemyPool;
            allCardsWithExcluded = pool;
        } else {
            allEnemyCards = enemyPool;
            allCards = pool;
        }
    }

    static public Iterable<PaperCard> getAllCards() {
        return cardPool(false);
    }

    private static Iterable<PaperCard> cardPool(boolean forEnemy) {
        boolean lifted = CardDb.areExclusionsLifted();
        if ((lifted ? allCardsWithExcluded : allCards) == null)
            initializeAllCards();
        if (lifted)
            return forEnemy ? allEnemyCardsWithExcluded : allCardsWithExcluded;
        return forEnemy ? allEnemyCards : allCards;
    }

    private static boolean rewardChangedByExclusions;
    public static final String IGNORES_EXCLUDED_SETS_TAG = "ignoresExcludedSets";

    public static void invalidateCardPool() {
        allCards = null;
        allEnemyCards = null;
        allCardsWithExcluded = null;
        allEnemyCardsWithExcluded = null;
    }

    public boolean givesOnlyExcludedCards() {
        if (!Config.instance().appliesUserExclusions())
            return false;
        if (editions != null && editions.length > 0) {
            return Arrays.stream(editions).allMatch(Config.instance().getExcludedEditionCodes()::contains);
        }
        Deck deck = deckToCheck();
        if (deck != null)
            return CardUtil.withAllowedPrints(deck.getAllCardsInASinglePool().toFlatList()).isEmpty();
        return false;
    }

    private Deck deckToCheck() {
        if (commanderPrecon != null && !commanderPrecon.isEmpty())
            return FModel.getDecks().getCommanderPrecons().get(commanderPrecon);
        if (sourceDeck != null && !sourceDeck.isEmpty())
            return CardUtil.getDeck(sourceDeck, false, false, "", false, false);
        return null;
    }

    /** True when the player's exclusions leave out some of the cards this reward would give. */
    public boolean losesExcludedCards() {
        if (!Config.instance().appliesUserExclusions())
            return false;
        // a named card's change is recorded as the stock is generated
        if (cardName != null && !cardName.isEmpty())
            return false;
        if (cardUnion != null && Arrays.stream(cardUnion).anyMatch(RewardData::losesExcludedCards))
            return true;
        if (editions != null && editions.length > 0) {
            return Arrays.stream(editions).anyMatch(code -> Config.instance().getExcludedEditionCodes().contains(code)
                    || Config.instance().getPartlyExcludedEditionCodes().contains(code));
        }
        Deck deck = deckToCheck();
        if (deck != null) {
            List<PaperCard> cards = deck.getAllCardsInASinglePool().toFlatList();
            return CardUtil.withAllowedPrints(cards).size() < cards.size();
        }
        return false;
    }

    public Array<Reward> generate(boolean isForEnemy, boolean useSeedlessRandom) {
        return generate(isForEnemy, null, useSeedlessRandom);
    }

    public Array<Reward> generate(boolean isForEnemy, boolean useSeedlessRandom, boolean isNoSell) {
        return generate(isForEnemy, null, useSeedlessRandom, isNoSell);
    }

    public Array<Reward> generate(boolean isForEnemy, Iterable<PaperCard> cards, boolean useSeedlessRandom){
        return generate(isForEnemy, cards, useSeedlessRandom, false);
    }

    public Array<Reward> generate(boolean isForEnemy, Iterable<PaperCard> cards, boolean useSeedlessRandom, boolean isNoSell) {
        Array<Reward> rewards = rollRewards(isForEnemy, cards, useSeedlessRandom, isNoSell);
        // a pack is opened later, away from the dungeon or enemy that gave it, so it carries the lift with it
        if (!isForEnemy && Config.instance().liftsExclusionsLocally()) {
            for (Reward reward : rewards) {
                if (reward.getDeck() != null)
                    reward.getDeck().getTags().add(IGNORES_EXCLUDED_SETS_TAG);
            }
        }
        return rewards;
    }

    private Array<Reward> rollRewards(boolean isForEnemy, Iterable<PaperCard> cards, boolean useSeedlessRandom, boolean isNoSell) {
        boolean allCardVariants = Config.instance().getSettingData().useAllCardVariants;
        Random rewardRandom = useSeedlessRandom ? new Random() : WorldSave.getCurrentSave().getWorld().getRandom();
        //Keep using same generation method for shop rewards, but fully randomize loot drops by not using the instance pre-seeded by the map

        Array<Reward> ret=new Array<>();

        if (probability == 0 || rewardRandom.nextFloat() <= probability) {
            if(type == null || type.isEmpty())
                type="randomCard";
            int maxCount = Math.round(addMaxCount * Current.player().getDifficulty().rewardMaxFactor);
            int addedCount = (maxCount > 0 ? rewardRandom.nextInt(maxCount) : 0);

            switch(type) {
                case "Union":
                    HashSet<PaperCard> pool = new HashSet<>();
                    for (RewardData r : cardUnion) {
                        if (r.cardName != null && !r.cardName.isEmpty() ) {
                            PaperCard pc = resolveNamedCard(r.cardName, r.editions, rewardRandom, allCardVariants);
                            if (pc != null)
                                pool.add(pc);
                        } else if (r.sourceDeck != null && !r.sourceDeck.isEmpty() ) {
                            pool.addAll(CardUtil.withAllowedPrints(CardUtil.getDeck(r.sourceDeck, false, false, "", false, false).getAllCardsInASinglePool().toFlatList()));
                        } else {
                            pool.addAll(CardUtil.getPredicateResult(cardPool(false), r));
                        }
                    }
                    ArrayList<PaperCard> finalPool = new ArrayList<>(pool);

                    if (finalPool.size() > 0){
                        for (int i = 0; i < count; i++) {
                            PaperCard card = finalPool.get(rewardRandom.nextInt(finalPool.size()));
                            if (card != null)
                                ret.add(new Reward(CardUtil.randomVariant(card), isNoSell));
                        }
                    }
                    break;
                case "card":
                case "randomCard":
                    if (cardName != null && !cardName.isEmpty()) {
                        PaperCard template = resolveNamedCard(cardName, editions, rewardRandom, allCardVariants);
                        if (template == null) {
                            System.err.println("Missing card: " + cardName);
                        } else {
                            for (int i = 0; i < count + addedCount; i++)
                                ret.add(new Reward(CardUtil.randomVariant(template), isNoSell));
                        }
                    } else if (sourceDeck != null && !sourceDeck.isEmpty()) {
                        for( PaperCard card : CardUtil.generateCards(CardUtil.getDeck(sourceDeck, false, false, "", false, false).getAllCardsInASinglePool().toFlatList() ,this, count+addedCount, rewardRandom)) {
                            if (card != null)
                                ret.add(new Reward(card, isNoSell));
                        }
                    } else {
                        for (PaperCard card : CardUtil.generateCards(cardPool(isForEnemy),this, count + addedCount, rewardRandom)) {
                            if (card != null)
                                ret.add(new Reward(card, isNoSell));
                        }
                    }
                    break;
                case "item":
                    if(itemNames!=null) {
                        for (int i = 0; i < count + addedCount; i++) {
                            String itemName = itemNames[rewardRandom.nextInt(itemNames.length)];
                            ItemData itemData = ItemListData.getItem(itemName);
                            if (itemData == null)
                                System.err.println("Missing item: " + itemName);
                            else if (Current.player().canObtainItem(itemData))
                                ret.add(new Reward(itemData));
                        }
                    } else if (itemName != null && !itemName.isEmpty()) {
                        for (int i = 0; i < count + addedCount; i++) {
                            ItemData itemData = ItemListData.getItem(itemName);
                            if (itemData == null)
                                System.err.println("Missing item: " + itemName);
                            else if (Current.player().canObtainItem(itemData))
                                ret.add(new Reward(itemData));
                        }
                    }
                    break;
                case "cardPackShop": {
                    if (colors == null) {
                        CardEdition.Collection editions = FModel.getMagicDb().getEditions();
                        Predicate<CardEdition> filter = CardEdition.Predicates.CAN_MAKE_BOOSTER;
                        List<CardEdition> allEditions = new ArrayList<>();
                        StreamUtil.stream(editions)
                            .filter(filter)
                            .filter(CardEdition::hasBoosterTemplate)
                            .forEach(allEditions::add);
                        ConfigData configData = Config.instance().getConfigData();

                        if (this.editions != null && this.editions.length > 0) {
                            Set<String> allowed = new HashSet<>(Arrays.asList(this.editions));
                            allEditions.removeIf(q -> !allowed.contains(q.getCode()));
                            // a shop's own list skips the plane's restrictions, but not the player's
                            if (Config.instance().appliesUserExclusions()) {
                                Set<String> excluded = Config.instance().getExcludedEditionCodes();
                                allEditions.removeIf(q -> excluded.contains(q.getCode()));
                            }
                        } else {
                            for (String restricted : configData.restrictedEditions) {
                                allEditions.removeIf(q -> q.getCode().equals(restricted));
                            }
                            endDate = endDate == 0 ? 9999 : endDate;
                            allEditions.removeIf(q -> q.getDate().getYear()+1900 < startDate || q.getDate().getYear()+1900 > endDate);
                        }
                        for (int i = 0; i < count + addedCount && !allEditions.isEmpty(); i++) {
                            ret.add(new Reward(AdventureEventController.instance().generateBooster(
                                allEditions.get(rewardRandom.nextInt(allEditions.size())).getCode())));
                        }
                    } else {
                        for (int i = 0; i < count + addedCount; i++) {
                            ret.add(new Reward(AdventureEventController.instance().generateBoosterByColor(colors[0])));
                        }
                    }
                    break;
                }
                case "landSketchbookShop":
                    Array<ItemData> sketchbookItems = ItemListData.getSketchBooks();
                    for (int i = sketchbookItems.size - 1; i >= 0; i--) {
                        if (!Current.player().canObtainItem(sketchbookItems.get(i)))
                            sketchbookItems.removeIndex(i);
                    }
                    for (int i = 0; i < count + addedCount && sketchbookItems.size > 0; i++) {
                        int index = rewardRandom.nextInt(sketchbookItems.size);
                        ItemData item = sketchbookItems.get(index);
                        if (item != null) {
                            ret.add(new Reward(item));
                            // Avoid offering the same unique sketchbook twice in one shop stock
                            if (item.unique)
                                sketchbookItems.removeIndex(index);
                        }
                    }
                    break;
                case "cardPack":
                    if (cardPack!=null) {
                        if (isNoSell) {
                            cardPack.getTags().add("noSell");
                        }
                        ret.add(new Reward(cardPack, isNoSell));
                    }
                    break;
                case "deck": {
                    Deck deck = loadRewardDeck();
                    if (deck != null) {
                        if (CardUtil.keepAllowedPrints(deck))
                            rewardChangedByExclusions = true;
                        deck.getTags().add(Reward.DECK_TAG);
                        ret.add(new Reward(deck, isNoSell, cost));
                    }
                    break;
                }
                case "deckCard":
                    if (cards == null)
                        return ret;
                    for (PaperCard card : CardUtil.generateCards(cards,this, count + addedCount + Current.player().bonusDeckCards(), rewardRandom)) {
                        if (card != null)
                            ret.add(new Reward(card, isNoSell));
                    }
                    break;
                case "gold":
                    ret.add(new Reward(count + addedCount));
                    break;
                case "life":
                    ret.add(new Reward(Reward.Type.Life, count + addedCount));
                    break;
                case "mana": //backwards compatibility for reward data
                case "shards":
                    ret.add(new Reward(Reward.Type.Shards, count + addedCount));
                    break;
            }
        }
        return ret;
    }

    private Deck loadRewardDeck() {
        if (precon != null && !precon.isEmpty()) {
            PreconDeck found = QuestController.getPrecons().get(precon);
            if (found != null)
                return (Deck) found.getDeck().copyTo(found.getDeck().getName());
            System.err.println("Missing precon: " + precon);
        } else if (commanderPrecon != null && !commanderPrecon.isEmpty()) {
            Deck found = FModel.getDecks().getCommanderPrecons().get(commanderPrecon);
            if (found != null)
                return (Deck) found.copyTo(found.getName());
            System.err.println("Missing commander precon: " + commanderPrecon);
        } else if (sourceDeck != null && !sourceDeck.isEmpty()) {
            return CardUtil.getDeck(sourceDeck, false, false, "", false, false);
        }
        return null;
    }

    static public List<PaperCard> generateAllCards(Iterable<RewardData> dataList, boolean isForEnemy) {
        return rewardsToCards(generateAll(dataList, isForEnemy));
    }
    static public Iterable<Reward> generateAll(Iterable<RewardData> dataList, boolean isForEnemy) {
        Array<Reward> ret = new Array<Reward>();
        for (RewardData data : dataList)
            ret.addAll(data.generate(isForEnemy, false));
        return ret;
    }
    static public List<PaperCard> rewardsToCards(Iterable<Reward> dataList) {
        ArrayList<PaperCard> ret = new ArrayList<PaperCard>();

        boolean allCardVariants = Config.instance().getSettingData().useAllCardVariants;

        if (allCardVariants) {
            String basicLandEdition = "";
            for (Reward data : dataList) {
                PaperCard card = data.getCard();
                if (card.isVeryBasicLand()) {
                    // ensure that all basic lands share the same edition so the deck doesn't look odd
                    if (basicLandEdition.isEmpty()) {
                        basicLandEdition = card.getEdition();
                    }
                    ret.add(CardUtil.getCardByNameAndEdition(card.getName(), basicLandEdition));
                } else {
                    ret.add(card);
                }
            }
        } else {
            for (Reward data : dataList) {
                ret.add(data.getCard());
            }
        }
        return ret;
    }

    /**
     * Resolve a named card reward, honoring an edition embedded in {@code cardName}
     * (e.g. {@code "Mox Pearl|VMA"}) or an explicit {@code editions} filter.
     */
    private static PaperCard resolveNamedCard(String cardName, String[] editions, Random rewardRandom,
                                              boolean allCardVariants) {
        CardDb.CardRequest request = CardDb.CardRequest.fromString(cardName);
        String edition = request.edition;
        if (edition == null && editions != null && editions.length > 0) {
            edition = editions[rewardRandom.nextInt(editions.length)];
        }
        // reward data may name an edition by its alias, such as CON for Conflux, but prints carry the code
        CardEdition named = StaticData.instance().getEditions().get(edition);
        if (named != null)
            edition = named.getCode();
        PaperCard card = resolveNamedPrint(request, cardName, edition, allCardVariants);
        if (card == null)
            return null;
        PaperCard allowed = CardUtil.allowedPrint(card);
        // an edition excluded whole is already swapped by getCardByNameAndEdition, so compare with the one asked for,
        // leaving aside editions the plane itself rules out or that never held the card
        boolean editionKept = edition == null || !Config.instance().isPlaneEdition(edition)
                || !holdsCard(edition, request.cardName)
                || allowed != null && allowed.getEdition().equals(edition);
        if (allowed == null || !editionKept)
            rewardChangedByExclusions = true;
        return allowed;
    }

    private static boolean holdsCard(String editionCode, String cardName) {
        CardEdition edition = StaticData.instance().getEditions().get(editionCode);
        return edition != null && !edition.getCardInSet(cardName).isEmpty();
    }

    /** Has the next reward screen say that the player's exclusions changed some of its cards. */
    public static void noteRewardChanged() {
        rewardChangedByExclusions = true;
    }

    /** True once after the player's exclusions moved a card reward to another set or left it out. */
    public static boolean takeRewardChangedByExclusions() {
        boolean changed = rewardChangedByExclusions;
        rewardChangedByExclusions = false;
        return changed;
    }

    private static PaperCard resolveNamedPrint(CardDb.CardRequest request, String cardName, String edition,
                                               boolean allCardVariants) {
        if (edition != null) {
            return CardUtil.getCardByNameAndEdition(request.cardName, edition);
        }
        if (allCardVariants) {
            return CardUtil.getCardByName(request.cardName);
        }
        return StaticData.instance().getCommonCards().getCard(cardName);
    }
}
