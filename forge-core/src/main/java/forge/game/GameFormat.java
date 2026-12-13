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
package forge.game;

import com.google.common.collect.Lists;
import forge.StaticData;
import forge.card.CardDb;
import forge.card.CardEdition;
import forge.card.CardEdition.EditionEntry;
import forge.card.CardRarity;
import forge.deck.CardPool;
import forge.deck.Deck;
import forge.deck.DeckFormat;
import forge.deck.DeckSection;
import forge.item.PaperCard;
import forge.item.PaperCardPredicates;
import forge.util.Aggregates;
import forge.util.FileSection;
import forge.util.FileUtil;
import forge.util.IterableUtil;
import forge.util.Localizer;
import forge.util.storage.StorageBase;
import forge.util.storage.StorageReaderRecursiveFolderWithUserFolder;
import org.apache.commons.lang3.Range;

import java.io.File;
import java.io.FilenameFilter;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.Map.Entry;
import java.util.function.Predicate;

public class GameFormat implements Comparable<GameFormat> {
    private final String name;
    public enum FormatType {
        SANCTIONED,
        CASUAL,
        ARCHIVED,
        DIGITAL,
        CUSTOM,
        /** The deck rules of an app mode or variant, referenced by name and left out of every format list */
        INTERNAL
    }
    public enum FormatSubType {
        BLOCK,
        STANDARD,
        EXTENDED,
        PAUPER,
        PIONEER,
        MODERN,
        LEGACY,
        VINTAGE,
        COMMANDER,
        PLANECHASE,
        VIDEOGAME,
        MTGO,
        ARENA,
        CUSTOM
    }

    // contains allowed sets, when empty allows all sets
    private FormatType formatType;
    private FormatSubType formatSubType;
    private String folder;

    protected final List<String> allowedSetCodes; // this is mutable to support quest mode set unlocks
    protected final List<CardRarity> allowedRarities;
    protected final List<String> bannedCardNames;
    protected final List<String> restrictedCardNames;
    protected final List<String> additionalCardNames; // for cards that are legal but not reprinted in any of the allowed Sets
    protected boolean restrictedLegendary = false;
    private final boolean declaresCardPool;
    private final DeckRules deckRules;
    private final DeckFormat deckFormat;
    private Date effectiveDate;
    private final static SimpleDateFormat formatter = new SimpleDateFormat("yyyy-MM-dd");
    private final static String DEFAULTDATE = "1990-01-01";

    protected final transient List<String> allowedSetCodes_ro;
    protected final transient List<String> bannedCardNames_ro;
    protected final transient List<String> restrictedCardNames_ro;
    protected final transient List<String> additionalCardNames_ro;

    protected final transient Predicate<PaperCard> filterRules;
    protected final transient Predicate<PaperCard> filterPrinted;

    private final int index;

    public GameFormat(final String fName, final Iterable<String> sets, final List<String> bannedCards) {
        this(fName, parseDate(DEFAULTDATE), sets, bannedCards, null, false, null, null, 0, FormatType.CUSTOM, FormatSubType.CUSTOM);
    }
    
    public static final GameFormat NoFormat = new GameFormat("(none)", parseDate(DEFAULTDATE) , null, null, null, false
            , null, null, Integer.MAX_VALUE, FormatType.CUSTOM, FormatSubType.CUSTOM);
    
    /**
     * Rules on the whole deck, on top of which cards are legal. The points of its cards in cardPoints must not exceed
     * maxPoints. The cards in bannedAsCommander and bannedAsCompanion are legal in the deck but not as its commander
     * or its companion (Duel Commander).
     * <p>
     * deckSize, sideboard, maxCopies and sections are null when neither the file nor a format it inherits from
     * declares them. An unchecked sideboard is 0 to Integer.MAX_VALUE, and maxCopies is
     * Integer.MAX_VALUE for any number. A null maxManaValue means no limit.
     */
    public record DeckRules(int maxPoints, Map<String, Integer> cardPoints,
                            List<String> bannedAsCommander, List<String> bannedAsCompanion, boolean commandZone,
                            Range<Integer> deckSize, Range<Integer> sideboard, Integer maxCopies,
                            Set<DeckSection> sections, Integer maxManaValue, boolean planeswalkerCommanders,
                            boolean signatureSpell, boolean sideboardCompanionOnly, boolean draftedExtraSections,
                            boolean draftedCommanders, boolean allowCustomCards) {
        public static final DeckRules NONE = new DeckRules(0, Map.of(), List.of(), List.of(), false,
                null, null, null, null, null, false, false, false, false, false, false);
    }

    public GameFormat(final String fName, final Date effectiveDate, final Iterable<String> sets, final List<String> bannedCards,
                      final List<String> restrictedCards, Boolean restrictedLegendary, final List<String> additionalCards,
                      final List<CardRarity> rarities, int compareIdx, FormatType formatType, FormatSubType formatSubType) {
        this(fName, effectiveDate, sets, bannedCards, restrictedCards, restrictedLegendary, additionalCards, rarities,
                compareIdx, formatType, formatSubType, DeckRules.NONE);
    }

    public GameFormat(final String fName, final Date effectiveDate, final Iterable<String> sets, final List<String> bannedCards,
                      final List<String> restrictedCards, Boolean restrictedLegendary, final List<String> additionalCards,
                      final List<CardRarity> rarities, int compareIdx, FormatType formatType, FormatSubType formatSubType,
                      final DeckRules deckRules) {
        this.deckRules = deckRules;
        // The reader passes null for a pool key the file leaves out
        this.declaresCardPool = sets != null || bannedCards != null || restrictedCards != null
                || additionalCards != null || rarities != null;
        this.index = compareIdx;
        this.formatType = formatType;
        this.formatSubType = formatSubType;
        this.name = fName;
        this.effectiveDate = effectiveDate;

        if (sets != null) {
            StaticData data = StaticData.instance();
            Set<String> parsedSets = new HashSet<>();
            for (String set : sets) {
                if (data.getCardEdition(set) == null) {
                    System.out.println("Set " + set + " in format " + fName + " does not match any valid editions!");
                    continue;
                }
                parsedSets.add(set);
            }
            allowedSetCodes = Lists.newArrayList(parsedSets);
        } else {
            allowedSetCodes = new ArrayList<>();
        }

        bannedCardNames = bannedCards == null ? new ArrayList<>() : Lists.newArrayList(bannedCards);
        restrictedCardNames = restrictedCards == null ? new ArrayList<>() : Lists.newArrayList(restrictedCards);
        allowedRarities = rarities == null ? new ArrayList<>() : rarities;
        this.restrictedLegendary = restrictedLegendary;
        additionalCardNames = additionalCards == null ? new ArrayList<>() : Lists.newArrayList(additionalCards);

        this.allowedSetCodes_ro = Collections.unmodifiableList(allowedSetCodes);
        this.bannedCardNames_ro = Collections.unmodifiableList(bannedCardNames);
        this.restrictedCardNames_ro = Collections.unmodifiableList(restrictedCardNames);
        this.additionalCardNames_ro = Collections.unmodifiableList(additionalCardNames);

        this.filterRules = this.buildFilterRules();
        this.filterPrinted = this.buildFilterPrinted();
        this.deckFormat = new DeckFormat(this);
    }

    protected Predicate<PaperCard> buildFilter(boolean printed) {
        if (!hasCardFilter()) {
            return card -> true;
        }
        Predicate<PaperCard> p = PaperCardPredicates.names(this.getBannedCardNames()).negate();

        if (FormatSubType.ARENA.equals(this.getFormatSubType())) {
            p = p.and(PaperCardPredicates.IS_UNREBALANCED.negate());
        } else if (declaresCardPool) {
            p = p.and(PaperCardPredicates.IS_REBALANCED.negate());
        }

        if (!this.getAllowedSetCodes().isEmpty()) {
            p = p.and(printed ?
                    PaperCardPredicates.printedInSets(this.getAllowedSetCodes(), printed) :
                    StaticData.instance().getCommonCards().wasPrintedInSets(this.getAllowedSetCodes()));
        }
        if (!this.getAllowedRarities().isEmpty()) {
            List<Predicate<? super PaperCard>> crp = Lists.newArrayList();
            for (CardRarity cr: this.getAllowedRarities()) {
                crp.add(StaticData.instance().getCommonCards().wasPrintedAtRarity(cr));
            }
            p = p.and(IterableUtil.<PaperCard>or(crp));
        }
        if (!this.getAdditionalCards().isEmpty()) {
            p = p.or(PaperCardPredicates.names(this.getAdditionalCards()));
        }
        final Integer maxManaValue = deckRules.maxManaValue();
        if (maxManaValue != null) {
            // Each face on its own, because a split card's mana value is the sum of its halves
            p = p.and(PaperCardPredicates.fromRules(rules -> rules.getMainPart().getManaCost().getCMC() <= maxManaValue
                    && (rules.getOtherPart() == null || rules.getOtherPart().getManaCost().getCMC() <= maxManaValue)));
        }
        return p;
    }

    /** False when the card filter passes every card. */
    public boolean hasCardFilter() {
        return declaresCardPool || deckRules.maxManaValue() != null || FormatSubType.ARENA.equals(formatSubType);
    }

    private Predicate<PaperCard> buildFilterPrinted() {
        return buildFilter(true);
    }

    private Predicate<PaperCard> buildFilterRules() {
        return buildFilter(false);
    }

    public String getName() {
        return this.name;
    }

    private static Date parseDate(String date) {
        if (date.length() <= 7)
            date = date + "-01";
        try {
            return formatter.parse(date);
        } catch (ParseException e) {
            return new Date();
        }
    }

    public Date getEffectiveDate() { return effectiveDate;  }

    /** The folder of the format's file, relative to the formats or user formats folder, with / between names. Null for a format built in code. */
    public String getFolder() { return folder; }

    public FormatType getFormatType() {
        return this.formatType;
    }

    public FormatSubType getFormatSubType() {
        return this.formatSubType;
    }

    public List<String> getAllowedSetCodes() {
        return this.allowedSetCodes_ro;
    }

    public List<String> getBannedCardNames() {
        return this.bannedCardNames_ro;
    }

    public DeckRules getDeckRules() {
        return deckRules;
    }

    public DeckFormat getDeckFormat() {
        return deckFormat;
    }

    public List<String> getBannedAsCommanderCardNames() {
        return deckRules.bannedAsCommander();
    }

    public List<String> getBannedAsCompanionCardNames() {
        return deckRules.bannedAsCompanion();
    }

    public List<String> getRestrictedCards() {
        return restrictedCardNames_ro;
    }

    public Boolean isRestrictedLegendary() {
        return restrictedLegendary;
    }

    public List<String> getAdditionalCards() {
        return additionalCardNames_ro;
    }

    /** The points cap a deck must stay within, or 0 when the format has no points list. */
    public int getMaxPoints() {
        return deckRules.cardPoints().isEmpty() ? 0 : deckRules.maxPoints();
    }

    public int getDeckPoints(final Iterable<Entry<PaperCard, Integer>> cards) {
        int total = 0;
        for (final Entry<PaperCard, Integer> entry : cards) {
            final String name = StaticData.instance().getCommonCards().getNormalizedName(entry.getKey().getName());
            total += deckRules.cardPoints().getOrDefault(name, 0) * entry.getValue();
        }
        return total;
    }

    public List<CardRarity> getAllowedRarities() {
        return allowedRarities;
    }

    public List<PaperCard> getAllCards() {
        StaticData.instance().ensureAllCardsLoaded();
        List<PaperCard> cards = new ArrayList<>();
        for (String setCode : allowedSetCodes_ro) {
            CardEdition edition = StaticData.instance().getEditions().get(setCode);
            if (edition != null) {
                for (EditionEntry card : edition.getObtainableCards()) {
                    if (!bannedCardNames_ro.contains(card.name())) {
                        PaperCard pc = StaticData.instance().fetchCard(card.name(), setCode, card.collectorNumber());
                        if (pc != null && !StaticData.instance().isHidden(pc)) {
                            cards.add(pc);
                        }
                    }
                }
            }
        }
        return cards;
    }

    public Predicate<PaperCard> getFilterRules() {
        return this.filterRules;
    }

    public Predicate<PaperCard> getFilterPrinted() {
        return this.filterPrinted;
    }

    public boolean isSetLegal(final String setCode) {
        return this.getAllowedSetCodes().isEmpty() || this.getAllowedSetCodes().contains(setCode);
    }
    
    public boolean isDeckLegal(final Deck deck) {
        final CardPool allCards = deck.getAllCardsInASinglePool();
        return getPoolLegalityProblem(allCards) == null && followsDeclaredSizeAndCopies(deck, allCards);
    }

    /**
     * The deck size and copy limit the file declares or inherits. Command-zone formats are left to their DeckFormat,
     * which counts the commanders.
     */
    private boolean followsDeclaredSizeAndCopies(final Deck deck, final CardPool allCards) {
        if (deckRules.commandZone()) {
            return true;
        }
        if (deckRules.deckSize() != null && !deckRules.deckSize().contains(deck.getMain().countAll())) {
            return false;
        }
        if (deckRules.maxCopies() == null) {
            return true;
        }
        final CardDb cards = StaticData.instance().getCommonCards();
        for (final Entry<String, Integer> named : Aggregates.groupSumBy(allCards, pc -> cards.getNormalizedName(pc.getName()))) {
            final PaperCard card = cards.getCard(named.getKey());
            if (card != null && named.getValue() > deckFormat.getMaxCardCopies(card)) {
                return false;
            }
        }
        return true;
    }

    /** The pool is passed in so a caller checking one deck against many formats builds it once. */
    private String getPoolLegalityProblem(final CardPool allCards) {
        // Check filter rules
        {
            final List<PaperCard> erroneousCI = new ArrayList<>();
            for (Entry<PaperCard, Integer> poolEntry : allCards) {
                if (!getFilterRules().test(poolEntry.getKey())) {
                    erroneousCI.add(poolEntry.getKey());
                }
            }
            if (erroneousCI.size() > 0) {
                final StringBuilder sb = new StringBuilder(Localizer.getInstance().getMessage("lblFormatIllegalCards") + "\n");
                for (final PaperCard cp : erroneousCI) {
                    sb.append("\n").append(cp.getDisplayName());
                }
                return sb.toString();
            }
        }
        // Check number of restricted and legendary-restricted cards
        if(!getRestrictedCards().isEmpty() || isRestrictedLegendary() ) {
            final List<PaperCard> erroneousRestricted = new ArrayList<>();
            for (Entry<PaperCard, Integer> poolEntry : allCards) {
                boolean isRestricted = getRestrictedCards().contains(poolEntry.getKey().getName());
                boolean isLegendaryNonPlaneswalker = poolEntry.getKey().getRules().getType().isLegendary()
                        && !poolEntry.getKey().getRules().getType().isPlaneswalker() && isRestrictedLegendary();
                if( poolEntry.getValue() > 1 && (isRestricted || isLegendaryNonPlaneswalker)) {
                    erroneousRestricted.add(poolEntry.getKey());
                }
            }
            if (erroneousRestricted.size() > 0) {
                final StringBuilder sb = new StringBuilder(Localizer.getInstance().getMessage("lblFormatRestrictedCopies") + "\n");
                for (final PaperCard cp : erroneousRestricted) {
                    sb.append("\n").append(cp.getDisplayName());
                }
                return sb.toString();
            }
        }
        if (getMaxPoints() > 0) {
            return getPointsProblem(allCards);
        }
        return null;
    }

    /** Points are counted by card name, so different printings of a card add up. */
    private String getPointsProblem(final CardPool allCards) {
        final int total = getDeckPoints(allCards);
        if (total > getMaxPoints()) {
            final CardDb cards = StaticData.instance().getCommonCards();
            final Set<String> names = new TreeSet<>();
            for (final Entry<PaperCard, Integer> entry : allCards) {
                names.add(cards.getNormalizedName(entry.getKey().getName()));
            }
            final StringBuilder sb = new StringBuilder();
            for (final String name : names) {
                final Integer points = deckRules.cardPoints().get(name);
                if (points != null) {
                    sb.append("\n").append(name).append(" (").append(points).append(")");
                }
            }
            return Localizer.getInstance().getMessage("lblFormatOverPoints", total, getMaxPoints()) + "\n" + sb;
        }
        return null;
    }

    /**
     * Check the cards of a deck in this GameFormat.
     * Will check each card's set legality, and ensure no banned and max one of each restricted card exists.
     * Also checks the points cap. Deck size and copy limits are the DeckFormat's to check.
     * @param deck The deck to analyse
     * @return An error string describing the errors and associated cards, or null if no errors
     */
    public String getDeckConformanceProblem(final Deck deck) {
        if (deck == null) {
            return "is not selected";
        }
        return getPoolLegalityProblem(deck.getAllCardsInASinglePool());
    }

    @Override
    public String toString() {
        return this.name;
    }

    @Override
    public int compareTo(GameFormat other) {
        if (null == other) {
            return 1;
        }

        if (other.formatType != formatType){
            return formatType.compareTo(other.formatType);
        }
        if (other.formatSubType != formatSubType){
            return formatSubType.compareTo(other.formatSubType);
        }
        if (formatType.equals(FormatType.ARCHIVED)){
            int compareDates = this.effectiveDate.compareTo(other.effectiveDate);
            if (compareDates != 0)
                return compareDates;
            return (this.index - other.index);
        }
        return name.compareTo(other.name);
        //return index - other.index;
    }

    public int getIndex() {
        return index;
    }

    /** The form in which format names are compared: case-insensitive and without spaces. */
    public static String normalizeName(final String name) {
        return name.replace(" ", "").toLowerCase(Locale.ROOT);
    }

    public static class Reader extends StorageReaderRecursiveFolderWithUserFolder<GameFormat> {
        List<GameFormat> naturallyOrdered = new ArrayList<>();
        boolean includeArchived;
        private List<String> coreFormats = new ArrayList<>();
        {
            coreFormats.add("Standard.txt");
            coreFormats.add("Pioneer.txt");
            coreFormats.add("Historic.txt");
            coreFormats.add("Modern.txt");
            coreFormats.add("Legacy.txt");
            coreFormats.add("Vintage.txt");
            coreFormats.add("Commander.txt");
            coreFormats.add("Extended.txt");
            coreFormats.add("Brawl.txt");
            coreFormats.add("Oathbreaker.txt");
            coreFormats.add("DuelCommander.txt");
            coreFormats.add("Premodern.txt");
            coreFormats.add("Pauper.txt");
            coreFormats.add("PreDH.txt");
            coreFormats.add("Canadian Highlander.txt");
            coreFormats.add("TinyLeaders.txt");
        }
        private final Set<String> internalNames = new HashSet<>();
        /** Each loaded name by its normalized form. Built-in files are read first, so they win a collision. */
        private final Map<String, String> loadedNames = new HashMap<>();
        /** A format file read before the format whose card pool it takes, kept until readAll can build it. */
        private record CardPoolFormat(String cardPool, String title, Date date, List<String> bannedCards,
                List<String> restrictedCards, boolean restrictedLegendary, List<String> additionalCards, int index,
                FormatType formatType, FormatSubType formatSubType, DeckRules deckRules, String folder) {
        }
        private final List<CardPoolFormat> cardPoolFormats = new ArrayList<>();
        /** A format file's header and own lines, kept until readAll has read every file it can inherit from. */
        private record FormatFile(String title, Date date, int index, FormatType formatType, FormatSubType formatSubType,
                String folder, boolean userFile, List<String> lines) {
        }
        private final Map<String, FormatFile> builtInFiles = new HashMap<>();
        private final Map<String, FormatFile> userFiles = new HashMap<>();
        private final Map<FormatFile, FileSection> resolvedSections = new HashMap<>();
        /** The format every other file inherits from unless it extends another. */
        private static final String ROOT_FORMAT = "Constructed";
        /** The keys a file inherits when it declares none of the group, each alias with the key it stands for. */
        private static final List<Set<String>> INHERITED_KEYS = List.of(Set.of("sets"), Set.of("banned"), Set.of("restricted"),
                Set.of("restrictedlegendary"), Set.of("additional"), Set.of("rarities"), Set.of("points"), Set.of("maxpoints"),
                Set.of("cardpool"), Set.of("commandzone"), Set.of("decksize", "mindecksize"),
                Set.of("sideboard"), Set.of("maxcopies", "singleton"), Set.of("sections"), Set.of("maxmanavalue"),
                Set.of("planeswalkercommanders"), Set.of("signaturespell"), Set.of("sideboardcompaniononly"),
                Set.of("draftedextrasections"), Set.of("draftedcommanders"), Set.of("allowcustomcards"),
                Set.of("bannedascommander"), Set.of("bannedascompanion"));
        
        public Reader(File forgeFormats, File customFormats, boolean includeArchived) {
            super(forgeFormats, customFormats, GameFormat::getName);
            this.includeArchived=includeArchived;
        }

        @Override
        protected GameFormat read(File file) {
            // A file the user put in their own formats folder always loads
            final boolean userFile = userDirectory != null && file.toPath().startsWith(userDirectory.toPath());
            final boolean internalFile = !userFile && file.toPath().startsWith(directory.toPath().resolve("Internal"));
            if (!includeArchived && !userFile && !internalFile && !coreFormats.contains(file.getName())) {
                return null;
            }
            final Map<String, List<String>> contents = FileSection.parseSections(FileUtil.readFile(file));
            List<String> formatStrings = contents.get("format");
            if (formatStrings == null){
                return null;
            }
            FileSection section = FileSection.parse(formatStrings, FileSection.COLON_KV_SEPARATOR);
            String title = section.get("name");
            FormatType formatType;
            try {
                formatType = FormatType.valueOf(section.get("type").toUpperCase());
            } catch (Exception e) {
                if ("HISTORIC".equals(section.get("type").toUpperCase())) {
                    System.out.println("Historic is no longer used as a format Type. Please update " + file.getAbsolutePath() + " to use 'Archived' instead");
                    formatType = FormatType.ARCHIVED;
                } else {
                    formatType = FormatType.CUSTOM;
                }
            }
            // Built-in files are read first, so every internal name is known before any user file
            if (userFile && internalNames.contains(title)) {
                System.out.println("Format file " + file.getAbsolutePath() + " is ignored, because " + title + " is the name of a format Forge uses internally");
                return null;
            }
            if (!userFile && formatType == FormatType.INTERNAL) {
                internalNames.add(title);
            }
            if (title != null) {
                final String loaded = loadedNames.putIfAbsent(normalizeName(title), title);
                if (loaded != null && !loaded.equals(title)) {
                    System.err.println("Format file " + file.getAbsolutePath() + " is ignored, because its name " + title + " matches the format " + loaded);
                    return null;
                }
            }
            FormatSubType formatsubType;
            try {
                formatsubType = FormatSubType.valueOf(section.get("subtype").toUpperCase());
            } catch (Exception e) {
                formatsubType = FormatSubType.CUSTOM;
            }
            int idx = section.getInt("order");
            String dateStr = section.get("effective");
            if (dateStr == null){
                dateStr = DEFAULTDATE;
            }
            Date date = parseDate(dateStr);
            final File root = file.toPath().startsWith(directory.toPath()) ? directory : userDirectory;
            final String folder = root.toPath().relativize(file.getParentFile().toPath()).toString().replace(File.separatorChar, '/');
            (userFile ? userFiles : builtInFiles).put(title, new FormatFile(title, date, idx, formatType, formatsubType, folder, userFile, formatStrings));
            return null;
        }

        /** Builds a format from its resolved keys, or keeps it for readAll when it takes another format's card pool. */
        private GameFormat build(final FormatFile file, final FileSection section) {
            final String title = file.title();
            List<String> sets = null; // default: all sets allowed
            List<String> bannedCards = null; // default: nothing banned
            List<String> restrictedCards = null; // default: nothing restricted
            Boolean restrictedLegendary = false;
            List<String> additionalCards = null; // default: nothing additional
            List<CardRarity> rarities = null;
            String strSets = section.get("sets");
            if ( null != strSets ) {
                sets = Arrays.asList(strSets.split(", "));
            }
            String strCars = section.get("banned");
            if ( strCars != null ) {
                bannedCards = Arrays.asList(strCars.split("; "));
            }
            
            strCars = section.get("restricted");
            if ( strCars != null ) {
                restrictedCards = Arrays.asList(strCars.split("; "));
            }

            Boolean strRestrictedLegendary = section.getBoolean("restrictedlegendary");
            if (strRestrictedLegendary != null) {
                restrictedLegendary = strRestrictedLegendary;
            }

            strCars = section.get("additional");
            if (strCars != null) {
                additionalCards = Arrays.asList(strCars.split("; "));
            }

            strCars = section.get("rarities");
            if (strCars != null) {
                CardRarity cr;
                rarities = Lists.newArrayList();
                for (String s: strCars.split(", ")) {
                    cr = CardRarity.smartValueOf(s);
                    if (!cr.name().equals("Unknown")) {
                        rarities.add(cr);
                    }
                }
            }

            final DeckRules deckRules = readDeckRules(section, title);
            final String cardPool = section.get("cardpool");
            if (cardPool != null) {
                cardPoolFormats.add(new CardPoolFormat(cardPool, title, file.date(), listOrEmpty(bannedCards), restrictedCards,
                        restrictedLegendary, listOrEmpty(additionalCards), file.index(), file.formatType(), file.formatSubType(), deckRules, file.folder()));
                return null;
            }
            GameFormat result = new GameFormat(title, file.date(), sets, bannedCards, restrictedCards, restrictedLegendary, additionalCards, rarities, file.index(), file.formatType(), file.formatSubType(), deckRules);
            result.folder = file.folder();
            return result;
        }

        private static List<String> listOrEmpty(final List<String> list) {
            return list == null ? List.of() : list;
        }

        /** The file's own keys plus each key it does not declare from the format it inherits from, resolved once per file. */
        private FileSection resolve(final FormatFile file, final Map<String, FormatFile> named, final Set<FormatFile> resolving) {
            FileSection section = resolvedSections.get(file);
            if (section != null) {
                return section;
            }
            section = FileSection.parse(file.lines(), FileSection.COLON_KV_SEPARATOR);
            resolving.add(file);
            final FormatFile parent = parentOf(file, section, named, resolving);
            if (parent != null) {
                section = withInheritedKeys(file.lines(), section, resolve(parent, named, resolving));
            }
            resolving.remove(file);
            resolvedSections.put(file, section);
            return section;
        }

        /** The format the file extends, else the built-in file a user file replaces, else Constructed. */
        private FormatFile parentOf(final FormatFile file, final FileSection section, final Map<String, FormatFile> named,
                                    final Set<FormatFile> resolving) {
            final FormatFile root = builtInFiles.get(ROOT_FORMAT);
            final String extendsName = section.get("extends");
            FormatFile parent;
            if (extendsName == null) {
                parent = file.userFile() ? builtInFiles.getOrDefault(file.title(), root) : root;
            } else if (section.contains("cardpool")) {
                System.out.println("Format " + file.title() + " declares both CardPool and Extends, so it extends " + ROOT_FORMAT);
                parent = root;
            } else {
                parent = named.get(normalizeName(extendsName));
                if (parent == null) {
                    System.out.println("Format " + file.title() + " extends " + extendsName + ", which does not exist, so it extends " + ROOT_FORMAT);
                    parent = root;
                } else if (resolving.contains(parent)) {
                    System.out.println("Format " + file.title() + " extends " + extendsName + ", which extends it, so it extends " + ROOT_FORMAT);
                    parent = root;
                }
            }
            return resolving.contains(parent) ? null : parent;
        }

        private static FileSection withInheritedKeys(final List<String> lines, final FileSection section, final FileSection parent) {
            final List<String> merged = new ArrayList<>(lines);
            for (final Set<String> keys : INHERITED_KEYS) {
                if (keys.stream().noneMatch(section::contains)) {
                    for (final String key : keys) {
                        if (parent.contains(key)) {
                            merged.add(key + ":" + parent.get(key));
                        }
                    }
                }
            }
            return FileSection.parse(merged, FileSection.COLON_KV_SEPARATOR);
        }

        private static DeckRules readDeckRules(final FileSection section, final String title) {
            final Map<String, Integer> cardPoints = new HashMap<>();
            final String points = section.get("points");
            if (points != null) {
                for (final String entry : points.split("; ")) {
                    final int split = entry.lastIndexOf('=');
                    try {
                        cardPoints.put(entry.substring(0, split).trim(), Integer.parseInt(entry.substring(split + 1).trim()));
                    } catch (RuntimeException e) {
                        System.out.println("Points entry " + entry + " in format " + title + " is not Name=Points");
                    }
                }
            }
            final int minMainDeckSize = section.getInt("mindecksize");
            Range<Integer> deckSize = readRange(section, "decksize", title);
            if (deckSize == null && minMainDeckSize > 0) {
                deckSize = Range.of(minMainDeckSize, Integer.MAX_VALUE);
            }
            Integer maxCopies = "any".equalsIgnoreCase(section.get("maxcopies")) ? Integer.valueOf(Integer.MAX_VALUE)
                    : readInteger(section, "maxcopies", title);
            if (maxCopies == null && section.getBoolean("singleton")) {
                maxCopies = 1;
            }
            return new DeckRules(section.getInt("maxpoints"), Map.copyOf(cardPoints),
                    readCardList(section, "bannedascommander"), readCardList(section, "bannedascompanion"),
                    section.getBoolean("commandzone"), deckSize, readRange(section, "sideboard", title), maxCopies,
                    readSections(section, title), readInteger(section, "maxmanavalue", title),
                    section.getBoolean("planeswalkercommanders"), section.getBoolean("signaturespell"),
                    section.getBoolean("sideboardcompaniononly"), section.getBoolean("draftedextrasections"),
                    section.getBoolean("draftedcommanders"), section.getBoolean("allowcustomcards"));
        }

        /** Reads N, N+ or N-M, or null when the key is missing or malformed. */
        private static Range<Integer> readRange(final FileSection section, final String key, final String title) {
            final String value = section.get(key);
            if (value == null) {
                return null;
            }
            final String range = value.trim();
            final int dash = range.indexOf('-');
            try {
                if (range.endsWith("+")) {
                    return Range.of(Integer.parseInt(range.substring(0, range.length() - 1).trim()), Integer.MAX_VALUE);
                }
                if (dash > 0) {
                    return Range.of(Integer.parseInt(range.substring(0, dash).trim()), Integer.parseInt(range.substring(dash + 1).trim()));
                }
                return Range.is(Integer.parseInt(range));
            } catch (NumberFormatException e) {
                System.out.println("Value " + value + " of " + key + " in format " + title + " is not N, N+ or N-M");
                return null;
            }
        }

        private static Integer readInteger(final FileSection section, final String key, final String title) {
            final String value = section.get(key);
            if (value == null) {
                return null;
            }
            try {
                return Integer.parseInt(value.trim());
            } catch (NumberFormatException e) {
                System.out.println("Value " + value + " of " + key + " in format " + title + " is not a number");
                return null;
            }
        }

        private static Set<DeckSection> readSections(final FileSection section, final String title) {
            final String value = section.get("sections");
            if (value == null) {
                return null;
            }
            final Set<DeckSection> sections = EnumSet.noneOf(DeckSection.class);
            for (final String name : value.split(",")) {
                final DeckSection deckSection = DeckSection.smartValueOf(name);
                if (deckSection == null) {
                    System.out.println("Section " + name.trim() + " in format " + title + " is not a deck section");
                } else {
                    sections.add(deckSection);
                }
            }
            return sections.isEmpty() ? null : Collections.unmodifiableSet(sections);
        }

        private static List<String> readCardList(final FileSection section, final String key) {
            final String cards = section.get(key);
            return cards == null ? List.of() : List.of(cards.split("; "));
        }

        /**
         * Builds every format once all files are read, because the files load in no fixed order and a file inherits
         * from another. A user file replaces the built-in file of its name, and Extends names the replacement. Formats
         * that take another's card pool build last, in passes until none builds, so a pool can come from such a format.
         */
        @Override
        public Map<String, GameFormat> readAll() {
            final Map<String, GameFormat> formats = super.readAll();
            final Map<String, FormatFile> named = new HashMap<>();
            for (final FormatFile file : builtInFiles.values()) {
                named.put(normalizeName(file.title()), file);
            }
            for (final FormatFile file : userFiles.values()) {
                named.put(normalizeName(file.title()), file);
            }
            for (final FormatFile file : named.values()) {
                final GameFormat format = build(file, resolve(file, named, new HashSet<>()));
                if (format != null) {
                    formats.put(format.getName(), format);
                }
            }
            final List<CardPoolFormat> pending = new ArrayList<>(cardPoolFormats);
            boolean built = true;
            while (built) {
                built = false;
                for (final Iterator<CardPoolFormat> it = pending.iterator(); it.hasNext(); ) {
                    final CardPoolFormat next = it.next();
                    final GameFormat base = formats.get(next.cardPool());
                    if (base != null) {
                        final GameFormat format = withCardPool(next, base);
                        formats.put(format.getName(), format);
                        it.remove();
                        built = true;
                    }
                }
            }
            for (final CardPoolFormat unbuilt : pending) {
                System.out.println("Format " + unbuilt.title() + " takes its card pool from " + unbuilt.cardPool() + ", which does not exist");
            }
            // From the map, so a format replaced by a user file is listed once
            for (final GameFormat format : formats.values()) {
                if (format.getFormatType() != FormatType.INTERNAL) {
                    naturallyOrdered.add(format);
                }
            }
            return formats;
        }

        private static GameFormat withCardPool(final CardPoolFormat format, final GameFormat base) {
            final List<String> banned = new ArrayList<>(base.getBannedCardNames());
            banned.addAll(format.bannedCards());
            final List<String> additional = new ArrayList<>(base.getAdditionalCards());
            additional.addAll(format.additionalCards());
            final GameFormat result = new GameFormat(format.title(), format.date(), base.getAllowedSetCodes(), banned,
                    format.restrictedCards(), format.restrictedLegendary(), additional, base.getAllowedRarities(),
                    format.index(), format.formatType(), format.formatSubType(), format.deckRules());
            result.folder = format.folder();
            return result;
        }

        @Override
        protected FilenameFilter getFileFilter() {
            return TXT_FILE_FILTER;
        }

        public static final FilenameFilter TXT_FILE_FILTER = (dir, name) -> name.endsWith(".txt") || dir.isDirectory();
    }

    public static class Collection extends StorageBase<GameFormat> {
        private List<GameFormat> naturallyOrdered;
        private List<GameFormat> reverseDateOrdered;
        private final Map<String, GameFormat> byNormalizedName = new HashMap<>();
        
        public Collection(GameFormat.Reader reader) {
            super("Format collections", reader);
            naturallyOrdered = reader.naturallyOrdered;
            for (GameFormat format : map.values()) {
                byNormalizedName.put(normalizeName(format.getName()), format);
            }
            reverseDateOrdered = new ArrayList<>(naturallyOrdered);
            naturallyOrdered.sort(Comparator.naturalOrder());
            reverseDateOrdered.sort(new InverseDateComparator());
        }

        public Iterable<GameFormat> getOrderedList() {
            return naturallyOrdered;
        }

        public Iterable<GameFormat> getReverseDateOrderedList() {
            return reverseDateOrdered;
        }

        private TreeMap<GameFormat.FormatType, List<GameFormat>> formatsTypeMap;
        public final Map<GameFormat.FormatType, List<GameFormat>> getFormatTypeMap() {
            if (formatsTypeMap == null) {
                formatsTypeMap = new TreeMap<>();
                for (GameFormat.FormatType formatType : GameFormat.FormatType.values())
                    if (formatType != FormatType.INTERNAL)
                        formatsTypeMap.put(formatType, new ArrayList<>());

                for (GameFormat format : this.naturallyOrdered) {
                    GameFormat.FormatType key = format.getFormatType();
                    List<GameFormat> formatsOfType = formatsTypeMap.get(key);
                    formatsOfType.add(format);
                }
            }
            return formatsTypeMap;
        }

        public Iterable<GameFormat> getSanctionedList() {
            List<GameFormat> coreList = new ArrayList<>();
            for (GameFormat format: naturallyOrdered) {
                if (format.getFormatType().equals(FormatType.SANCTIONED)){
                    coreList.add(format);
                }
            }
            return coreList;
        }

        public Iterable<GameFormat> getFilterList() {
            List<GameFormat> coreList = new ArrayList<>();
            for (GameFormat format: naturallyOrdered) {
                if (!format.getFormatType().equals(FormatType.ARCHIVED)
                        &&!format.getFormatType().equals(FormatType.DIGITAL)){
                    coreList.add(format);
                }
            }
            return coreList;
        }

        public Iterable<GameFormat> getArchivedList() {
            List<GameFormat> coreList = new ArrayList<>();
            for (GameFormat format: naturallyOrdered) {
                if (format.getFormatType().equals(FormatType.ARCHIVED)){
                    coreList.add(format);
                }
            }
            return coreList;
        }

        public Iterable<GameFormat> getCasualList() {
            List<GameFormat> casualList = new ArrayList<>();
            for (GameFormat format: naturallyOrdered) {
                if (format.getFormatType().equals(FormatType.CASUAL)){
                    casualList.add(format);
                }
            }
            return casualList;
        }

        public Iterable<GameFormat> getCoreFormatsWithLimitedSets() {
            List<GameFormat> formatsWithLimitedSets = new ArrayList<>();
            for (GameFormat format: naturallyOrdered) {
                if (format.getAllowedSetCodes().size() > 0){
                    formatsWithLimitedSets.add(format);
                }
            }
            return formatsWithLimitedSets;
        }

        public Iterable<GameFormat> getBlockList() {
            List<GameFormat> blockFormats = new ArrayList<>();
            for (GameFormat format : this.getArchivedList()){
                if (format.getFormatSubType() != GameFormat.FormatSubType.BLOCK)
                    continue;
                if (!format.getName().endsWith("Block"))
                    continue;
                blockFormats.add(format);
            }
            Collections.sort(blockFormats);  // GameFormat will be sorted by Index!
            return blockFormats;
        }

        public Map<String, List<GameFormat>> getArchivedMap() {
            Map<String, List<GameFormat>> coreList = new HashMap<>();
            for (GameFormat format: naturallyOrdered){
                if (format.getFormatType().equals(FormatType.ARCHIVED)){
                    String alpha = format.getName().substring(0,1);
                    if (!coreList.containsKey(alpha)) {
                        coreList.put(alpha,new ArrayList<>());
                    }
                    coreList.get(alpha).add(format);
                }
            }
            return coreList;
        }

        public GameFormat getStandard() {
            return this.map.get("Standard");
        }

        public GameFormat getExtended() {
            return this.map.get("Extended");
        }

        public GameFormat getPioneer() {
            return this.map.get("Pioneer");
        }

        public GameFormat getHistoric() {
            return this.map.get("Historic");
        }

        public GameFormat getModern() { return this.map.get("Modern"); }

        public GameFormat getLegacy() { return this.map.get("Legacy"); }

        public GameFormat getVintage() { return this.map.get("Vintage"); }

        public GameFormat getPremodern() { return this.map.get("Premodern"); }

        public GameFormat getPauper() { return this.map.get("Pauper"); }

        public GameFormat getFormat(String format) {
            return this.map.get(format);
        }

        /** The format whose name matches under normalizeName, internal formats included, or null. */
        public GameFormat findNamed(String name) {
            return byNormalizedName.get(normalizeName(name));
        }

        public GameFormat getFormatOfDeck(Deck deck) {
            for(GameFormat gf : reverseDateOrdered) {
                if ( gf.isDeckLegal(deck) )
                    return gf;
            }
            return NoFormat;
        }

        public Set<GameFormat> getAllFormatsOfCard(PaperCard card) {
            Set<GameFormat> result = new HashSet<>();
            for (GameFormat gf : naturallyOrdered) {
                if (gf.getFilterRules().test(card)) {
                    result.add(gf);
                }
            }
            if (result.isEmpty()) {
                result.add(NoFormat);
            }
            return result;
        }

        public Set<GameFormat> getAllFormatsOfDeck(Deck deck) {
            return getAllFormatsOfDeck(deck, false);
        }
        public Set<GameFormat> getAllFormatsOfDeck(Deck deck, Boolean exhaustive) {
            SortedSet<GameFormat> result = new TreeSet<>();
            Set<FormatSubType> coveredTypes = new HashSet<>();
            CardPool allCards = deck.getAllCardsInASinglePool();
            for (GameFormat gf : reverseDateOrdered) {
                if (gf.getFormatType().equals(FormatType.DIGITAL) && !exhaustive) {
                    //exclude Digital formats from lists for now
                    continue;
                }
                if (gf.getFormatSubType().equals(FormatSubType.COMMANDER)) {
                    //exclude Commander format as other deck checks are not performed here
                    continue;
                }
                if (gf.getFormatType().equals(FormatType.ARCHIVED) && coveredTypes.contains(gf.getFormatSubType())
                        && !exhaustive){
                    //exclude duplicate formats - only keep first of e.g. Standard archived
                    continue;
                }
                if (gf.getPoolLegalityProblem(allCards) == null && gf.followsDeclaredSizeAndCopies(deck, allCards)) {
                    result.add(gf);
                    coveredTypes.add(gf.getFormatSubType());
                }
            }
            if (result.isEmpty()) {
                result.add(NoFormat);
            }
            return result;
        }

        @Override
        public void add(GameFormat item) {
            naturallyOrdered.add(item);
        }
    }

    public static class InverseDateComparator implements Comparator<GameFormat> {
        public int compare(GameFormat gf1, GameFormat gf2){
            if ((null == gf1) || (null == gf2)) {
                return 1;
            }
            if (gf2.formatType != gf1.formatType){
                return gf1.formatType.compareTo(gf2.formatType);
            }
            if (gf2.formatSubType != gf1.formatSubType){
                return gf1.formatSubType.compareTo(gf2.formatSubType);
            }
            if (gf1.formatType.equals(FormatType.ARCHIVED)){
                if (gf1.effectiveDate!=gf2.effectiveDate) {//for matching dates or default dates default to name sorting
                    return gf1.effectiveDate.compareTo(gf2.effectiveDate);
                }
            }
            return gf1.name.compareTo(gf2.name);
        }
    }

    public final Predicate<CardEdition> editionLegalPredicate = subject -> GameFormat.this.isSetLegal(subject.getCode());
}
