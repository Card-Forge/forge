package forge;

import forge.card.CardDb;
import forge.card.CardEdition;
import forge.card.CardRarity;
import forge.card.CardRules;
import forge.card.PrintSheet;
import forge.item.*;
import forge.item.generation.BoosterGenerator;
import forge.token.TokenDb;
import forge.util.FileSection;
import forge.util.FileUtil;
import forge.util.ImageUtil;
import forge.util.TextUtil;
import forge.util.ThreadUtil;
import forge.util.storage.IStorage;
import forge.util.storage.StorageBase;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;

import java.io.File;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiPredicate;
import java.util.function.IntConsumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * The class holding game invariants, such as cards, editions, game formats. All that data, which is not supposed to be changed by player
 *
 * @author Max
 */
public class StaticData {
    private final CardStorageReader cardReader;
    private final CardStorageReader customCardReader;
    private final CardStorageReader tokenReader;
    private final String blockDataFolder;
    private final CardDb commonCards;
    private final CardDb variantCards;
    private final TokenDb allTokens;
    private final CardEdition.Collection editions;
    private final Map<String, CardRules> regularRules = new ConcurrentSkipListMap<>(String.CASE_INSENSITIVE_ORDER);
    private final Map<String, CardRules> variantRules = new ConcurrentSkipListMap<>(String.CASE_INSENSITIVE_ORDER);
    private final Set<String> placeholderFacesInProgress = new HashSet<>();
    private final Set<String> missingLazyCards = new HashSet<>();
    private Map<String, String> flavorNamedCards;
    private Map<String, Set<String>> printTagGroups;
    private final Object lazyLoadLock = new Object();
    private int lazyLoadDepth = 0;
    private volatile boolean allCardsLoaded = false;

    private Predicate<PaperCard> standardPredicate;
    private Predicate<PaperCard> brawlPredicate;
    private Predicate<PaperCard> duelCommanderPredicate;
    private Predicate<CardRules> duelCommanderCommanderPredicate;
    private Predicate<CardRules> duelCommanderCompanionPredicate;
    private Predicate<PaperCard> pioneerPredicate;
    private Predicate<PaperCard> modernPredicate;
    private Predicate<PaperCard> commanderPredicate;
    private Predicate<PaperCard> oathbreakerPredicate;

    private boolean filteredHandsEnabled = false;

    private MulliganDefs.MulliganRule mulliganRule = MulliganDefs.getDefaultRule();

    private boolean allowCustomCardsInDecksConformance;
    private boolean enableSmartCardArtSelection;
    private final boolean enableUnknownCards;

    private boolean sourceImageForClone;

    // Loaded lazily:
    private IStorage<SealedTemplate> boosters;
    private IStorage<SealedTemplate> specialBoosters;
    private IStorage<SealedTemplate> tournaments;
    private IStorage<FatPack.Template> fatPacks;
    private IStorage<BoosterBox.Template> boosterBoxes;
    private IStorage<PrintSheet> printSheets, printSheetsWithHidden;
    private final Map<String, List<String>> setLookup = new HashMap<>();

    private static StaticData lastInstance = null;

    public StaticData(CardStorageReader cardReader, CardStorageReader customCardReader, String editionFolder, String customEditionsFolder, String blockDataFolder, String cardArtPreference, boolean enableUnknownCards) {
        this(cardReader, null, customCardReader, null, editionFolder, customEditionsFolder, blockDataFolder, "", cardArtPreference, enableUnknownCards, false, false, null, null);
    }
    public StaticData(CardStorageReader cardReader, CardStorageReader tokenReader, CardStorageReader customCardReader, CardStorageReader customTokenReader, String editionFolder, String customEditionsFolder, String blockDataFolder, String setLookupFolder, String cardArtPreference, boolean enableUnknownCards, boolean allowCustomCardsInDecksConformance, boolean enableSmartCardArtSelection) {
        this(cardReader, tokenReader, customCardReader, customTokenReader, editionFolder, customEditionsFolder, blockDataFolder, setLookupFolder, cardArtPreference, enableUnknownCards, allowCustomCardsInDecksConformance, enableSmartCardArtSelection, null, null);
    }
    public StaticData(CardStorageReader cardReader, CardStorageReader tokenReader, CardStorageReader customCardReader, CardStorageReader customTokenReader, String editionFolder, String customEditionsFolder, String blockDataFolder, String setLookupFolder, String cardArtPreference, boolean enableUnknownCards, boolean allowCustomCardsInDecksConformance, boolean enableSmartCardArtSelection, BiPredicate<String, String> preferredLanguageAvailability, BiPredicate<CardEdition, String> printExclusion) {
        this.cardReader = cardReader;
        this.customCardReader = customCardReader;
        this.tokenReader = tokenReader;
        this.editions = new CardEdition.Collection(new CardEdition.Reader(new File(editionFolder)));
        loadPrintTagGroups(new File(blockDataFolder, "printtag_groups.txt"));
        editions.loadPrintTags(new File(blockDataFolder, "printtags.txt"));
        this.blockDataFolder = blockDataFolder;
        this.allowCustomCardsInDecksConformance = allowCustomCardsInDecksConformance;
        this.enableSmartCardArtSelection = enableSmartCardArtSelection;
        this.enableUnknownCards = enableUnknownCards;
        lastInstance = this;

        editions.append(new CardEdition.Collection(new CardEdition.Reader(new File(customEditionsFolder), true)));
        // a player's own tags sit beside their custom editions, so they survive updates and can tag those editions
        loadPrintTagGroups(new File(new File(customEditionsFolder).getParentFile(), "printtag_groups.txt"));
        editions.loadPrintTags(new File(new File(customEditionsFolder).getParentFile(), "printtags.txt"));

        {
            for (CardRules card : cardReader.loadCards()) {
                if (null == card) continue;

                final String cardName = card.getPreInitName();

                if (card.isVariant()) {
                    variantRules.put(cardName, card);
                } else {
                    regularRules.put(cardName, card);
                }
            }
            loadCustomCards();

            commonCards = new CardDb(regularRules, editions);
            variantCards = new CardDb(variantRules, editions);

            commonCards.setCardArtPreference(cardArtPreference);
            variantCards.setCardArtPreference(cardArtPreference);
            commonCards.setPreferredLanguageAvailability(preferredLanguageAvailability);
            variantCards.setPreferredLanguageAvailability(preferredLanguageAvailability);
            commonCards.setPrintExclusion(printExclusion);
            variantCards.setPrintExclusion(printExclusion);

            //must initialize after establish field values for the sake of card image logic
            commonCards.initialize(false, false, enableUnknownCards);
            variantCards.initialize(false, false, enableUnknownCards);
        }

        if (this.tokenReader != null) {
            final Map<String, CardRules> tokens = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

            for (CardRules card : this.tokenReader.loadCards()) {
                if (null == card) continue;
                tokens.put(card.getNormalizedName(), card);
            }
            if (customTokenReader != null){
                for (CardRules card : customTokenReader.loadCards()){
                    if (null == card) continue;
                    card.setCustom();
                    tokens.put(card.getNormalizedName(), card);
                }
            }
            allTokens = new TokenDb(tokens, editions);
        } else {
            allTokens = null;
        }

        //initialize setLookup
        if (FileUtil.isDirectoryWithFiles(setLookupFolder)){
            for (File f : Objects.requireNonNull(new File(setLookupFolder).listFiles())){
                if (f.isFile()) {
                    setLookup.put(f.getName().replace(".txt",""), FileUtil.readFile(f));
                }
            }
        }
    }

    public static StaticData instance() {
        return lastInstance;
    }

    public Map<String, List<String>> getSetLookup() {
        return setLookup;
    }

    public final CardEdition.Collection getEditions() {
        return this.editions;
    }

    private List<CardEdition> sortedEditions;
    public final List<CardEdition> getSortedEditions() {
        if (sortedEditions == null) {
            sortedEditions = new ArrayList<>();
            for (CardEdition set : editions) {
                sortedEditions.add(set);
            }
            Collections.sort(sortedEditions);
            Collections.reverse(sortedEditions); //put newer sets at the top
        }
        return sortedEditions;
    }

    private TreeMap<CardEdition.Type, List<CardEdition>> editionsTypeMap;
    public final Map<CardEdition.Type, List<CardEdition>> getEditionsTypeMap() {
        if (editionsTypeMap == null) {
            editionsTypeMap = new TreeMap<>();
            for (CardEdition.Type editionType : CardEdition.Type.values()) {
                editionsTypeMap.put(editionType, new ArrayList<>());
            }
            for (CardEdition edition : this.getSortedEditions()) {
                CardEdition.Type key = edition.getType();
                List<CardEdition> editionsOfType = editionsTypeMap.get(key);
                editionsOfType.add(edition);
            }
        }
        return editionsTypeMap;
    }

    public CardEdition getCardEdition(String setCode) {
        if (CardEdition.UNKNOWN_CODE.equals(setCode)) {
            return CardEdition.UNKNOWN;
        }
        CardEdition edition = this.editions.get(setCode);
        return edition;
    }

    public PaperCard getOrLoadCommonCard(String cardName, String setCode, int artIndex, boolean foil) {
        PaperCard card = commonCards.getCard(cardName, setCode, artIndex);
        if (card == null) {
            attemptToLoadCard(cardName, setCode);
            card = commonCards.getCard(cardName, setCode, artIndex);
        }
        if (card == null)
            card = commonCards.getCard(cardName, setCode);
        if (card == null)
            return null;
        return foil ? card.getFoiled() : card;
    }

    public PaperCard getOrLoadCard(String cardName, String setCode, int artIndex, boolean foil) {
        Map<String, CardDb> databases = getAvailableDatabases();
        PaperCard card = null;
        for (CardDb db : this.getAvailableDatabases().values()) {
            card = db.getCard(cardName, setCode, artIndex);
            if (card != null)
                break;
        }
        if (card == null) {
            attemptToLoadCard(cardName, setCode);
            for (CardDb db : this.getAvailableDatabases().values()) {
                card = db.getCard(cardName, setCode, artIndex);
                if (card != null)
                    break;
            }
        }
        if (card == null) {
            for (CardDb db : this.getAvailableDatabases().values()) {
                card = db.getCard(cardName, setCode);
                if (card != null)
                    break;
            }
        }
        if (card == null)
            return null;
        return foil ? card.getFoiled() : card;
    }

    public void attemptToLoadCard(String cardName) {
        this.attemptToLoadCard(cardName, null);
    }

    public void ensureAllCardsLoaded() {
        if (allCardsLoaded || !cardReader.isLoadingCardsLazily()) {
            return;
        }
        synchronized (lazyLoadLock) {
            if (allCardsLoaded) {
                return;
            }
            System.out.println("Lazy card database: loading all remaining cards");
            lazyLoadDepth++;
            try {
                final List<CardRules> deferred = new ArrayList<>();
                for (CardRules rules : cardReader.readAllCards()) {
                    if (rules == null) {
                        continue;
                    }
                    if (!rules.getPlaceholderFaceNames().isEmpty()) {
                        deferred.add(rules);
                        continue;
                    }
                    loadAllCardsEntry(rules);
                }
                for (CardRules rules : deferred) {
                    loadAllCardsEntry(rules);
                }
                commonCards.addUnassignedCardPrints(enableUnknownCards);
                variantCards.addUnassignedCardPrints(enableUnknownCards);
            } finally {
                lazyLoadDepth--;
            }
            allCardsLoaded = true;
        }
    }

    private void loadAllCardsEntry(CardRules rules) {
        final String cardName = rules.getPreInitName();
        if (commonCards.getRules(cardName, false) != null || variantCards.getRules(cardName, false) != null) {
            return;
        }
        if (rules.isVariant()) {
            variantCards.loadCard(cardName, null, rules);
        } else {
            commonCards.loadCard(cardName, null, rules);
        }
    }

    private void loadCustomCards() {
        if (customCardReader == null) {
            return;
        }
        for (CardRules card : customCardReader.loadCards()) {
            if (null == card) continue;

            final String cardName = card.getName();
            card.setCustom();
            if (card.isVariant()) { //Append loaded custom cards to the respective list.
                variantRules.put(cardName, card);
            } else {
                regularRules.put(cardName, card);
            }
        }
    }

    // Only safe while no game is reading the card dbs; callers guarantee quiescence.
    public void resetLazyLoadedCards() {
        if (!cardReader.isLoadingCardsLazily()) {
            return;
        }
        synchronized (lazyLoadLock) {
            commonCards.clearLoadedCards();
            variantCards.clearLoadedCards();
            missingLazyCards.clear();
            allCardsLoaded = false;
            if (customCardReader != null) {
                lazyLoadDepth++;
                try {
                    loadCustomCards();
                    commonCards.initialize(false, false, enableUnknownCards);
                    variantCards.initialize(false, false, enableUnknownCards);
                } finally {
                    lazyLoadDepth--;
                }
            }
        }
    }

    public boolean lazyLoadCard(String cardName, String setCode) {
        if (cardName == null || cardName.isEmpty() || !cardReader.isLoadingCardsLazily()) {
            return false;
        }
        synchronized (lazyLoadLock) {
            if (lazyLoadDepth > 0) {
                return false;
            }
            final String key = cardName.toLowerCase(Locale.ROOT);
            if (missingLazyCards.contains(key)) {
                return false;
            }
            attemptToLoadCard(cardName, setCode);
            lazyLoadDepth++;
            try {
                if (commonCards.getRules(cardName, true) != null || variantCards.getRules(cardName, true) != null) {
                    return true;
                }
                missingLazyCards.add(key);
                return false;
            } finally {
                lazyLoadDepth--;
            }
        }
    }
    public void attemptToLoadCard(String cardName, String setCode) {
        synchronized (lazyLoadLock) {
            lazyLoadDepth++;
            try {
                attemptToLoadCardInner(cardName, setCode);
            } finally {
                lazyLoadDepth--;
            }
        }
    }

    /** Real card names by the flavor names that editions give them, which no card script holds. */
    private Map<String, String> getFlavorNamedCards() {
        if (flavorNamedCards == null) {
            flavorNamedCards = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            for (CardEdition edition : editions) {
                for (CardEdition.EditionEntry entry : edition.getAllCardsInSet()) {
                    final String flavorName = entry.getFlavorName();
                    if (flavorName == null) {
                        continue;
                    }
                    flavorNamedCards.put(StringUtils.stripAccents(flavorName), entry.name());
                    for (String faceName : flavorName.split("\\s*//\\s*")) {
                        flavorNamedCards.put(StringUtils.stripAccents(faceName), entry.name());
                    }
                }
            }
        }
        return flavorNamedCards;
    }

    private void loadPrintTagGroups(File file) {
        if (this.printTagGroups == null) {
            this.printTagGroups = new HashMap<>();
        }
        Map<String, List<String>> groups = FileSection.parseSections(FileUtil.readFile(file));
        for (String group: groups.keySet()) {
            this.printTagGroups.computeIfAbsent(group, k -> new LinkedHashSet<>());
            this.printTagGroups.get(group).addAll(groups.get(group));
        }
    }

    public Set<String> getTagsOfGroup(String group) {
        return this.printTagGroups.get(group);
    }

    private CardRules getOrReadRules(String cardName) {
        CardRules rules = commonCards.getRules(cardName, true);
        if (rules == null) {
            rules = variantCards.getRules(cardName, true);
        }
        return rules != null ? rules : cardReader.attemptToLoadCard(cardName);
    }

    private void attemptToLoadCardInner(String cardName, String setCode) {
        CardRules rules = getOrReadRules(cardName);
        if (rules == null && cardReader.isLoadingCardsLazily()) {
            cardName = getFlavorNamedCards().get(StringUtils.stripAccents(cardName));
            if (cardName == null) {
                return;
            }
            // Loading every edition registers the flavor name, whichever set was asked for
            setCode = null;
            rules = getOrReadRules(cardName);
        }
        if (rules == null) {
            return;
        }
        for (String faceName : rules.getPlaceholderFaceNames()) {
            if (placeholderFacesInProgress.add(faceName)) {
                try {
                    attemptToLoadCard(faceName, null);
                } finally {
                    placeholderFacesInProgress.remove(faceName);
                }
            }
        }
        if (rules.isVariant()) {
            variantCards.loadCard(cardName, setCode, rules);
        } else {
            commonCards.loadCard(cardName, setCode, rules);
        }
    }

    /**
     * Retrieve a PaperCard by looking at all available card databases for any matching print.
     * @param cardName The name of the card
     * @return PaperCard instance found in one of the available CardDb databases, or <code>null</code> if not found.
     */
    public PaperCard fetchCard(final String cardName) {
        return fetchCard(cardName, null, null);
    }

    /**
     * Retrieve a PaperCard by looking at all available card databases;
     * @param cardName The name of the card
     * @param setCode The card Edition code
     * @param collectorNumber Card's collector Number
     * @return PaperCard instance found in one of the available CardDb databases, or <code>null</code> if not found.
     */
    public PaperCard fetchCard(final String cardName, final String setCode, final String collectorNumber) {
        PaperCard card = null;
        for (CardDb db : this.getAvailableDatabases().values()) {
            card = db.getCard(cardName, setCode, collectorNumber);
            if (card != null)
                break;
        }
        return card;
    }

    /**
     * Attempt to retrieve a Card from a target Card Edition if found in any available card database.
     * Note: Collector Number and Art Index will be used in a mutual exclusive fashion, that is:
     * collector number will be tried first, and then artIndex will be used in alternative.
     * If neither of those would correspond to any card in the database (due to incorrect value), the method will
     * always attempt a last try by just using card name and set.
     * @param cardName Card Name
     * @param edition CardEdition instance to fetch the card from.
     * @param collectorNumber Card Collector Number.
     * @param artIndex Card Art Index. This value will not be considered if it exceeds the Maximum Art Index value
     *                 supported for the given card in the target Card Edition.
     * @param isFoil Flag determining whether requested card should be foil or not.
     * @return <code>null</code> if no card can be found with the given search parameters.
     */
    public PaperCard getCardFromSet(final String cardName, final CardEdition edition,
                                    final String collectorNumber, final int artIndex, boolean isFoil) {
        CardDb.CardRequest cr = CardDb.CardRequest.fromString(cardName);  // accounts for any foil request ending with+
        cr.isFoil = cr.isFoil || isFoil;
        CardDb targetDb = this.matchTargetCardDb(cr.cardName);
        if (targetDb == null)
            return null;
        // Try with collector number first
        PaperCard result = targetDb.getCardFromSet(cardName, edition, collectorNumber, cr.isFoil);
        if (result == null && !collectorNumber.equals(IPaperCard.NO_COLLECTOR_NUMBER)) {
            if (artIndex != IPaperCard.NO_ART_INDEX) {
                // So here we know cardName exists (checked before invoking this method)
                // and also a Collector Number was specified.
                // The only case we would reach this point is either due to a wrong edition-card match
                // (later resulting in Unknown card - e.g. "Counterspell|FEM") or due to the fact that
                // art Index was specified instead of collector number! Let's give it a go with that
                // but only if artIndex is not NO_ART_INDEX (e.g. collectorNumber = "*32")
                int maxArtForCard = targetDb.getMaxArtIndex(cardName);
                if (artIndex <= maxArtForCard) {
                    // if collNr was "78", it's hardly an artIndex. It was just the wrong collNr for the requested card
                    result = targetDb.getCardFromSet(cardName, edition, artIndex, cr.isFoil);
                }
            }
            if (result == null) {
                // Last chance, try without collector number and see if any match is found
                result = targetDb.getCardFromSet(cardName, edition, cr.isFoil);
            }
        }
        return result;
    }

    /**
     * Retrieves a card from supportedEditions considering current default Card Art Preference,
     * and any possible constraint imposed on Game format (allowed sets) or edition release date.
     * @param cardName Name of the card to match
     * @param isFoil Whether the requested card should be foil.
     * @param artPreference The Card Art Preference to use
     * @param allowedSetCodes List of allowed set codes (if any)
     * @param releasedBefore Any constraint on release date for matched editions. If passed,
     *                       only sets released before the given date (if any) will be considered.
     * @return PaperCard matched in any available dataset, <code>null</code> if no card is found.
     */
    public PaperCard getCardFromSupportedEditions(final String cardName, boolean isFoil,
                                                  CardDb.CardArtPreference artPreference,
                                                  List<String> allowedSetCodes, Date releasedBefore) {
        CardDb.CardRequest cr = CardDb.CardRequest.fromString(cardName);  // accounts for any foil request ending with+
        isFoil = cr.isFoil || isFoil;
        CardDb targetDb = this.matchTargetCardDb(cr.cardName);
        if (targetDb == null)
            return null;
        Predicate<PaperCard> filter = null;
        if (allowedSetCodes != null)
            filter = (Predicate<PaperCard>) targetDb.isLegal(allowedSetCodes);
        PaperCard result;
        String cardRequest = CardDb.CardRequest.compose(cardName, isFoil);
        if (releasedBefore != null) {
            result = targetDb.getCardFromEditionsReleasedBefore(cardRequest, artPreference, releasedBefore, filter);
            if (result == null)
                result = targetDb.getCardFromEditions(cardRequest, artPreference, filter);
        } else
            result = targetDb.getCardFromEditions(cardRequest, artPreference, filter);
        return result;
    }

    private CardDb matchTargetCardDb(final String cardName) {
        // NOTE: any foil request in cardName is NOT taken into account here.
        // It's a private method, so it's a fair assumption.
        for (CardDb targetDb : this.getAvailableDatabases().values()){
            if (targetDb.contains(cardName))
                return targetDb;
        }
        return null;
    }

    /**
     * Determines whether the input String corresponds to an MTG Card Name (in any available card database)
     * @param cardName Name of the Card to verify (CASE SENSITIVE)
     * @return True if a card with the given input string can be found. False otherwise.
     */
    public boolean isMTGCard(final String cardName) {
        if (cardName == null || cardName.trim().length() == 0)
            return false;
        CardDb.CardRequest cr = CardDb.CardRequest.fromString(cardName);  // accounts for any foil request ending with +
        return this.commonCards.contains(cr.cardName) || this.variantCards.contains(cr.cardName);
    }

    /** @return {@link forge.util.storage.IStorage}<{@link forge.item.SealedTemplate}> */
    public final IStorage<SealedTemplate> getTournamentPacks() {
        if (tournaments == null)
            tournaments = new StorageBase<>("Starter sets", new SealedTemplate.Reader(new File(blockDataFolder, "starters.txt")));
        return tournaments;
    }

    /** @return {@link forge.util.storage.IStorage}<{@link forge.item.SealedTemplate}> */
    public final IStorage<SealedTemplate> getBoosters() {
        if (boosters == null)
            boosters = new StorageBase<>("Boosters", editions.getBoosterGenerator());
        return boosters;
    }

    public final IStorage<SealedTemplate> getSpecialBoosters() {
        if (specialBoosters == null)
            specialBoosters = new StorageBase<>("Special boosters", new SealedTemplate.Reader(new File(blockDataFolder, "boosters-special.txt")));
        return specialBoosters;
    }

    public IStorage<PrintSheet> getPrintSheets() {
        // a sheet leaves out the cards hidden when it is built, so content that lifts exclusions keeps its own sheets
        if (CardDb.areExclusionsLifted()) {
            if (printSheetsWithHidden == null)
                printSheetsWithHidden = PrintSheet.initializePrintSheets(new File(blockDataFolder, "printsheets.txt"), getEditions());
            return printSheetsWithHidden;
        }
        if (printSheets == null)
            printSheets = PrintSheet.initializePrintSheets(new File(blockDataFolder, "printsheets.txt"), getEditions());
        return printSheets;
    }

    public CardDb getCommonCards() {
        return commonCards;
    }

    public CardDb getVariantCards() {
        return variantCards;
    }

    public Map<String, CardDb> getAvailableDatabases(){
        Map<String, CardDb> databases = new LinkedHashMap<>();  // to process dbs in this exact order
        databases.put("Common", commonCards);
        databases.put("Variant", variantCards);
        return databases;
    }

    public TokenDb getAllTokens() { return allTokens; }

    public boolean allowCustomCardsInDecksConformance() {
        return this.allowCustomCardsInDecksConformance;
    }
    public void setAllowCustomCardsInDecksConformance(boolean allowCustomCardsInDecksConformance) {
        this.allowCustomCardsInDecksConformance = allowCustomCardsInDecksConformance;
    }

    public void setStandardPredicate(Predicate<PaperCard> standardPredicate) { this.standardPredicate = standardPredicate; }

    public void setPioneerPredicate(Predicate<PaperCard> pioneerPredicate) { this.pioneerPredicate = pioneerPredicate; }

    public void setModernPredicate(Predicate<PaperCard> modernPredicate) { this.modernPredicate = modernPredicate; }

    public void setCommanderPredicate(Predicate<PaperCard> commanderPredicate) { this.commanderPredicate = commanderPredicate; }

    public void setOathbreakerPredicate(Predicate<PaperCard> oathbreakerPredicate) { this.oathbreakerPredicate = oathbreakerPredicate; }

    public void setBrawlPredicate(Predicate<PaperCard> brawlPredicate) { this.brawlPredicate = brawlPredicate; }

    public void setDuelCommanderPredicate(Predicate<PaperCard> duelCommanderPredicate) { this.duelCommanderPredicate = duelCommanderPredicate; }

    public void setDuelCommanderCommanderPredicate(Predicate<CardRules> duelCommanderCommanderPredicate) { this.duelCommanderCommanderPredicate = duelCommanderCommanderPredicate; }

    public void setDuelCommanderCompanionPredicate(Predicate<CardRules> duelCommanderCompanionPredicate) { this.duelCommanderCompanionPredicate = duelCommanderCompanionPredicate; }

    public Predicate<PaperCard> getStandardPredicate() { return standardPredicate; }

    public Predicate<PaperCard> getPioneerPredicate() { return pioneerPredicate; }

    public Predicate<PaperCard> getModernPredicate() { return modernPredicate; }

    public Predicate<PaperCard> getCommanderPredicate() { return commanderPredicate; }

    public Predicate<PaperCard> getOathbreakerPredicate() { return oathbreakerPredicate; }

    public Predicate<PaperCard> getBrawlPredicate() { return brawlPredicate; }

    public Predicate<PaperCard> getDuelCommanderPredicate() { return duelCommanderPredicate; }

    /** Whether a card that is legal in a Duel Commander deck may also be its commander. */
    public Predicate<CardRules> getDuelCommanderCommanderPredicate() { return duelCommanderCommanderPredicate; }

    /** Whether a card that is legal in a Duel Commander deck may also be its companion. */
    public Predicate<CardRules> getDuelCommanderCompanionPredicate() { return duelCommanderCompanionPredicate; }

    /**
     * Get an alternative card print for the given card wrt. the input setReleaseDate.
     * The reference release date will be used to retrieve the alternative art, according
     * to the Card Art Preference settings.
     *
     * Note: if input card is Foil, and an alternative card art is found, it will be returned foil too!
     *
     * @param card Input Reference Card
     * @param setReleaseDate reference set release date
     * @return Alternative Card Art (from a different edition) of input card, or null if not found.
     */
    public PaperCard getAlternativeCardPrint(PaperCard card, final Date setReleaseDate) {
        boolean isCardArtPreferenceLatestArt = this.cardArtPreferenceIsLatest();
        boolean cardArtPreferenceHasFilter = this.isCoreExpansionOnlyFilterSet();
        return this.getAlternativeCardPrint(card, setReleaseDate, isCardArtPreferenceLatestArt,
                                            cardArtPreferenceHasFilter, null);
    }

    /**
     * Retrieve an alternative card print for a given card, and the input reference set release date.
     * The <code>setReleaseDate</code> will be used depending on the desired Card Art Preference policy to apply
     * when looking for alternative card, namely <code>Latest Art</code> and <i>with</i> or <i>without</i> filters
     * on editions.
     *
     * In more details:
     * - If card art preference is Latest Art first, the alternative card print will be chosen from
     * the first edition that has been released **after** the reference date.
     * - Conversely, if card art preference is Original Art first, the alternative card print will be
     * chosen from the first edition that has been released **before** the reference date.
     *
     * The rationale behind this strategy is to select an alternative card print from the lower-bound extreme
     * (upper-bound extreme) among the latest (original) editions where the card can be found.
     *
     * @param card  The instance of <code>PaperCard</code> to look for an alternative print
     * @param setReleaseDate  The reference release date used to control the search for alternative card print.
     *                        The chose candidate will be gathered from an edition printed before (upper bound) or
     *                        after (lower bound) the reference set release date.
     * @param isCardArtPreferenceLatestArt  Determines whether "Latest Art" Card Art preference should be used
     *                                      when looking for an alternative candidate print.
     * @param cardArtPreferenceHasFilter    Determines whether the search should only consider
     *                                      Core, Expansions, or Reprints sets when looking for alternative candidates.
     * @return  an instance of <code>PaperCard</code> that is the selected alternative candidate, or <code>null</code>
     * if None could be found.
     */
    public PaperCard getAlternativeCardPrint(PaperCard card, Date setReleaseDate,
                                             boolean isCardArtPreferenceLatestArt,
                                             boolean cardArtPreferenceHasFilter, List<String> allowedSetCodes) {
        Date searchReferenceDate = getReferenceDate(setReleaseDate, isCardArtPreferenceLatestArt);
        CardDb.CardArtPreference searchCardArtStrategy = getSearchStrategyForAlternativeCardArt(isCardArtPreferenceLatestArt,
                                                                          cardArtPreferenceHasFilter);
        return searchAlternativeCardCandidate(card, isCardArtPreferenceLatestArt, searchReferenceDate,
                                              searchCardArtStrategy, allowedSetCodes);
    }

    /**
     * This method extends the default <code>getAlternativeCardPrint</code> with extra settings to be used for
     * alternative card print.
     *
     * <p>
     * These options for Alternative Card Print make sense as part of the harmonisation/theme-matching process for
     * cards in Deck Sections (i.e. CardPool). In fact, the values of the provided flags for alternative print
     * for a single card will be determined according to whole card pool (Deck section) the card appears in.
     *
     * @param card  The instance of <code>PaperCard</code> to look for an alternative print
     * @param setReleaseDate  The reference release date used to control the search for alternative card print.
     *                        The chose candidate will be gathered from an edition printed before (upper bound) or
     *                        after (lower bound) the reference set release date.
     * @param isCardArtPreferenceLatestArt  Determines whether or not "Latest Art" Card Art preference should be used
     *                                      when looking for an alternative candidate print.
     * @param cardArtPreferenceHasFilter    Determines whether or not the search should only consider
     *                                      Core, Expansions, or Reprints sets when looking for alternative candidates.
     * @param preferCandidatesFromExpansionSets Whenever the selected Card Art Preference has filter, try to get
     *                                          prefer candidates from Expansion Sets over those in Core or Reprint
     *                                          Editions (whenever possible)
     *                                          e.g. Necropotence from Ice Age rather than 5th Edition (w/ Latest=false)
     * @param preferModernFrame  If True, Modern Card Frame will be preferred over Old Frames.
     * @return an instance of <code>PaperCard</code> that is the selected alternative candidate, or <code>null</code>
     *          if None could be found.
     */
    public PaperCard getAlternativeCardPrint(PaperCard card, Date setReleaseDate, boolean isCardArtPreferenceLatestArt,
                                             boolean cardArtPreferenceHasFilter,
                                             boolean preferCandidatesFromExpansionSets, boolean preferModernFrame) {
        return getAlternativeCardPrint(card, setReleaseDate, isCardArtPreferenceLatestArt, cardArtPreferenceHasFilter,
                                        preferCandidatesFromExpansionSets, preferModernFrame, null);
    }

    /**
     * This method extends the default <code>getAlternativeCardPrint</code> with extra settings to be used for
     * alternative card print.
     *
     * <p>
     * These options for Alternative Card Print make sense as part of the harmonisation/theme-matching process for
     * cards in Deck Sections (i.e. CardPool). In fact, the values of the provided flags for alternative print
     * for a single card will be determined according to whole card pool (Deck section) the card appears in.
     *
     * @param card  The instance of <code>PaperCard</code> to look for an alternative print
     * @param setReleaseDate  The reference release date used to control the search for alternative card print.
     *                        The chose candidate will be gathered from an edition printed before (upper bound) or
     *                        after (lower bound) the reference set release date.
     * @param isCardArtPreferenceLatestArt  Determines whether or not "Latest Art" Card Art preference should be used
     *                                      when looking for an alternative candidate print.
     * @param cardArtPreferenceHasFilter    Determines whether or not the search should only consider
     *                                      Core, Expansions, or Reprints sets when looking for alternative candidates.
     * @param preferCandidatesFromExpansionSets Whenever the selected Card Art Preference has filter, try to get
     *                                          prefer candidates from Expansion Sets over those in Core or Reprint
     *                                          Editions (whenever possible)
     *                                          e.g. Necropotence from Ice Age rather than 5th Edition (w/ Latest=false)
     * @param preferModernFrame  If True, Modern Card Frame will be preferred over Old Frames.
     * @param allowedSetCodes The list of the allowed set codes to consider when looking for alternative card art
     *                        candidates. If the list is not null and not empty, will be used in combination with the
     *                        <code>isLegal</code> predicate.
     * @return an instance of <code>PaperCard</code> that is the selected alternative candidate, or <code>null</code>
     *          if None could be found.
     */
    public PaperCard getAlternativeCardPrint(PaperCard card, Date setReleaseDate, boolean isCardArtPreferenceLatestArt,
                                             boolean cardArtPreferenceHasFilter,
                                             boolean preferCandidatesFromExpansionSets, boolean preferModernFrame,
                                             List<String> allowedSetCodes){
        return getAlternativeCardPrint(card, setReleaseDate, isCardArtPreferenceLatestArt, cardArtPreferenceHasFilter,
                                       preferCandidatesFromExpansionSets, preferModernFrame, allowedSetCodes, null);
    }

    /**
     * Same as the other <code>getAlternativeCardPrint</code> flavours, but also takes into account the
     * dominant card border of the deck section.
     *
     * @param preferredBorder  If <code>BLACK</code> (or <code>WHITE</code>), the returned print will have that border
     *                         whenever the card has any print with it (among the allowed ones): the print
     *                         closest in time to the reference release date is used. If no print with that
     *                         border exists, the print selected by the usual rules is returned. Null disables this.
     */
    public PaperCard getAlternativeCardPrint(PaperCard card, Date setReleaseDate, boolean isCardArtPreferenceLatestArt,
                                             boolean cardArtPreferenceHasFilter,
                                             boolean preferCandidatesFromExpansionSets, boolean preferModernFrame,
                                             List<String> allowedSetCodes, CardEdition.BorderColor preferredBorder){
        if (card.getRules().getType().isBasicLand()) {
            /* Basic lands: use the print from the edition closest to the pivot (the pivot edition itself
               when it has that basic land), so lands match the release / block of the rest of the deck. */
            PaperCard basic = findClosestBasicLandPrint(card, setReleaseDate, isCardArtPreferenceLatestArt,
                    cardArtPreferenceHasFilter, allowedSetCodes, preferredBorder);
            if (basic != null)
                return basic;
        }
        PaperCard altCard = this.getAlternativeCardPrintByDate(card, setReleaseDate, isCardArtPreferenceLatestArt,
                cardArtPreferenceHasFilter, preferCandidatesFromExpansionSets, preferModernFrame, allowedSetCodes);
        if (preferredBorder == null)
            return altCard;
        PaperCard current = altCard != null ? altCard : card;
        if (hasBorder(current, preferredBorder))
            return altCard;
        PaperCard withBorder = findClosestPrintWithBorder(card, setReleaseDate, preferredBorder,
                isCardArtPreferenceLatestArt, cardArtPreferenceHasFilter, allowedSetCodes);
        if (withBorder == null && isStrictBlackBorder(preferredBorder) && allowedSetCodes != null
                && !allowedSetCodes.isEmpty())
            // e.g. Modern: the Urza lands exist only as 8ED/9ED (white) inside the format's sets. Deck legality
            // is checked on the card, not on the print, so a black-bordered print from any set is fine.
            withBorder = findClosestPrintWithBorder(card, setReleaseDate, preferredBorder,
                    isCardArtPreferenceLatestArt, cardArtPreferenceHasFilter, null);
        if (withBorder == null)
            return altCard;
        // Only switch to the matching border when that print is not too far from the deck's era;
        // otherwise a print from a far-away era would look just as out of place as the wrong border.
        // Exception: with an explicit "Black Border" Card Art Preference the border is a hard requirement,
        // not a nicety, so the distance limit does not apply.
        if (isStrictBlackBorder(preferredBorder)
                || distanceToDate(withBorder, setReleaseDate) <= MAX_BORDER_MATCH_DISTANCE_MS
                || distanceToDate(withBorder, setReleaseDate) <= distanceToDate(current, setReleaseDate))
            return withBorder;
        return altCard;
    }

    /** True when the user chose a Black Border Card Art Preference and black is the border being enforced. */
    private boolean isStrictBlackBorder(CardEdition.BorderColor preferredBorder) {
        return preferredBorder == CardEdition.BorderColor.BLACK && cardArtPreferenceIsBlackBorder();
    }

    /** Max distance (about 4 years) from the deck's pivot edition for a print chosen only to match the border. */
    private static final long MAX_BORDER_MATCH_DISTANCE_MS = 4L * 365L * 24L * 3600L * 1000L;

    private long distanceToDate(PaperCard card, Date referenceDate) {
        CardEdition ed = editions.get(card.getEdition());
        if (ed == null || ed.getDate() == null)
            return Long.MAX_VALUE;
        return Math.abs(ed.getDate().getTime() - referenceDate.getTime());
    }

    private PaperCard findClosestBasicLandPrint(PaperCard card, Date pivotDate, boolean latestArt, boolean hasFilter,
                                                List<String> allowedSetCodes, CardEdition.BorderColor preferredBorder) {
        PaperCard any = findClosestPrintWithBorder(card, pivotDate, null, latestArt, hasFilter, allowedSetCodes);
        if (preferredBorder == null)
            return any;
        PaperCard withBorder = findClosestPrintWithBorder(card, pivotDate, preferredBorder, latestArt, hasFilter,
                allowedSetCodes);
        if (withBorder == null && isStrictBlackBorder(preferredBorder) && allowedSetCodes != null
                && !allowedSetCodes.isEmpty())
            withBorder = findClosestPrintWithBorder(card, pivotDate, preferredBorder, latestArt, hasFilter, null);
        if (withBorder != null && (any == null || isStrictBlackBorder(preferredBorder)
                || distanceToDate(withBorder, pivotDate) <= MAX_BORDER_MATCH_DISTANCE_MS
                || distanceToDate(withBorder, pivotDate) <= distanceToDate(any, pivotDate)))
            return withBorder;
        return any;
    }

    /** True if the edition of the card has a border that is NOT the preferred one (only White/Black are compared). */
    public boolean hasBorderMismatch(PaperCard card, CardEdition.BorderColor preferredBorder) {
        if (preferredBorder == null)
            return false;
        CardEdition ed = editions.get(card.getEdition());
        if (ed == null)
            return false;
        CardEdition.BorderColor border = ed.getBorderColor(card.getCollectorNumber());
        return (border == CardEdition.BorderColor.BLACK || border == CardEdition.BorderColor.WHITE)
                && border != preferredBorder;
    }

    private boolean hasBorder(PaperCard card, CardEdition.BorderColor border) {
        return !hasBorderMismatch(card, border);
    }

    private PaperCard findClosestPrintWithBorder(PaperCard card, Date referenceDate, CardEdition.BorderColor border,
                                                 boolean latestArt, boolean hasFilter, List<String> allowedSetCodes) {
        CardDb.CardArtPreference artPref = getCardArtPreference(latestArt, hasFilter);
        Predicate<PaperCard> legal = null;
        if (allowedSetCodes != null && !allowedSetCodes.isEmpty())
            legal = (Predicate<PaperCard>) commonCards.isLegal(allowedSetCodes);
        List<PaperCard> candidates = new ArrayList<>();
        for (PaperCard pc : commonCards.getAllCardsNoAlt(card.getName())) {
            if (pc.getRarity() == CardRarity.Special || commonCards.isPrintExcluded(pc))
                continue;
            CardEdition ed = editions.get(pc.getEdition());
            if (ed == null || ed.getDate() == null || (border != null && ed.getBorderColor(card.getCollectorNumber()) != border))
                continue;
            if (legal != null && !legal.test(pc))
                continue;
            candidates.add(pc);
        }
        // honour the Core/Expansion/Reprint filter when possible, otherwise consider any edition
        List<PaperCard> accepted = new ArrayList<>();
        for (PaperCard pc : candidates)
            if (artPref.accept(editions.get(pc.getEdition())))
                accepted.add(pc);
        if (!accepted.isEmpty())
            candidates = accepted;
        List<PaperCard> usable = new ArrayList<>();
        for (PaperCard pc : candidates) {
            if (pc.getArtIndex() != card.getArtIndex() && pc.getArtIndex() > IPaperCard.DEFAULT_ART_INDEX
                    && card.getArtIndex() > IPaperCard.DEFAULT_ART_INDEX)
                continue;
            usable.add(pc);
        }
        if (artPref.blackBorderOnly) {
            // Black Border: the closest print to the pivot is looked for among the best ranked editions only
            // (Core/Expansion first, promos and compilations only when there is nothing else)
            int bestRank = Integer.MAX_VALUE;
            for (PaperCard pc : usable)
                bestRank = Math.min(bestRank, artPref.getEditionRank(editions.get(pc.getEdition())));
            final int rank = bestRank;
            usable.removeIf(pc -> artPref.getEditionRank(editions.get(pc.getEdition())) != rank);
        }
        PaperCard best = null;
        long bestDistance = Long.MAX_VALUE;
        for (PaperCard pc : usable) {
            Date d = editions.get(pc.getEdition()).getDate();
            long distance = Math.abs(d.getTime() - referenceDate.getTime());
            // ties: prefer the one on the side of the preference (newer for Latest, older for Original)
            boolean better = distance < bestDistance;
            if (!better && distance == bestDistance && best != null) {
                Date bd = editions.get(best.getEdition()).getDate();
                better = latestArt ? d.after(bd) : d.before(bd);
            }
            if (better) {
                best = pc;
                bestDistance = distance;
            }
        }
        if (best == null)
            return null;
        best = commonCards.getTraditionalFramePrint(best);  // not the borderless / extended art / showcase print
        return card.isFoil() ? best.getFoiled() : best;
    }

    private PaperCard getAlternativeCardPrintByDate(PaperCard card, Date setReleaseDate, boolean isCardArtPreferenceLatestArt,
                                             boolean cardArtPreferenceHasFilter,
                                             boolean preferCandidatesFromExpansionSets, boolean preferModernFrame,
                                             List<String> allowedSetCodes){
        PaperCard altCard = this.getAlternativeCardPrint(card, setReleaseDate, isCardArtPreferenceLatestArt,
                                                          cardArtPreferenceHasFilter, allowedSetCodes);
        if (altCard == null)
            return altCard;
        // from here on, we're sure we do have a candidate already!

        /* Try to refine selection by getting one candidate with frame matching current
           Card Art Preference (that is NOT the lookup strategy!)*/
        Date searchReferenceDate = getReferenceDate(setReleaseDate, isCardArtPreferenceLatestArt);
        PaperCard refinedAltCandidate = this.tryToGetCardPrintWithMatchingFrame(altCard, isCardArtPreferenceLatestArt,
                                                                                cardArtPreferenceHasFilter,
                                                                                preferModernFrame, allowedSetCodes);
        // Refinements must never move the print away from the pivot on the wrong side of the timeline
        // (e.g. a far-newer print only because of its frame), otherwise it would not match the deck anymore.
        // With the Black Border preference a refinement may never trade an original Core/Expansion print for a
        // Commander, Duel Deck or compilation one just to get another frame.
        if (refinedAltCandidate != null && isOnPreferredSideOfDate(refinedAltCandidate, searchReferenceDate,
                                                                    isCardArtPreferenceLatestArt)
                && !hasWorseEditionRank(refinedAltCandidate, altCard))
            altCard = refinedAltCandidate;

        if (cardArtPreferenceHasFilter && preferCandidatesFromExpansionSets){
            /* Now try to refine selection by looking for an alternative choice extracted from an Expansion Set.
               NOTE: At this stage, any future selection should be already compliant with previous filter on
               Card Frame (if applied) given that we'll be moving either UP or DOWN the timeline of Card Edition */
            refinedAltCandidate = this.tryToGetCardPrintFromExpansionSet(altCard, isCardArtPreferenceLatestArt,
                                                                            preferModernFrame, allowedSetCodes);
            if (refinedAltCandidate != null && isOnPreferredSideOfDate(refinedAltCandidate, searchReferenceDate,
                                                                        isCardArtPreferenceLatestArt)
                    && !hasWorseEditionRank(refinedAltCandidate, altCard))
                altCard = refinedAltCandidate;
        }
        return altCard;
    }

    /* True if the edition of the candidate ranks lower than the edition of the reference card for the current
       Card Art Preference (only the Black Border preferences rank editions, see CardArtPreference.getEditionRank) */
    private boolean hasWorseEditionRank(PaperCard candidate, PaperCard reference) {
        CardDb.CardArtPreference preference = this.commonCards.getCardArtPreference();
        return preference.getEditionRank(editions.get(candidate.getEdition()))
                > preference.getEditionRank(editions.get(reference.getEdition()));
    }

    /* Latest Art: print must be released on/after the reference date. Original Art: on/before it. */
    private boolean isOnPreferredSideOfDate(PaperCard card, Date referenceDate, boolean isCardArtPreferenceLatestArt) {
        CardEdition edition = editions.get(card.getEdition());
        if (edition == null || edition.getDate() == null)
            return false;
        return isCardArtPreferenceLatestArt ? !edition.getDate().before(referenceDate)
                                            : !edition.getDate().after(referenceDate);
    }

    private PaperCard searchAlternativeCardCandidate(PaperCard card, boolean isCardArtPreferenceLatestArt,
                                                     Date searchReferenceDate,
                                                     CardDb.CardArtPreference searchCardArtStrategy,
                                                     List<String> allowedSetCodes) {
        Predicate<PaperCard> filter = null;
        if (allowedSetCodes != null && !allowedSetCodes.isEmpty())
            filter = (Predicate<PaperCard>) this.commonCards.isLegal(allowedSetCodes);
        if (commonCards.hasPrintExclusion()) {
            // no fallback here: without an allowed alternative the deck keeps the print it already has
            Predicate<PaperCard> allowed = pc -> !commonCards.isPrintExcluded(pc);
            filter = filter == null ? allowed : filter.and(allowed);
        }

        CardDb.CardArtPreference userPreference = this.commonCards.getCardArtPreference();
        if (userPreference.blackBorderOnly) {
            /* Original Art (Black Border): look for a black-bordered print among the original Core/Expansion
               releases first, then among other regular products, then among promos and compilation sets.
               Only when no black-bordered print exists in the searched direction the plain search is used,
               and the caller deals with the border. */
            for (int maxRank = CardDb.CardArtPreference.RANK_ORIGINAL;
                 maxRank <= CardDb.CardArtPreference.RANK_COMPILATION; maxRank++) {
                final int rankLimit = maxRank;
                Predicate<PaperCard> rankFilter = pc -> {
                    CardEdition ed = editions.get(pc.getEdition());
                    return ed != null && ed.getBorderColor(card.getCollectorNumber()) == CardEdition.BorderColor.BLACK
                            && userPreference.getEditionRank(ed) <= rankLimit;
                };
                PaperCard altCard = searchAlternativeCardCandidateWithFilter(card, isCardArtPreferenceLatestArt,
                        searchReferenceDate, searchCardArtStrategy, filter == null ? rankFilter : filter.and(rankFilter));
                if (altCard != null)
                    return altCard;
            }
        }
        return searchAlternativeCardCandidateWithFilter(card, isCardArtPreferenceLatestArt, searchReferenceDate,
                searchCardArtStrategy, filter);
    }

    private PaperCard searchAlternativeCardCandidateWithFilter(PaperCard card, boolean isCardArtPreferenceLatestArt,
                                                                   Date searchReferenceDate,
                                                                   CardDb.CardArtPreference searchCardArtStrategy,
                                                                   Predicate<PaperCard> filter) {
        // Note: this won't apply to Custom Nor Variant Cards, so won't bother including it!
        CardDb cardDb = this.commonCards;
        String cardName = card.getName();
        int artIndex = card.getArtIndex();
        PaperCard altCard = null;

        if (isCardArtPreferenceLatestArt) {  // RELEASED AFTER REFERENCE DATE
            altCard = cardDb.getCardFromEditionsReleasedAfter(cardName, searchCardArtStrategy, artIndex,
                                                                searchReferenceDate, filter);
            if (altCard == null)  // relax artIndex condition
                altCard = cardDb.getCardFromEditionsReleasedAfter(cardName, searchCardArtStrategy,
                                                                    searchReferenceDate, filter);
        } else {  // RELEASED BEFORE REFERENCE DATE
            altCard = cardDb.getCardFromEditionsReleasedBefore(cardName, searchCardArtStrategy, artIndex,
                                                                searchReferenceDate, filter);
            if (altCard == null)  // relax artIndex constraint
                altCard = cardDb.getCardFromEditionsReleasedBefore(cardName, searchCardArtStrategy,
                                                                    searchReferenceDate, filter);
        }
        if (altCard == null)
            return null;
        return card.isFoil() ? altCard.getFoiled() : altCard;
    }

    private Date getReferenceDate(Date setReleaseDate, boolean isCardArtPreferenceLatestArt) {
        Calendar cal = Calendar.getInstance();
        cal.setTime(setReleaseDate);
        if (isCardArtPreferenceLatestArt)
            cal.add(Calendar.DATE, -2);  // go two days behind to also include the original reference set
        else
            cal.add(Calendar.DATE, 2);  // go two days ahead to also include the original reference set
        return cal.getTime();
    }

    private CardDb.CardArtPreference getSearchStrategyForAlternativeCardArt(boolean isCardArtPreferenceLatestArt, boolean cardArtPreferenceHasFilter) {
        CardDb.CardArtPreference lookupStrategy;
        if (isCardArtPreferenceLatestArt) {
            // Get Lower bound (w/ Original Art and Edition Released AFTER Pivot Date)
            if (cardArtPreferenceHasFilter)
                lookupStrategy = CardDb.CardArtPreference.ORIGINAL_ART_CORE_EXPANSIONS_REPRINT_ONLY;  // keep the filter
            else
                lookupStrategy = CardDb.CardArtPreference.ORIGINAL_ART_ALL_EDITIONS;
        } else {
            // Get Upper bound (w/ Latest Art and Edition released BEFORE Pivot Date)
            if (cardArtPreferenceHasFilter)
                lookupStrategy = CardDb.CardArtPreference.LATEST_ART_CORE_EXPANSIONS_REPRINT_ONLY;  // keep the filter
            else
                lookupStrategy = CardDb.CardArtPreference.LATEST_ART_ALL_EDITIONS;
        }
        return lookupStrategy;
    }

    private PaperCard tryToGetCardPrintFromExpansionSet(PaperCard altCard,
                                                        boolean isCardArtPreferenceLatestArt,
                                                        boolean preferModernFrame,
                                                        List<String> allowedSetCodes) {
        CardEdition altCardEdition = editions.get(altCard.getEdition());
        if (altCardEdition.getType() == CardEdition.Type.EXPANSION)
            return null;  // Nothing to do here!
        boolean searchStrategyFlag = (isCardArtPreferenceLatestArt == preferModernFrame) == isCardArtPreferenceLatestArt;
        // We'll force the filter on to strictly reduce the alternative candidates retrieved to those
        // from Expansions, Core, and Reprint sets.
        CardDb.CardArtPreference searchStrategy = getSearchStrategyForAlternativeCardArt(searchStrategyFlag,
                                                                                         true);
        PaperCard altCandidate = altCard;
        while (altCandidate != null) {
            Date referenceDate = editions.get(altCandidate.getEdition()).getDate();
            altCandidate = this.searchAlternativeCardCandidate(altCandidate, preferModernFrame,
                                                                referenceDate, searchStrategy, allowedSetCodes);
            if (altCandidate != null) {
                CardEdition altCandidateEdition = editions.get(altCandidate.getEdition());
                if (altCandidateEdition.getType() == CardEdition.Type.EXPANSION)
                    break;
            }
        }
        // this will be either a true candidate or null if the cycle broke because of no other suitable candidates
        return altCandidate;
    }

    private PaperCard tryToGetCardPrintWithMatchingFrame(PaperCard altCard,
                                                         boolean isCardArtPreferenceLatestArt,
                                                         boolean cardArtHasFilter,
                                                         boolean preferModernFrame, List<String> allowedSetCodes) {
        CardEdition altCardEdition = editions.get(altCard.getEdition());
        boolean frameIsCompliantAlready = (altCardEdition.isModern() == preferModernFrame);
        if (frameIsCompliantAlready)
            return null;  // Nothing to do here!
        boolean searchStrategyFlag = (isCardArtPreferenceLatestArt == preferModernFrame) == isCardArtPreferenceLatestArt;
        CardDb.CardArtPreference searchStrategy = getSearchStrategyForAlternativeCardArt(searchStrategyFlag,
                                                                                         cardArtHasFilter);
        PaperCard altCandidate = altCard;
        while (altCandidate != null) {
            Date referenceDate = editions.get(altCandidate.getEdition()).getDate();
            altCandidate = this.searchAlternativeCardCandidate(altCandidate, preferModernFrame,
                                                               referenceDate, searchStrategy, allowedSetCodes);
            if (altCandidate != null) {
                CardEdition altCandidateEdition = editions.get(altCandidate.getEdition());
                if (altCandidateEdition.isModern() == preferModernFrame)
                    break;
            }
        }
        // this will be either a true candidate or null if the cycle broke because of no other suitable candidates
        return altCandidate;
    }

    /**
     * Get the Art Count for a given <code>PaperCard</code> looking for a candidate in all
     * available databases.
     *
     * @param card Instance of target <code>PaperCard</code>
     * @return The number of available arts for the given card in the corresponding set, or 0 if not found.
     */
    public int getCardArtCount(PaperCard card) {
        Collection<CardDb> databases = this.getAvailableDatabases().values();
        for (CardDb db: databases){
            int artCount = db.getArtCount(card.getName(), card.getEdition());
            if (artCount > 0)
                return artCount;
        }
        return 0;
    }

    public boolean getFilteredHandsEnabled() {
        return filteredHandsEnabled;
    }
    public void setFilteredHandsEnabled(boolean filteredHandsEnabled) {
        this.filteredHandsEnabled = filteredHandsEnabled;
    }

    public void setMulliganRule(MulliganDefs.MulliganRule rule) {
        mulliganRule = rule;
    }
    public MulliganDefs.MulliganRule getMulliganRule() {
        return mulliganRule;
    }

    public void setCardArtPreference(boolean latestArt, boolean coreExpansionOnly) {
        this.commonCards.setCardArtPreference(latestArt, coreExpansionOnly);
        this.variantCards.setCardArtPreference(latestArt, coreExpansionOnly);
    }

    public String getCardArtPreferenceName() {
        return this.commonCards.getCardArtPreference().toString();
    }

    public CardDb.CardArtPreference getCardArtPreference() {
        return this.commonCards.getCardArtPreference();
    }

    public CardDb.CardArtPreference getCardArtPreference(boolean latestArt, boolean coreExpansionOnly) {
        // Callers that only know about Latest/Original (e.g. the deck import dialogs) must not silently
        // switch the user's Black Border preference off: keep it whenever Original Art stays selected.
        return CardDb.CardArtPreference.of(latestArt, coreExpansionOnly, !latestArt && cardArtPreferenceIsBlackBorder());
    }

    public boolean cardArtPreferenceIsBlackBorder() {
        return this.commonCards.getCardArtPreference().blackBorderOnly;
    }


    public boolean isCoreExpansionOnlyFilterSet() { return this.commonCards.getCardArtPreference().filterSets; }

    public boolean cardArtPreferenceIsLatest() {
        return this.commonCards.getCardArtPreference().latestFirst;
    }

    // === MOBILE APP Alternative Methods (using String Labels, not yet localised!!) ===
    // Note: only used in mobile
    public String[] getCardArtAvailablePreferences() {
        CardDb.CardArtPreference[] preferences = CardDb.CardArtPreference.values();
        String[] preferences_avails = new String[preferences.length];
        for (int i = 0; i < preferences.length; i++)
            preferences_avails[i] = prettifyCardArtPreferenceName(preferences[i]);
        return preferences_avails;
    }

    public Pair<Integer, Integer> audit(StringBuffer noImageFound, StringBuffer cardNotImplemented) {
        return audit(noImageFound, cardNotImplemented, null);
    }

    public Pair<Integer, Integer> audit(StringBuffer noImageFound, StringBuffer cardNotImplemented, IntConsumer onProgressPercent) {
        Queue<String> EDITION_Q = new ConcurrentLinkedQueue<>();
        Queue<String> NIF_Q = new ConcurrentLinkedQueue<>();
        Queue<String> CNI_Q = new ConcurrentLinkedQueue<>();
        Queue<String> TOKEN_Q = new ConcurrentLinkedQueue<>();
        boolean nifHeader = false;
        boolean cniHeader = false;
        final Pattern funnyCardCollectorNumberPattern = Pattern.compile("^F★?\\d+★?");

        // cheap pre-pass (no I/O, just counting names) so percentages have a denominator
        int totalCards = 0;
        for (CardEdition e : editions) {
            if (CardEdition.Type.FUNNY.equals(e.getType())) continue;
            Set<String> names = new HashSet<>();
            for (CardEdition.EditionEntry c : e.getObtainableCards()) names.add(c.name());
            totalCards += names.size();
        }
        final int totalForProgress = Math.max(1, totalCards);
        final AtomicInteger completedCards = new AtomicInteger();
        final AtomicInteger lastReportedPercent = new AtomicInteger(-1);

        ExecutorService pool = ThreadUtil.getComputingPool(0.5f);
        try {
            for (CardEdition e : editions) {
                if (CardEdition.Type.FUNNY.equals(e.getType()))
                    continue;

                Map<String, Pair<Boolean, Integer>> cardCount = new HashMap<>();
                for (CardEdition.EditionEntry c : e.getObtainableCards()) {
                    int amount = 1;
                    if (cardCount.containsKey(c.name())) {
                        amount = cardCount.get(c.name()).getRight() + 1;
                    }
                    cardCount.put(c.name(), Pair.of(c.collectorNumber() != null && funnyCardCollectorNumberPattern.matcher(c.collectorNumber()).matches(), amount));
                }

                List<Future<?>> futures = new ArrayList<>();
                for (Map.Entry<String, Pair<Boolean, Integer>> entry : cardCount.entrySet()) {
                    futures.add(pool.submit(() -> {
                        try {
                            final String c = entry.getKey();
                            final int artID = entry.getValue().getRight();
                            final boolean isFunny = entry.getValue().getLeft();
                            PaperCard cp = getCommonCards().getCard(c, e.getCode(), artID);
                            if (cp == null) {
                                cp = getVariantCards().getCard(c, e.getCode(), artID);
                            }
                            if (cp == null) {
                                if (isFunny) return;
                                EDITION_Q.add(e.getCode() + "_" + e.getName());
                                CNI_Q.add(e.getCode() + "_" + c + "\n");
                                return;
                            }
                            String imagePath = ImageUtil.getImageRelativePath(cp, "", true, false);
                            if (imagePath != null) {
                                File file = ImageKeys.getImageFile(imagePath);
                                if (file == null && ImageKeys.hasSetLookup(imagePath))
                                    file = ImageKeys.setLookUpFile(imagePath, imagePath + "border");
                                if (file == null && !imagePath.isEmpty()) {
                                    EDITION_Q.add(e.getCode() + "_" + e.getName());
                                    NIF_Q.add(e.getCode() + "_" + imagePath + "\n");
                                }
                            }
                            if (cp.hasBackFace()) {
                                String backPath = ImageUtil.getImageRelativePath(cp, "back", true, false);
                                if (backPath != null) {
                                    File file = ImageKeys.getImageFile(backPath);
                                    if (file == null && ImageKeys.hasSetLookup(backPath))
                                        file = ImageKeys.setLookUpFile(backPath, backPath + "border");
                                    if (file == null && !backPath.isEmpty()) {
                                        EDITION_Q.add(e.getCode() + "_" + e.getName());
                                        NIF_Q.add(e.getCode() + "_" + backPath + "\n");
                                    }
                                }
                            }
                        } catch (Exception ex) {
                            ex.printStackTrace();
                        } finally {
                            if (onProgressPercent != null) {
                                int done = completedCards.incrementAndGet();
                                int percent = (int) Math.min(100, (done * 100L) / totalForProgress);
                                if (lastReportedPercent.getAndSet(percent) != percent) {
                                    onProgressPercent.accept(percent); //only fires when the % actually moves, not per-card
                                }
                            }
                        }
                    }));
                }
                for (Future<?> f : futures) {
                    try {
                        f.get();
                    } catch (InterruptedException | ExecutionException ex) {
                        ex.printStackTrace();
                    }
                }

                for (Map.Entry<String, Collection<CardEdition.EditionEntry>> tokenEntry : e.getTokens().asMap().entrySet()) {
                    final String name = tokenEntry.getKey();
                    final int artIndex = tokenEntry.getValue().size();
                    try {
                        PaperToken token = getAllTokens().getToken(name, e.getCode());
                        if (token == null) continue;
                        for (int i = 0; i < artIndex; i++) {
                            String imgKey = token.getImageKey(i);
                            File file = ImageKeys.getImageFile(imgKey);
                            if (file == null) {
                                EDITION_Q.add(e.getCode() + "_" + e.getName());
                                TOKEN_Q.add(e.getCode() + "_" + token.getImageFilename(i + 1) + "\n");
                            }
                        }
                    } catch (Exception ex) {
                        System.out.println("No Token found: " + name + " in " + e.getName());
                    }
                }
            }
        } finally {
            pool.shutdown();
        }

        List<String> NIF = new ArrayList<>(NIF_Q);
        NIF.sort(null);
        List<String> CNI = new ArrayList<>(CNI_Q);
        CNI.sort(null);
        List<String> TOK = new ArrayList<>(TOKEN_Q);
        TOK.sort(null);

        List<String> sorted_editions = new ArrayList<>(new LinkedHashSet<>(EDITION_Q));
        sorted_editions.sort(null);

        Map<String, List<String>> nifByCode = groupByCode(NIF);
        Map<String, List<String>> cniByCode = groupByCode(CNI);
        Map<String, List<String>> tokByCode = groupByCode(TOK);

        for (String edition : sorted_editions) {
            String[] arr = edition.split("_");
            String code = arr[0];
            boolean NIF_TITLE = false, CNI_TITLE = false, TOK_TITLE = false;

            for (String nif : nifByCode.getOrDefault(code, List.of())) {
                if (!nifHeader) {
                    noImageFound.append("\n-------------------\nNO IMAGE FOUND LIST\n-------------------\n\n");
                    nifHeader = true;
                }
                if (!NIF_TITLE) {
                    noImageFound.append(edition.replace(code + "_", "")).append(" (").append(code).append(")").append("\n");
                    NIF_TITLE = true;
                }
                noImageFound.append("    ").append(nif.replace(code + "_", ""));
            }
            if (NIF_TITLE) noImageFound.append("\n");

            for (String tok : tokByCode.getOrDefault(code, List.of())) {
                if (!nifHeader) {
                    noImageFound.append("\n-------------------\nNO IMAGE FOUND LIST\n-------------------\n\n");
                    nifHeader = true;
                }
                if (!NIF_TITLE) {
                    noImageFound.append(edition.replace(code + "_", "")).append(" (").append(code).append(")").append("\n");
                    NIF_TITLE = true;
                }
                if (!TOK_TITLE) { noImageFound.append("  TOKENS\n"); TOK_TITLE = true; }
                noImageFound.append("    ").append(tok.replace(code + "_", ""));
            }
            if (TOK_TITLE) noImageFound.append("\n");

            for (String cni : cniByCode.getOrDefault(code, List.of())) {
                if (!cniHeader) {
                    cardNotImplemented.append("\n-------------------\nUNIMPLEMENTED CARD LIST\n-------------------\n\n");
                    cniHeader = true;
                }
                if (!CNI_TITLE) {
                    cardNotImplemented.append(edition.replace(code + "_", "")).append(" (").append(code).append(")").append("\n");
                    CNI_TITLE = true;
                }
                cardNotImplemented.append("     ").append(cni.replace(code + "_", ""));
            }
            if (CNI_TITLE) cardNotImplemented.append("\n");
        }

        final int missingImages = NIF.size() + TOK.size();
        final int unimplemenedCards = CNI.size();
        String totalStats = "Missing images: " + missingImages + "\nUnimplemented cards: " + unimplemenedCards + "\n";
        cardNotImplemented.append("\n-----------\n").append(totalStats).append("-----------\n\n");
        noImageFound.append(cardNotImplemented);
        return Pair.of(missingImages, unimplemenedCards);
    }

    private static Map<String, List<String>> groupByCode(List<String> entries) {
        Map<String, List<String>> byCode = new HashMap<>();
        for (String entry : entries) {
            String code = entry.split("_", 2)[0];
            byCode.computeIfAbsent(code, k -> new ArrayList<>()).add(entry);
        }
        return byCode;
    }

    private String prettifyCardArtPreferenceName(CardDb.CardArtPreference preference) {
        StringBuilder label = new StringBuilder();
        String[] fullNames = preference.toString().split("_");
        for (String name : fullNames)
            label.append(TextUtil.capitalize(name.toLowerCase())).append(" ");
        return label.toString().trim();
    }

    public void setCardArtPreference(boolean latestArt, boolean coreExpansionOnly, boolean blackBorder) {
        this.commonCards.setCardArtPreference(latestArt, coreExpansionOnly, blackBorder);
        this.variantCards.setCardArtPreference(latestArt, coreExpansionOnly, blackBorder);
    }

    public void setCardArtPreference(String artPreference) {
        this.commonCards.setCardArtPreference(artPreference);
        this.variantCards.setCardArtPreference(artPreference);
    }

    public void setPreferredLanguageAvailability(BiPredicate<String, String> availability) {
        this.commonCards.setPreferredLanguageAvailability(availability);
        this.variantCards.setPreferredLanguageAvailability(availability);
    }

    public void setPrintExclusion(BiPredicate<CardEdition, String> exclusion) {
        this.commonCards.setPrintExclusion(exclusion);
        this.variantCards.setPrintExclusion(exclusion);
    }

    /** Hides every card whose prints all match the test from the card pools. A card is still found by name. */
    public void setHiddenPrints(BiPredicate<CardEdition, String> hidden) {
        Set<String> cardNames = new HashSet<>();
        if (hidden != null) {
            Set<String> keptNames = new HashSet<>();
            for (CardEdition edition : editions) {
                for (CardEdition.EditionEntry entry : edition.getAllCardsInSet()) {
                    (hidden.test(edition, entry.collectorNumber()) ? cardNames : keptNames).add(entry.name());
                }
            }
            // a card with a print outside the test stays, as sets tagged whole also hold ordinary cards
            cardNames.removeAll(keptNames);
        }
        this.commonCards.setHiddenCards(cardNames);
        this.variantCards.setHiddenCards(cardNames);
        // print sheets are built once, so they are rebuilt without the hidden cards
        printSheets = null;
        BoosterGenerator.clearCachedSheets();
    }

    public boolean isHidden(PaperCard card) {
        return commonCards.isHidden(card);
    }

    public boolean isEnabledCardArtSmartSelection() {
        return this.enableSmartCardArtSelection;
    }
    public void setEnableSmartCardArtSelection(boolean isEnabled) {
        this.enableSmartCardArtSelection = isEnabled;
    }

    public boolean useSourceImageForClone() {
        return sourceImageForClone;
    }
    public void setSourceImageForClone(final boolean b) {
        this.sourceImageForClone = b;
    }

    public boolean isRebalanced(String name) {
        if (!name.startsWith("A-")) {
            return false;
        }
        for (PaperCard pc : this.getCommonCards().getAllCards(name)) {
            CardEdition e = this.editions.get(pc.getEdition());
            if (e != null && e.isRebalanced(name)) {
                return true;
            }
        }
        return false;
    }
    public String getOtherImageKey(String name, String set) {
        if (this.editions.get(set) != null) {
            String realSetCode = this.editions.get(set).getOtherSet(name);
            if (realSetCode != null) {
                CardEdition.EditionEntry ee = this.editions.get(realSetCode).findOther(name);
                if (ee != null) { // TODO add collector Number and new ImageKey format
                    return ImageKeys.getTokenKey(String.format("%s|%s|%s", name, realSetCode, ee.collectorNumber()));
                }
            }
        }
        for (CardEdition e : this.editions) {
            CardEdition.EditionEntry ee = e.findOther(name);
            if (ee != null) { // TODO add collector Number and new ImageKey format
                return ImageKeys.getTokenKey(String.format("%s|%s|%s", name, e.getCode(), ee.collectorNumber()));
            }
        }
        // final fallback
        return ImageKeys.getTokenKey(name);
    }
}
