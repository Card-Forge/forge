package forge.deck;

import forge.StaticData;
import forge.card.*;
import forge.card.mana.ManaCostShard;
import forge.deck.io.DeckPreferences;
import forge.game.GameFormat;
import forge.game.GameType;
import forge.gamemodes.quest.QuestController;
import forge.gamemodes.quest.QuestEvent;
import forge.gamemodes.quest.QuestEventDifficulty;
import forge.item.InventoryItem;
import forge.item.PaperCard;
import forge.item.PreconDeck;
import forge.localinstance.properties.ForgeConstants;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.util.BinaryUtil;
import forge.util.IHasName;
import forge.util.IterableUtil;
import forge.util.storage.IStorage;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.ImmutablePair;
import org.apache.commons.lang3.tuple.Pair;

import java.util.*;
import java.util.Map.Entry;
import java.util.function.Function;
import java.util.function.Predicate;

// Adding a generic to this class creates compile problems in ItemManager (that I can not fix)
public class DeckProxy implements InventoryItem {
    protected IHasName deck;
    protected final String deckType;
    protected final IStorage<? extends IHasName> storage;

    // cached values
    protected ColorSet color;
    protected ColorSet colorIdentity;
    protected Set<GameFormat> formats;
    protected Set<GameFormat> exhaustiveFormats;
    private Integer mainSize = null;
    private Integer sbSize = null;
    private Integer avgCMC = null;
    private final String path;
    private final Function<IHasName, Deck> fnGetDeck;
    private CardEdition edition;
    private CardRarity highestRarity;

    protected DeckProxy() {
        this(null, "", null, "", null, null);
    }

    public DeckProxy(final Deck deck, final String deckType, final GameType type, final IStorage<? extends IHasName> storage) {
        this(deck, deckType, type, "", storage, null);
    }

    public DeckProxy(final IHasName deck, final String deckType, final Function<IHasName, Deck> fnGetDeck, final GameType type, final IStorage<? extends IHasName> storage) {
        this(deck, deckType, type, "", storage, fnGetDeck);
    }

    private DeckProxy(final IHasName deck, final String deckType, final GameType type, final String path, final IStorage<? extends IHasName> storage, final Function<IHasName, Deck> fnGetDeck) {
        this.deck = deck;
        this.deckType = deckType;
        this.storage = storage;
        this.path = path;
        this.fnGetDeck = fnGetDeck;
        // gametype could give us a hint whether the storage is updateable and enable choice of right editor for this deck
    }

    @Override
    public String getName() {
        return deck.getName();
    }

    @Override
    public String getItemType() {
        // Could distinguish decks depending on gametype
        return "Deck";
    }

    public Deck getDeck() {
        return deck instanceof Deck && fnGetDeck == null ? (Deck) deck : fnGetDeck.apply(deck);
    }

    public String getPath() {
        return path;
    }

    public String getSourceUrl() {
        final Deck sourceDeck = getDeck();
        return sourceDeck == null ? null : sourceDeck.getSourceUrl();
    }

    public CardEdition getEdition() {
        if (edition == null) {
            if (deck instanceof PreconDeck pd) {
                edition = StaticData.instance().getEditions().get(pd.getEdition());
            }
            else if (!isGeneratedDeck()) {
                edition = StaticData.instance().getEditions().getTheLatestOfAllTheOriginalEditionsOfCardsIn(getDeck().getAllCardsInASinglePool());
            }
        }
        return edition;
    }

    public String getUniqueKey() {
        if (deck == null) { return ""; }
        return deckType + "|" + path + "|" + deck.getName();
    }

    @Override
    public String toString() {
        if (deck == null) { return ""; }
        return getDeckString(path, deck.getName());
    }

    public static String getDeckString(final String path, final String name) {
        if (StringUtils.isEmpty(path)) {
            return name;
        }
        return path + "/" + name;
    }

    public static String getDeckDirectory(final IStorage<?> currentFolder) {
        String directory = currentFolder.getFullPath();
        if (directory.startsWith(ForgeConstants.DECK_BASE_DIR)) {
            //trim deck base directory from start of directory path
            directory = directory.substring(ForgeConstants.DECK_BASE_DIR.length());
        }
        return directory;
    }

    /** Persists the underlying deck to its storage. Returns false (no-op) for read-only decks (random/precon/quest). */
    @SuppressWarnings("unchecked")
    public boolean saveDeck() {
        if (!(deck instanceof Deck) || storage == null) {
            return false;
        }
        try {
            ((IStorage<Deck>) storage).add((Deck) deck);
            return true;
        } catch (final UnsupportedOperationException e) {
            return false;
        }
    }

    public void invalidateCache() {
        color = null;
        colorIdentity = null;
        highestRarity = null;
        formats = null;
        exhaustiveFormats = null;
        edition = null;
        mainSize = null;
        sbSize = null;
    }

    public ColorSet getColor() {
        if (color == null && !isGeneratedDeck()) {
            byte colorProfile = MagicColor.COLORLESS;
            byte landProfile = MagicColor.COLORLESS;
            Set<Byte> nonReqColors = null;

            for (final Entry<DeckSection, CardPool> deckEntry : getDeck()) {
                switch (deckEntry.getKey()) {
                case Main:
                case Commander:
                    for (final Entry<PaperCard, Integer> poolEntry : deckEntry.getValue()) {
                        final CardRules rules = poolEntry.getKey().getRules();
                        if (rules.getType().isLand()) { //track color identity of lands separately
                            landProfile |= rules.getColorIdentity().getColor();
                        }
                        else {
                            for (final ManaCostShard shard : rules.getManaCost()) {
                                //track phyrexian and hybrid costs separately as they won't always affect color
                                if (shard.isPhyrexian() || shard.isOr2Generic() || !shard.isMonoColor()) {
                                    if (nonReqColors == null) {
                                        nonReqColors = new HashSet<>();
                                    }
                                    nonReqColors.add(shard.getColorMask());
                                }
                                else {
                                    colorProfile |= shard.getColorMask();
                                }
                            }
                        }
                    }
                    break;
                default:
                    break; //ignore other sections
                }
            }
            if (nonReqColors != null) {
                //if any non-required mana colors present, determine which colors, if any,
                //need to be accounted for in color profile of deck
                for (final Byte colorMask : nonReqColors) {
                    colorProfile |= (colorMask & landProfile);
                }
            }
            color = ColorSet.fromMask(colorProfile);
        }
        return color;
    }

    public ColorSet getColorIdentity() {
        if (colorIdentity == null) {
            byte colorProfile = MagicColor.COLORLESS;

            for (final Entry<DeckSection, CardPool> deckEntry : getDeck()) {
                switch (deckEntry.getKey()) {
                case Main:
                case Sideboard:
                case Commander:
                    for (final Entry<PaperCard, Integer> poolEntry : deckEntry.getValue()) {
                        colorProfile |= poolEntry.getKey().getRules().getColorIdentity().getColor();
                    }
                    break;
                default:
                    break; //ignore other sections
                }
            }
            colorIdentity = ColorSet.fromMask(colorProfile);
        }
        return colorIdentity;
    }

    public static ColorSet getColorIdentity(Deck deck) {
        byte colorProfile = MagicColor.COLORLESS;
        ColorSet deckIdentity = ColorSet.fromMask(colorProfile);
        if (deck != null) {
            for (final Entry<DeckSection, CardPool> deckEntry : deck) {
                switch (deckEntry.getKey()) {
                    case Main:
                    case Sideboard:
                    case Commander:
                        for (final Entry<PaperCard, Integer> poolEntry : deckEntry.getValue()) {
                            colorProfile |= poolEntry.getKey().getRules().getColorIdentity().getColor();
                        }
                        break;
                    default:
                        break; //ignore other sections
                }
            }
            deckIdentity = ColorSet.fromMask(colorProfile);
        }
        return deckIdentity;
    }
    public int getColorIdentityforAdventure() {
        return getColorIdentityforAdventure(getDeck());
    }
    public static int getColorIdentityforAdventure(Deck deck) {
        int adventureColorIdentity = 0;
        int w = 0, u = 0, b = 0, g = 0, r = 0, highest = -1;
        for (final Entry<DeckSection, CardPool> deckEntry : deck) {
            switch (deckEntry.getKey()) {
                case Main:
                case Sideboard:
                case Commander:
                    for (final Entry<PaperCard, Integer> poolEntry : deckEntry.getValue()) {
                        if (poolEntry.getKey().getRules().getType().isLand())
                            continue;
                        w += poolEntry.getKey().getRules().getManaCost().getShardCount(ManaCostShard.WHITE);
                        u += poolEntry.getKey().getRules().getManaCost().getShardCount(ManaCostShard.BLUE);
                        b += poolEntry.getKey().getRules().getManaCost().getShardCount(ManaCostShard.BLACK);
                        g += poolEntry.getKey().getRules().getManaCost().getShardCount(ManaCostShard.GREEN);
                        r += poolEntry.getKey().getRules().getManaCost().getShardCount(ManaCostShard.RED);
                    }
                    break;
                default:
                    break; //ignore other sections
            }
        }
        if (w > highest) {
            highest = w;
            adventureColorIdentity = 1;
        }
        if (u > highest) {
            highest = u;
            adventureColorIdentity = 3;
        }
        if (b > highest) {
            highest = b;
            adventureColorIdentity = 2;
        }
        if (g > highest) {
            highest = g;
            adventureColorIdentity = 5;
        }
        if (r > highest) {
            highest = r;
            adventureColorIdentity = 4;
        }
        if (highest == 0)
            adventureColorIdentity = 0;
        return adventureColorIdentity;
    }
    public Deck.UnplayableAICards getAI() {
        return getDeck().getUnplayableAICards();
    }


    public CardRarity getHighestRarity() {
        if (highestRarity == null) {
            highestRarity = CardRarity.Common;
            for (final Entry<DeckSection, CardPool> deckEntry : getDeck()) {
                switch (deckEntry.getKey()) {
                case Main:
                case Sideboard:
                case Commander:
                    for (final Entry<PaperCard, Integer> poolEntry : deckEntry.getValue()) {
                        switch (poolEntry.getKey().getRarity()) {
                        case MythicRare:
                            highestRarity = CardRarity.MythicRare;
                            return highestRarity; //can return right away since nothing is higher
                        case Special:
                            highestRarity = CardRarity.Special; //can always set this since only mythic should be treated higher
                            break;
                        case Rare:
                            if (highestRarity != CardRarity.Special) {
                                highestRarity = CardRarity.Rare; //can set to rare unless deck contains Special rarity
                            }
                            break;
                        case Uncommon:
                            if (highestRarity != CardRarity.Rare && highestRarity != CardRarity.Special) {
                                highestRarity = CardRarity.Uncommon; //can set to uncommon unless deck contains rare or uncommon
                            }
                            break;
                        default:
                            break; //treat other rarities as equivalent to common
                        }
                    }
                    break;
                default:
                    break; //ignore other sections
                }
            }
        }
        return highestRarity;
    }

    public PaperCard getHighestCMCCard() {
        PaperCard key = null;
        Map<PaperCard, Integer> keyCMC = new HashMap<>(64);

        for (final Entry <PaperCard, Integer> pc : getDeck().getAllCardsInASinglePool()) {
            if (pc.getKey().getRules().getManaCost() != null) {
                if (pc.getKey().getRules().getType().hasSubtype("Saga") || pc.getKey().getRules().getType().hasSubtype("Class") || CardSplitType.Split.equals(pc.getKey().getRules().getSplitType()))
                    continue;
                keyCMC.put(pc.getKey(),pc.getKey().getRules().getManaCost().getCMC());
            }
        }

        if (!keyCMC.isEmpty()) {
            int max = Collections.max(keyCMC.values());
            //get any max cmc
            for (Entry<PaperCard, Integer> entry : keyCMC.entrySet()) {
                if (entry.getValue()==max) {
                    return entry.getKey();
                }
            }
        }
        return key;
    }

    public static String getEventTag(Deck deck, String key) {
        String prefix = key + ":";
        for (String tag : deck.getTags()) {
            if (tag.startsWith(prefix)) {
                return tag.substring(prefix.length());
            }
        }
        return null;
    }

    public Set<GameFormat> getFormats() {
        if (formats == null) {
            formats = FModel.getFormats().getAllFormatsOfDeck(getDeck());
        }
        return formats;
    }

    public Set<GameFormat> getExhaustiveFormats() {
        if (exhaustiveFormats == null) {
            exhaustiveFormats = FModel.getFormats().getAllFormatsOfDeck(getDeck(), true);
        }
        return exhaustiveFormats;
    }

    public String getFormatsString() {
        Set<GameFormat> formats = getFormats();
        if (formats.size() > 1)
            return StringUtils.join(IterableUtil.transform(formats, GameFormat::getName), ", ");
        Object[] formatArray = formats.toArray();
        GameFormat format = (GameFormat)formatArray[0];
        if (format != GameFormat.NoFormat)
            return format.getName();
        if (isCustomDeckFormat())
            return "Custom Cards Deck";
        return "No Format";
    }

    private boolean isCustomDeckFormat(){
        Deck deck = this.getDeck();
        CardPool cards = deck.getAllCardsInASinglePool();
        CardEdition.Collection customEditions = StaticData.instance().getEditions();
        for (Entry<PaperCard, Integer> entry : cards){
            String setCode = entry.getKey().getEdition();
            CardEdition E = customEditions.getEditionByCodeOrThrow(setCode);
            if (E != null && E.getType() == CardEdition.Type.CUSTOM_SET)
                return true;
        }
        return false;
    }

    public int getMainSize() {
        if (mainSize == null) {
            if (deck == null) {
                mainSize = -1;
            } else {
                final Deck d = getDeck();
                mainSize = d.getMain().countAll();

                //account for commander as part of main deck size
                final CardPool commander = d.get(DeckSection.Commander);
                if (commander != null) {
                    mainSize += commander.countAll();
                }
            }
        }
        return mainSize;
    }

    public int getSideSize() {
        if (sbSize == null) {
            final CardPool sb = getDeck().get(DeckSection.Sideboard);
            sbSize = sb == null ? -1 : sb.countAll();
            if (sbSize == 0) {
                sbSize = -1;
            }
        }
        return sbSize;
    }

    public Integer getAverageCMC() {
        if (avgCMC == null) {
            avgCMC = getDeck().getAverageCMC();
        }
        return avgCMC;
    }

    public boolean isGeneratedDeck() {
        return false;
    }

    public boolean isFavoriteDeck() {
        return DeckPreferences.getPrefs(this).getStarCount() > 0;
    }

    public static Iterable<DeckProxy> getAllConstructedDecks() {
        return getAllConstructedDecks(null);
    }
    public static Iterable<DeckProxy> getAllConstructedDecks(final Predicate<Deck> filter) {
        final List<DeckProxy> result = new ArrayList<>();
        addDecksRecursivelly("Constructed", GameType.Constructed, result, "", FModel.getDecks().getConstructed(), filter);
        return result;
    }

    public static Iterable<DeckProxy> getAllCommanderDecks() {
        return getAllCommanderDecks(null);
    }
    public static Iterable<DeckProxy> getAllCommanderDecks(final Predicate<Deck> filter) {
        final List<DeckProxy> result = new ArrayList<>();
        addDecksRecursivelly("Commander", GameType.Commander, result, "", FModel.getDecks().getCommander(), filter);
        return result;
    }

    public static Iterable<DeckProxy> getAllOathbreakerDecks() {
        return getAllOathbreakerDecks(null);
    }
    public static Iterable<DeckProxy> getAllOathbreakerDecks(final Predicate<Deck> filter) {
        final List<DeckProxy> result = new ArrayList<>();
        addDecksRecursivelly("Oathbreaker", GameType.Oathbreaker, result, "", FModel.getDecks().getOathbreaker(), filter);
        return result;
    }

    public static Iterable<DeckProxy> getAllCommanderPreconDecks() {
        return getAllCommanderPreconDecks(null);
    }
    public static Iterable<DeckProxy> getAllCommanderPreconDecks(final Predicate<Deck> filter) {
        final List<DeckProxy> result = new ArrayList<>();
        addDecksRecursivelly("Commander Precon", GameType.Commander, result, "", FModel.getDecks().getCommanderPrecons(), filter);
        return result;
    }

    public static Iterable<DeckProxy> getAllTinyLeadersDecks() {
        return getAllTinyLeadersDecks(null);
    }
    public static Iterable<DeckProxy> getTinyLeadersDecksForEditing() {
        final List<DeckProxy> result = new ArrayList<>();
        Predicate<Deck> legal = DeckFormat.TinyLeaders.hasLegalCardsPredicate(
                FModel.getPreferences().getPrefBoolean(FPref.ENFORCE_DECK_LEGALITY));
        addDecksRecursivelly("Tiny Leaders", GameType.TinyLeaders, result, "", FModel.getDecks().getTinyLeaders(),
                deck -> deck.getDeckFormat() == DeckFormat.TinyLeadersReborn || legal.test(deck));
        return result;
    }

    public static Iterable<DeckProxy> getAllTinyLeadersDecks(Predicate<Deck> filter) {
        final List<DeckProxy> result = new ArrayList<>();
        if (filter == null) {
            filter = DeckFormat.TinyLeaders.hasLegalCardsPredicate(FModel.getPreferences().getPrefBoolean(FPref.ENFORCE_DECK_LEGALITY));
        } else {
            filter = filter.and(DeckFormat.TinyLeaders.hasLegalCardsPredicate(FModel.getPreferences().getPrefBoolean(FPref.ENFORCE_DECK_LEGALITY)));
        }
        addDecksRecursivelly("Tiny Leaders", GameType.TinyLeaders, result, "", FModel.getDecks().getTinyLeaders(), filter);
        return result;
    }

    public static Iterable<DeckProxy> getAllDuelCommanderDecks() {
        return getAllDuelCommanderDecks(null);
    }
    /** The Commander decks whose cards Duel Commander allows: its decks are kept with the Commander decks. */
    public static Iterable<DeckProxy> getAllDuelCommanderDecks(Predicate<Deck> filter) {
        final List<DeckProxy> result = new ArrayList<>();
        if (filter == null) {
            filter = DeckFormat.DuelCommander.hasLegalCardsPredicate(FModel.getPreferences().getPrefBoolean(FPref.ENFORCE_DECK_LEGALITY));
        } else {
            filter = filter.and(DeckFormat.DuelCommander.hasLegalCardsPredicate(FModel.getPreferences().getPrefBoolean(FPref.ENFORCE_DECK_LEGALITY)));
        }
        addDecksRecursivelly("Commander", GameType.DuelCommander, result, "", FModel.getDecks().getCommander(), filter);
        return result;
    }

    public static Iterable<DeckProxy> getAllTinyLeadersRebornDecks() {
        return getTinyLeadersRebornDecks(false);
    }

    /** Include unfinished decks explicitly saved under TLR, and legal decks saved before format tagging. */
    public static Iterable<DeckProxy> getTinyLeadersRebornDecksForEditing() {
        return getTinyLeadersRebornDecks(true);
    }

    private static Iterable<DeckProxy> getTinyLeadersRebornDecks(boolean includeUnfinished) {
        final List<DeckProxy> result = new ArrayList<>();
        addDecksRecursivelly("Tiny Leaders", GameType.TinyLeadersReborn, result, "", FModel.getDecks().getTinyLeaders(),
                deck -> isTinyLeadersRebornDeck(deck, includeUnfinished));
        return result;
    }

    static boolean isTinyLeadersRebornDeck(Deck deck, boolean includeUnfinished) {
        return (includeUnfinished && deck.getDeckFormat() == DeckFormat.TinyLeadersReborn)
                || DeckFormat.TinyLeadersReborn.getDeckConformanceProblem(deck) == null;
    }

    public static Iterable<DeckProxy> getAllBrawlDecks() {
        return getAllBrawlDecks(null);
    }
    public static Iterable<DeckProxy> getAllBrawlDecks(Predicate<Deck> filter) {
        final List<DeckProxy> result = new ArrayList<>();
        if (filter == null) {
            filter = DeckFormat.Brawl.hasLegalCardsPredicate(FModel.getPreferences().getPrefBoolean(FPref.ENFORCE_DECK_LEGALITY));
        } else {
            filter = filter.and(DeckFormat.Brawl.hasLegalCardsPredicate(FModel.getPreferences().getPrefBoolean(FPref.ENFORCE_DECK_LEGALITY)));
        }
        addDecksRecursivelly("Brawl", GameType.Brawl, result, "", FModel.getDecks().getBrawl(), filter);
        return result;
    }

    public static Iterable<DeckProxy> getAllSchemeDecks() {
        return getAllSchemeDecks(null);
    }
    public static Iterable<DeckProxy> getAllSchemeDecks(final Predicate<Deck> filter) {
        final List<DeckProxy> result = new ArrayList<>();
        addDecksRecursivelly("Scheme", GameType.Archenemy, result, "", FModel.getDecks().getScheme(), filter);
        return result;
    }

    public static Iterable<DeckProxy> getAllPlanarDecks() {
        return getAllPlanarDecks(null);
    }
    public static Iterable<DeckProxy> getAllPlanarDecks(final Predicate<Deck> filter) {
        final List<DeckProxy> result = new ArrayList<>();
        addDecksRecursivelly("Plane", GameType.Planechase, result, "", FModel.getDecks().getPlane(), filter);
        return result;
    }

    private static void addDecksRecursivelly(final String deckType, final GameType gameType, final List<DeckProxy> list, final String path, final IStorage<Deck> folder, final Predicate<Deck> filter) {
        for (final IStorage<Deck> f : folder.getFolders()) {
            final String subPath = (StringUtils.isBlank(path) ? "" : path) + "/" + f.getName();
            addDecksRecursivelly(deckType, gameType, list, subPath, f, filter);
        }

        for (final Deck d : folder) {
            if (filter == null || filter.test(d)) {
                list.add(new DeckProxy(d, deckType, gameType, path, folder, null));
            }
        }
    }

    // Consider using a direct predicate to manage DeckProxies (not this tunnel to collection of paper cards)
    public static final Predicate<DeckProxy> createPredicate(final Predicate<PaperCard> cardPredicate) {
        return input -> {
            for (final Entry<DeckSection, CardPool> deckEntry : input.getDeck()) {
                switch (deckEntry.getKey()) {
                case Main:
                case Sideboard:
                case Commander:
                    for (final Entry<PaperCard, Integer> poolEntry : deckEntry.getValue()) {
                        if (!cardPredicate.test(poolEntry.getKey())) {
                            return false; //all cards in deck must pass card predicate to pass deck predicate
                        }
                    }
                    break;
                default:
                    break; //ignore other sections
                }
            }
            return true;
        };
    }

    public void reloadFromStorage() {
        if (storage != null) {
            deck = storage.get(getName());
        }
        invalidateCache();
    }

    public void deleteFromStorage() {
        if (storage != null) {
            storage.delete(getName());
        }
    }

    private static class ThemeDeckGenerator extends DeckProxy {
        private final String name;
        public ThemeDeckGenerator(final String name0) {
            super();
            name = name0;
        }

        @Override
        public Deck getDeck() {
            final DeckGeneratorTheme gen = new DeckGeneratorTheme(FModel.getMagicDb().getCommonCards());
            gen.setSingleton(FModel.getPreferences().getPrefBoolean(FPref.DECKGEN_SINGLETONS));
            gen.setUseArtifacts(!FModel.getPreferences().getPrefBoolean(FPref.DECKGEN_ARTIFACTS));
            final Deck deck = new Deck();
            final StringBuilder errorBuilder = new StringBuilder();
            deck.getMain().addAll(gen.getThemeDeck(this.getName(), 60, errorBuilder));
            deck.optimiseCardArt(null); // follow the Card Art Preference, coherent era and border
            if (errorBuilder.length() > 0) {
                throw new RuntimeException(errorBuilder.toString());
            }
            return deck;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public String toString() {
            return name;
        }

        @Override
        public boolean isGeneratedDeck() {
            return true;
        }
    }

    public static List<DeckProxy> getAllThemeDecks() {
        final List<DeckProxy> decks = new ArrayList<>();
        for (final String s : DeckGeneratorTheme.getThemeNames()) {
            decks.add(new ThemeDeckGenerator(s));
        }
        return decks;
    }

    @SuppressWarnings("unchecked")
    public static List<DeckProxy> getAllPreconstructedDecks(final IStorage<PreconDeck> iStorage) {
        final List<DeckProxy> decks = new ArrayList<>();
        for (final PreconDeck preconDeck : iStorage) {
            decks.add(new DeckProxy(preconDeck, "Precon", (Function<IHasName, Deck>)(Object) (Function<PreconDeck, Deck>) PreconDeck::getDeck, null, iStorage));
        }
        return decks;
    }

    public static List<DeckProxy> getAllQuestEventAndChallenges() {
        final List<DeckProxy> decks = new ArrayList<>();
        final QuestController quest = FModel.getQuest();
        for (final QuestEvent e : quest.getDuelsManager().getAllDuels()) {
            decks.add(new DeckProxy(e.getEventDeck(), "Quest Event", null, null));
        }
        for (final QuestEvent e : quest.getChallenges()) {
            decks.add(new DeckProxy(e.getEventDeck(), "Quest Event", null, null));
        }
        return decks;
    }

    public static Map<DeckProxy, Pair<List<String>, List<String>>> getAllQuestChallenges() {
        final Map<DeckProxy, Pair<List<String>, List<String>>> deckMap = new HashMap<>();
        final QuestController quest = FModel.getQuest();
        for (final QuestEvent e : quest.getChallenges()) {
            Pair<List<String>, List<String>> extras = new ImmutablePair<>(e.getHumanExtraCards(), e.getAiExtraCards());
            deckMap.put(new DeckProxy(e.getEventDeck(), "Quest Event", null, null), extras);
        }
        return deckMap;
    }

    public static List<DeckProxy> getNonEasyQuestDuelDecks() {
        final List<DeckProxy> decks = new ArrayList<>();
        final QuestController quest = FModel.getQuest();
        for (final QuestEvent e : quest.getDuelsManager().getDuels(QuestEventDifficulty.MEDIUM)) {
            decks.add(new DeckProxy(e.getEventDeck(), "Quest Event", null, null));
        }
        for (final QuestEvent e : quest.getDuelsManager().getDuels(QuestEventDifficulty.HARD)) {
            decks.add(new DeckProxy(e.getEventDeck(), "Quest Event", null, null));
        }
        for (final QuestEvent e : quest.getDuelsManager().getDuels(QuestEventDifficulty.EXPERT)) {
            decks.add(new DeckProxy(e.getEventDeck(), "Quest Event", null, null));
        }
        return decks;
    }

    public static List<DeckProxy> getAllGeneticAIDecks() {
        final List<DeckProxy> decks = new ArrayList<>();
        final IStorage<Deck> genetic = FModel.getDecks().getGeneticAIDecks();
        addDecksRecursivelly("Constructed", GameType.Constructed, decks, "", genetic, null);
        return decks;
    }

    public static List<DeckProxy> getAllCustomStarterDecks() {
        final List<DeckProxy> decks = new ArrayList<>();
        final IStorage<Deck> easy = FModel.getDecks().getCustomStarterDecks();
        addDecksRecursivelly("Constructed", GameType.Constructed, decks, "", easy, null);
        return decks;
    }

    @SuppressWarnings("unchecked")
    public static List<DeckProxy> getAllSealedDecks() {
        final List<DeckProxy> humanDecks = new ArrayList<>();
        final IStorage<DeckGroup> sealed = FModel.getDecks().getSealed();

        // Since AI decks are tied directly to the human choice,
        // they're just mapped in a parallel map and grabbed when the game starts.
        for (final DeckGroup d : sealed) { //TODO: Simplify the method references used by this constructor.
            humanDecks.add(new DeckProxy(d, "Sealed", (Function<IHasName, Deck>)(Object) (Function<DeckGroup, Deck>) DeckGroup::getHumanDeck, GameType.Sealed, sealed));
        }
        return humanDecks;
    }

    public static List<DeckProxy> getAllQuestDecks(final IStorage<Deck> storage) {
        final List<DeckProxy> decks = new ArrayList<>();
        if (storage != null) {
            for (final Deck deck : storage) {
                decks.add(new DeckProxy(deck, "Quest", GameType.Quest, storage));
            }
        }
        return decks;
    }

    @SuppressWarnings("unchecked")
    public static List<DeckProxy> getAllDraftDecks() {
        final List<DeckProxy> decks = new ArrayList<>();
        final IStorage<DeckGroup> draft = FModel.getDecks().getDraft();
        for (final DeckGroup d : draft) {
            decks.add(new DeckProxy(d, "Draft", ((Function<IHasName, Deck>)(Object) (Function<DeckGroup, Deck>) DeckGroup::getHumanDeck), GameType.Draft, draft));
        }
        return decks;
    }

    public static List<DeckProxy> getAllNetworkEventDecks() {
        final List<DeckProxy> decks = new ArrayList<>();
        final IStorage<Deck> networkEvent = FModel.getDecks().getNetworkEventDecks();
        for (final Deck d : networkEvent) {
            decks.add(new DeckProxy(d, "Event", GameType.Draft, networkEvent));
        }
        return decks;
    }

    @SuppressWarnings("unchecked")
    public static List<DeckProxy> getWinstonDecks(final IStorage<DeckGroup> draft) {
        final List<DeckProxy> decks = new ArrayList<>();
        for (final DeckGroup d : draft) {
            decks.add(new DeckProxy(d, "Winston", ((Function<IHasName, Deck>)(Object) (Function<DeckGroup, Deck>) DeckGroup::getHumanDeck), GameType.Winston, draft));
        }
        return decks;
    }

    public static List<DeckProxy> getNetDecks(final NetDeckCategory category) {
        final List<DeckProxy> decks = new ArrayList<>();
        if (category != null) {
            addDecksRecursivelly("Constructed", GameType.Constructed, decks, "", category, null);
        }
        return decks;
    }

    public static List<DeckProxy> getNetArchiveCommanderDecks(final NetDeckArchiveCommander category) {
        final List<DeckProxy> decks = new ArrayList<>();
        if (category != null) {
            addDecksRecursivelly("Commander", GameType.Commander, decks, "", category, null);
        }
        return decks;
    }

    public static List<DeckProxy> getNetArchiveStandardDecks(final NetDeckArchiveStandard category) {
        final List<DeckProxy> decks = new ArrayList<>();
        if (category != null) {
            addDecksRecursivelly("Constructed", GameType.Constructed, decks, "", category, null);
        }
        return decks;
    }

    public static List<DeckProxy> getNetArchiveModernDecks(final NetDeckArchiveModern category) {
        final List<DeckProxy> decks = new ArrayList<>();
        if (category != null) {
            addDecksRecursivelly("Constructed", GameType.Constructed, decks, "", category, null);
        }
        return decks;
    }
    public static List<DeckProxy> getNetArchivePioneerDecks(final NetDeckArchivePioneer category) {
        final List<DeckProxy> decks = new ArrayList<>();
        if (category != null) {
            addDecksRecursivelly("Constructed", GameType.Constructed, decks, "", category, null);
        }
        return decks;
    }

    public static List<DeckProxy> getNetArchivePauperDecks(final NetDeckArchivePauper category) {
        final List<DeckProxy> decks = new ArrayList<>();
        if (category != null) {
            addDecksRecursivelly("Constructed", GameType.Constructed, decks, "", category, null);
        }
        return decks;
    }

    public static List<DeckProxy> getNetArchiveLegacyDecks(final NetDeckArchiveLegacy category) {
        final List<DeckProxy> decks = new ArrayList<>();
        if (category != null) {
            addDecksRecursivelly("Constructed", GameType.Constructed, decks, "", category, null);
        }
        return decks;
    }

    public static List<DeckProxy> getNetArchiveVintageDecks(final NetDeckArchiveVintage category) {
        final List<DeckProxy> decks = new ArrayList<>();
        if (category != null) {
            addDecksRecursivelly("Constructed", GameType.Constructed, decks, "", category, null);
        }
        return decks;
    }

    public static List<DeckProxy> getNetArchiveBlockDecks(final NetDeckArchiveBlock category) {
        final List<DeckProxy> decks = new ArrayList<>();
        if (category != null) {
            addDecksRecursivelly("Constructed", GameType.Constructed, decks, "", category, null);
        }
        return decks;
    }

    public static CardEdition getDefaultLandSet(Deck deck) {
        List<CardEdition> availableEditions = new ArrayList<>();

        for (PaperCard c : deck.getAllCardsInASinglePool().toFlatList()) {
            CardEdition edition = FModel.getMagicDb().getEditions().get(c.getEdition());
            if (edition == null || !edition.hasBasicLands())
                continue;
            availableEditions.add(edition);
        }

        CardEdition randomLandSet = CardEdition.Predicates.getRandomSetWithAllBasicLands(availableEditions);
        if (randomLandSet == null) {
            CardEdition preferredArtEdition = CardEdition.Predicates.getPreferredArtEditionWithAllBasicLands();
            return preferredArtEdition != null ? preferredArtEdition : FModel.getMagicDb().getEditions().get("JMP");
        }
        return randomLandSet;
    }

    public static final Predicate<DeckProxy> IS_WHITE = deck -> {
        final ColorSet cs = deck.getColor();
        return cs != null && cs.hasAnyColor(MagicColor.WHITE);
    };
    public static final Predicate<DeckProxy> IS_BLUE = deck -> {
        final ColorSet cs = deck.getColor();
        return cs != null && cs.hasAnyColor(MagicColor.BLUE);
    };
    public static final Predicate<DeckProxy> IS_BLACK = deck -> {
        final ColorSet cs = deck.getColor();
        return cs != null && cs.hasAnyColor(MagicColor.BLACK);
    };
    public static final Predicate<DeckProxy> IS_RED = deck -> {
        final ColorSet cs = deck.getColor();
        return cs != null && cs.hasAnyColor(MagicColor.RED);
    };
    public static final Predicate<DeckProxy> IS_GREEN = deck -> {
        final ColorSet cs = deck.getColor();
        return cs != null && cs.hasAnyColor(MagicColor.GREEN);
    };
    public static final Predicate<DeckProxy> IS_COLORLESS = deck -> {
        final ColorSet cs = deck.getColor();
        return cs != null && cs.getColor() == 0;
    };
    public static final Predicate<DeckProxy> IS_MULTICOLOR = deck -> {
        final ColorSet cs = deck.getColor();
        return cs != null && BinaryUtil.bitCount(cs.getColor()) > 1;
    };

    @Override
    public String getImageKey(boolean altState) {
        return null;
    }
}
