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
package forge.card;

import com.google.common.collect.*;
import com.google.common.primitives.Ints;

import forge.StaticData;
import forge.card.CardDb.CardArtPreference;
import forge.deck.CardPool;
import forge.item.BoosterSlot;
import forge.item.PaperCard;
import forge.item.SealedTemplate;
import forge.item.SealedTemplateWithSlots;
import forge.util.*;
import forge.util.storage.StorageBase;
import forge.util.storage.StorageReaderBase;
import forge.util.storage.StorageReaderFolder;
import org.apache.commons.lang3.StringUtils;

import java.io.File;
import java.io.FilenameFilter;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.Map.Entry;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * <p>
 * CardSet class.
 * </p>
 *
 * @author Forge
 * @version $Id: CardSet.java 9708 2011-08-09 19:34:12Z jendave $
 */
public final class CardEdition implements Comparable<CardEdition> {

    public enum Type {
        UNKNOWN,
        CORE,
        EXPANSION,
        STARTER,
        REPRINT,
        BOXED_SET,
        COLLECTOR_EDITION,
        DUEL_DECK,
        PROMO,
        ONLINE,
        DRAFT,
        COMMANDER,
        MULTIPLAYER,
        FUNNY,
        OTHER,  // FALLBACK CATEGORY
        CUSTOM_SET; // custom sets

        public static final EnumSet<Type> REPRINT_SET_TYPES = EnumSet.of(REPRINT, PROMO, COLLECTOR_EDITION);

        public String getBoosterBoxDefault() {
            return switch (this) {
                case CORE, EXPANSION -> "36";
                default -> "0";
            };
        }

        public String getFatPackDefault() {
            return switch (this) {
                case CORE, EXPANSION -> "10";
                default -> "0";
            };
        }

        public String toString(){
            String[] names = TextUtil.splitWithParenthesis(this.name().toLowerCase(), '_');
            for (int i = 0; i < names.length; i++)
                names[i] = TextUtil.capitalize(names[i]);
            return TextUtil.join(Arrays.asList(names), " ");
        }

        public static Type fromString(String label){
            List<String> names = Arrays.asList(TextUtil.splitWithParenthesis(label.toUpperCase(), ' '));
            String value = TextUtil.join(names, "_");
            return Type.valueOf(value);
        }
    }

    public enum FoilType {
        NOT_SUPPORTED, // sets before Urza's Legacy
        OLD_STYLE, // sets between Urza's Legacy and 8th Edition
        MODERN // 8th Edition and newer
    }

    /** The draft-mode variant for this edition (e.g. Normal limited or Commander draft). */
    public enum DraftType {
        Normal,
        Commander;

        public static DraftType fromString(String value) {
            if (value == null || value.isEmpty()) {
                return Normal;
            }
            try {
                return DraftType.valueOf(value);
            } catch (IllegalArgumentException e) {
                return Normal;
            }
        }
    }

    public enum BorderColor {
        WHITE,
        BLACK,
        SILVER,
        GOLD,
        YELLOW;

        public static BorderColor smartValueOf(String border) {
            if (border.contains(":")) {
                border = border.split(":")[1];
            }
            for (BorderColor bc: BorderColor.values()) {
                if (bc.name().equalsIgnoreCase(border)) {
                    return bc;
                }
            }
            return BLACK;
        }
    }

    // reserved names of sections inside edition files, that are not parsed as cards
    private static final List<String> reservedSectionNames = ImmutableList.of("metadata", "tokens", "other");

    // commonly used printsheets with collector number
    public enum EditionSectionWithCollectorNumbers {
        CARDS("cards"),
        SPECIAL_SLOT("special slot"), //to help with convoluted boosters
        PRECON_PRODUCT("precon product"),
        BORDERLESS("borderless"),
        ETCHED("etched"),
        SHOWCASE("showcase"),
        FULL_ART("full art"),
        EXTENDED_ART("extended art"),
        ALTERNATE_ART("alternate art"),
        RETRO_FRAME("retro frame"),
        BUY_A_BOX("buy a box"),
        PROMO("promo"),
        PRERELEASE_PROMO("prerelease promo"),
        BUNDLE("bundle"),
        BOX_TOPPER("box topper"),
        JUMPSTART("jumpstart"),
        REBALANCED("rebalanced"),
        ETERNAL("eternal"),
        CONJURED("conjured"),
        SCHEME("scheme"),
        PRINTSHEETS("printsheets");

        private final String name;

        EditionSectionWithCollectorNumbers(final String n) { this.name = n; }

        public String getName() {
            return name;
        }

        public static List<String> getNames() {
            List<String> list = new ArrayList<>();
            for (EditionSectionWithCollectorNumbers s : EditionSectionWithCollectorNumbers.values()) {
                String sName = s.getName();
                list.add(sName);
            }
            return list;
        }
    }

    public DraftOptions getDraftOptions() {
        return draftOptions;
    }

    private static final Map<String, String> sortableCollNumberLookup = new HashMap<>();
    /**
     * This method implements the main strategy to allow for natural ordering of collectorNumber
     * (i.e. "1" < "10"), overloading the default lexicographic order (i.e. "10" < "1").
     * Any non-numerical parts in the input collectorNumber will be also accounted for, and attached to the
     * resulting sorting key, accordingly.
     *
     * @param collectorNumber: Input collectorNumber tro transform in a Sorting Key
     * @return A 5-digits zero-padded collector number + any non-numerical parts attached.
     */
    public static String getSortableCollectorNumber(final String collectorNumber){
        String inputCollNumber = collectorNumber;
        if (collectorNumber == null || collectorNumber.isEmpty())
            inputCollNumber = "50000";  // very big number of 5 digits to have them in last positions

        String matchedCollNr = sortableCollNumberLookup.getOrDefault(inputCollNumber, null);
        if (matchedCollNr != null)
            return  matchedCollNr;

        // Now, for proper sorting, let's zero-pad the collector number (if integer)
        int collNr;
        String sortableCollNr;
        try {
            collNr = Integer.parseInt(inputCollNumber);
            sortableCollNr = String.format("%05d", collNr);
        } catch (NumberFormatException ex) {
            String nonNumSub = inputCollNumber.replaceAll("[0-9]", "");
            String onlyNumSub = inputCollNumber.replaceAll("[^0-9]", "");
            try {
                collNr = Integer.parseInt(onlyNumSub);
            } catch (NumberFormatException exon) {
                collNr = 0; // this is the case of ONLY-letters collector numbers
            }
            if ((collNr > 0) && (inputCollNumber.startsWith(onlyNumSub))) // e.g. 12a, 37+, 2018f,
                sortableCollNr = String.format("%05d", collNr) + nonNumSub;
            else // e.g. WS6, S1
                sortableCollNr = nonNumSub + String.format("%05d", collNr);
        }
        sortableCollNumberLookup.put(inputCollNumber, sortableCollNr);
        return sortableCollNr;
    }

    public record EditionEntry(String name, String collectorNumber, CardRarity rarity, String artistName, Map<String, String> extraParams) implements Comparable<EditionEntry> {

        public String toString() {
            StringBuilder sb = new StringBuilder();
            if (collectorNumber != null) {
                sb.append(collectorNumber);
                sb.append(' ');
            }
            if (rarity != CardRarity.Unknown && rarity != CardRarity.Token) {
                sb.append(rarity);
                sb.append(' ');
            }
            sb.append(name);
            if (artistName != null) {
                sb.append(" @");
                sb.append(artistName);
            }
            if (extraParams != null) {
                sb.append(" $");
                sb.append(extraParams.entrySet().stream().map(e -> String.format("\"%s\"=\"%s\"", e.getKey(), e.getValue())).collect(Collectors.joining(", ")));
            }
            return sb.toString();
        }

        @Override
        public int compareTo(EditionEntry o) {
            final int nameCmp = name.compareToIgnoreCase(o.name);
            if (0 != nameCmp) {
                return nameCmp;
            }
            String thisCollNr = getSortableCollectorNumber(collectorNumber);
            String othrCollNr = getSortableCollectorNumber(o.collectorNumber);
            final int collNrCmp = thisCollNr.compareTo(othrCollNr);
            if (0 != collNrCmp) {
                return collNrCmp;
            }
            return rarity.compareTo(o.rarity);
        }

        public String getFlavorName() {
            if (extraParams == null)
                return null;
            return extraParams.get("flavorname");
        }

        public String getFunctionalVariantName() {
            if (extraParams == null)
                return null;
            return extraParams.get("variant");
        }
    }

    private final static SimpleDateFormat formatter = new SimpleDateFormat("yyyy-MM-dd");

    /**
     * Equivalent to the set code of CardEdition.UNKNOWN
     */
    public static final String UNKNOWN_CODE = "???";
    public static final String UNKNOWN_SET_NAME = "UNKNOWN";
    public static final CardEdition UNKNOWN = new CardEdition("1990-01-01", UNKNOWN_CODE, "??", Type.UNKNOWN, UNKNOWN_SET_NAME, FoilType.NOT_SUPPORTED);
    private Date date;
    private String code;
    private String code2;
    private String scryfallCode;
    private String tokensCode;
    private String tokenFallbackCode;
    private String cardsLanguage;
    private Type   type;
    private String name;
    private String alias = null;
    private BorderColor borderColor = BorderColor.BLACK;
    private final Set<String> tags = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);

    public static final String REBALANCED_TAG = "Rebalanced";
    // hides cards from the card pools when excluded, rather than only steering default art
    public static final String FUNNY_TAG = "Funny";

    // SealedProduct
    private String prerelease = null;
    private int boosterBoxCount;
    private int fatPackCount;
    private String fatPackExtraSlots = "";

    // Booster/draft info
    private List<BoosterSlot> boosterSlots = null;
    private boolean smallSetOverride = false;
    private String additionalUnlockSet = "";
    private FoilType foilType = FoilType.NOT_SUPPORTED;

    // Replace all of these things with booster slots
    private boolean foilAlwaysInCommonSlot = false;
    private double foilChanceInBooster = 0;
    private double chanceReplaceCommonWith = 0;
    private String slotReplaceCommonWith = "Common";
    private String additionalSheetForFoils = "";
    private String boosterMustContain = "";
    private String boosterReplaceSlotFromPrintSheet = "";
    private String sheetReplaceCardFromSheet = "";
    private String sheetReplaceCardFromSheet2 = "";

    // Draft options
    private DraftOptions draftOptions = null;
    private DraftType draftType = DraftType.Normal;
    private String[] chaosDraftThemes = new String[0];

    private final ListMultimap<String, EditionEntry> cardMap;
    private final List<EditionEntry> cardsInSet;
    private final ListMultimap<String, EditionEntry> tokenMap;
    // custom print sheets that will be loaded lazily
    private final Map<String, List<String>> customPrintSheetsToParse;
    private ListMultimap<String, EditionEntry> otherMap = ArrayListMultimap.create();

    private int boosterArts = 1;
    private SealedTemplate boosterTpl = null;
    private final Map<String, SealedTemplate> boosterTemplates = new HashMap<>();

    private CardEdition(ListMultimap<String, EditionEntry> cardMap, ListMultimap<String, EditionEntry> tokens, Map<String, List<String>> customPrintSheetsToParse) {
        this.cardMap = cardMap;
        this.cardsInSet = new ArrayList<>(cardMap.values());
        Collections.sort(cardsInSet);
        this.cardsInSetLookupMap = cardsInSet.stream().collect(
            Multimaps.toMultimap(
                e -> e.name,
                e -> e,
                MultimapBuilder.treeKeys(String.CASE_INSENSITIVE_ORDER).arrayListValues()::build
            )
        );
        this.tokenMap = tokens;
        this.customPrintSheetsToParse = customPrintSheetsToParse;
    }

    /**
     * Instantiates a new card set.
     *
     * @param date indicates order of set release date
     * @param code the MTG 3-letter set code
     * @param code2 the 2 (usually) letter code used for image filenames/URLs distributed by the HQ pics team that
     *   use Magic Workstation-type edition codes. Older sets only had 2-letter codes, and some of the 3-letter
     *   codes they use now aren't the same as the official list of 3-letter codes.  When Forge downloads set-pics,
     *   it uses the 3-letter codes for the folder no matter the age of the set.
     * @param type the set type
     * @param name the name of the set
     */
    private CardEdition(String date, String code, String code2, Type type, String name, FoilType foil) {
        this(ArrayListMultimap.create(), ArrayListMultimap.create(), new HashMap<>());
        this.code  = code;
        this.code2 = code2;
        this.type  = type;
        this.name  = name;
        this.date = parseDate(date);
        this.foilType = foil;
        // Only the file-parsing path assigned these, so the hardcoded UNKNOWN edition
        // built through this constructor left them null and getScryfallCode() threw an
        // NPE on any pass over all editions. Cards land in UNKNOWN whenever they are not
        // assigned to a set, which happens in practice. Defaults mirror the parser's.
        this.scryfallCode = code;
        this.tokensCode = "T" + code;
        this.cardsLanguage = "en";
    }

    private static Date parseDate(String date) {
        if( date.length() <= 7 )
            date = date + "-01";
        try {
            return formatter.parse(date);
        } catch (Exception e) {
            return new Date();
        }
    }

    public Date getDate()  { return date;  }
    public String getCode()  { return code;  }
    public String getCode2() { return code2; }
    public String getScryfallCode() { return scryfallCode.toLowerCase(); }
    public String getTokensCode() { return tokensCode.toLowerCase(); }
    public String getCardsLangCode() { return cardsLanguage.toLowerCase(); }
    public Type   getType()  { return type;  }
    public String getName()  { return name;  }
    public String getAlias() { return alias; }

    public String getPrerelease() { return prerelease; }
    public int getBoosterBoxCount() { return boosterBoxCount; }
    public int getFatPackCount() { return fatPackCount; }
    public String getFatPackExtraSlots() { return fatPackExtraSlots; }

    public FoilType getFoilType() { return foilType; }
    public double getFoilChanceInBooster() { return foilChanceInBooster; }
    public boolean getFoilAlwaysInCommonSlot() { return foilAlwaysInCommonSlot; }
    public double getChanceReplaceCommonWith() { return chanceReplaceCommonWith; }
    public String getSlotReplaceCommonWith() { return slotReplaceCommonWith; }
    public String getAdditionalSheetForFoils() { return additionalSheetForFoils; }
    public String getAdditionalUnlockSet() { return additionalUnlockSet; }
    public String getBoosterMustContain() { return boosterMustContain; }
    public String getBoosterReplaceSlotFromPrintSheet() { return boosterReplaceSlotFromPrintSheet; }
    public String getSheetReplaceCardFromSheet() { return sheetReplaceCardFromSheet; }
    public String getSheetReplaceCardFromSheet2() { return sheetReplaceCardFromSheet2; }
    public String[] getChaosDraftThemes() { return chaosDraftThemes; }
    public DraftType getDraftType() { return draftType; }

    public List<EditionEntry> getCards() { return cardMap.get(EditionSectionWithCollectorNumbers.CARDS.getName()); }
    public List<EditionEntry> getRebalancedCards() { return cardMap.get(EditionSectionWithCollectorNumbers.REBALANCED.getName()); }
    public List<EditionEntry> getObtainableCards() { 
        List<EditionEntry> allCards = new ArrayList<>(getAllCardsInSet());
        List<EditionEntry> conjuredCards = cardMap.get(EditionSectionWithCollectorNumbers.CONJURED.getName());
        if (conjuredCards != null) {
            allCards.removeAll(conjuredCards);
        }

        return allCards; 
    }
    public List<EditionEntry> getAllCardsInSet() {
        return cardsInSet;
    }

    private final ListMultimap<String, EditionEntry> cardsInSetLookupMap;

    /**
     * Get all the CardInSet instances with the input card name.
     * @param cardName Name of the Card to look for.
     * @return A List of all the CardInSet instances for a given name.
     * If not found, an Empty sequence (view) will be returned instead!
     */
    public List<EditionEntry> getCardInSet(String cardName) {
        return cardsInSetLookupMap.get(cardName);
    }

    public EditionEntry getCardFromCollectorNumber(String collectorNumber) {
        if(collectorNumber == null || collectorNumber.isEmpty())
            return null;
        for(EditionEntry c : this.cardsInSet) {
            //Could build a map for this one too if it's used for more than one-offs.
            if (c.collectorNumber.equalsIgnoreCase(collectorNumber))
                return c;
        }
        return null;
    }

    /** Returns the section name (e.g. "cards", "full art", "borderless") that contains the given collector number, or null. */
    public String getSectionForCollectorNumber(String collectorNumber) {
        if (collectorNumber == null || collectorNumber.isEmpty())
            return null;
        for (Entry<String, java.util.Collection<EditionEntry>> section : cardMap.asMap().entrySet()) {
            for (EditionEntry ee : section.getValue()) {
                if (collectorNumber.equalsIgnoreCase(ee.collectorNumber)) {
                    return section.getKey();
                }
            }
        }
        return null;
    }

    public boolean isRebalanced(String cardName) {
        for (EditionEntry cis : getRebalancedCards()) {
            if (cis.name.equals(cardName)) {
                return true;
            }
        }
        return false;
    }

    public boolean isCardObtainable(String cardName) {
        for (EditionEntry ee : cardMap.get(EditionSectionWithCollectorNumbers.CONJURED.getName())) {
            if (ee.name.equals(cardName)) {
                return false;
            }
        }
        return true;
    }

    public boolean isModern() { return getDate().after(parseDate("2003-07-27")); } //8ED and above are modern except some promo cards and others

    // lower case collector numbers of the prints in the main "cards" section, built on first use
    private volatile Set<String> traditionalCollectorNumbers;

    /**
     * True if the print with the given collector number has the traditional frame, that is, it is listed in the
     * main "cards" section of the edition rather than in a special one (borderless, extended art, showcase,
     * etched, full art, promo, buy a box...).
     */
    public boolean isTraditionalFrame(String collectorNumber) {
        if (collectorNumber == null || collectorNumber.isEmpty())
            return false;
        Set<String> numbers = traditionalCollectorNumbers;
        if (numbers == null) {
            numbers = new HashSet<>();
            for (EditionEntry entry : getCards()) {
                if (entry.collectorNumber() != null)
                    numbers.add(entry.collectorNumber().toLowerCase(Locale.ROOT));
            }
            traditionalCollectorNumbers = numbers;
        }
        return numbers.contains(collectorNumber.toLowerCase(Locale.ROOT));
    }

    // tag -> lower case collector numbers of the entries carrying it
    private final Map<String, Set<String>> taggedCollectorNumbers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

    /** The tags of the whole edition. */
    public Set<String> getTags() {
        return Collections.unmodifiableSet(tags);
    }

    /** The tags carried by single entries of the edition. */
    public Set<String> getPrintTags() {
        return Collections.unmodifiableSet(taggedCollectorNumbers.keySet());
    }

    public boolean hasTag(String tag) {
        return tags.contains(tag);
    }

    /** True if the whole edition carries the tag, or the entry with the given collector number does. */
    public boolean hasTag(String tag, String collectorNumber) {
        if (hasTag(tag))
            return true;
        if (collectorNumber == null || collectorNumber.isEmpty())
            return false;
        Set<String> tagged = taggedCollectorNumbers.get(tag);
        // a back face listed as "123☇" shares the tags of its front, 123
        String number = collectorNumber.endsWith("☇") ? collectorNumber.substring(0, collectorNumber.length() - 1) : collectorNumber;
        return tagged != null && (tagged.contains(collectorNumber.toLowerCase(Locale.ROOT))
                || tagged.contains(number.toLowerCase(Locale.ROOT)));
    }

    public Set<String> getTags(String collectorNumber) {
        Set<String> tags = new HashSet<>(this.tags);
        if (collectorNumber != null && !collectorNumber.isEmpty()) {
            for (String tagKey: taggedCollectorNumbers.keySet()) {
                Set<String> tagged = taggedCollectorNumbers.get(tagKey);
                // a back face listed as "123☇" shares the tags of its front, 123
                String number = collectorNumber.endsWith("☇") ? collectorNumber.substring(0, collectorNumber.length() - 1) : collectorNumber;
                if (tagged.contains(collectorNumber.toLowerCase(Locale.ROOT))
                        || tagged.contains(number.toLowerCase(Locale.ROOT))) {
                    tags.add(tagKey);
                }
            }
        }

        return tags;
    }

    private void addPrintTag(String tag, String collectorNumber) {
        taggedCollectorNumbers.computeIfAbsent(tag, k -> new HashSet<>()).add(collectorNumber.toLowerCase(Locale.ROOT));
    }

    // case-insensitive, keeping the spelling the file uses
    private static Set<String> parseTags(String text) {
        Set<String> result = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        if (StringUtils.isBlank(text))
            return result;
        for (String t : text.split(","))
            if (!t.isBlank())
                result.add(t.trim());
        return result;
    }

    public Multimap<String, EditionEntry> getTokens() { return tokenMap; }

    public String getTokenSet(String token) {
        if (tokenMap.containsKey(token)) {
            return this.getCode();
        }
        if (this.tokenFallbackCode != null) {
            return StaticData.instance().getCardEdition(this.tokenFallbackCode).getTokenSet(token);
        }
        return null;
    }
    public String getOtherSet(String token) {
        if (otherMap.containsKey(token)) {
            return this.getCode();
        }
        if (this.tokenFallbackCode != null) {
            return StaticData.instance().getCardEdition(this.tokenFallbackCode).getOtherSet(token);
        }
        return null;
    }

    public EditionEntry findOther(String name) {
        if (otherMap.containsKey(name)) {
            return Aggregates.random(otherMap.get(name));
        }
        return null;
    }

    @Override
    public int compareTo(final CardEdition o) {
        if (o == null) {
            return 1;
        }
        int dateComp = date.compareTo(o.date);
        if (0 != dateComp)
            return dateComp;
        return name.compareTo(o.name);
    }

    @Override
    public int hashCode() {
        return (this.code.hashCode() * 17) + this.name.hashCode();
    }

    @Override
    public boolean equals(final Object obj) {
        if (this == obj) {
            return true;
        }
        if (obj == null) {
            return false;
        }
        if (this.getClass() != obj.getClass()) {
            return false;
        }

        final CardEdition other = (CardEdition) obj;
        return other.name.equals(this.name) && this.code.equals(other.code);
    }

    @Override
    public String toString() {
        return this.name + " (" + this.code + ")";
    }

    public BorderColor getBorderColor() {
        return borderColor;
    }

    public BorderColor getBorderColor(String collectorNumber) {
        Set<String> tags = getTags(collectorNumber);
        tags.retainAll(StaticData.instance().getTagsOfGroup("BorderColor"));
        String borderTag = tags.stream().findFirst().orElse("Black");
        return BorderColor.smartValueOf(borderTag);
    }

    public boolean isLargeSet() {
        return this.cardsInSet.size() > 200 && !smallSetOverride;
    }

    public int getCntBoosterPictures() {
        return boosterArts;
    }

    public SealedTemplate getBoosterTemplate() {
        return getBoosterTemplate("Draft");
    }
    public SealedTemplate getBoosterTemplate(String boosterType) {
        return boosterTemplates.get(boosterType);
    }
    public String getRandomBoosterKind() {
        return Aggregates.random(boosterTemplates.keySet());
    }

    public Set<String> getAvailableBoosterTypes() {
        return boosterTemplates.keySet();
    }

    public boolean hasBoosterTemplate() {
        return boosterTemplates.containsKey("Draft");
    }

    public List<PrintSheet> getPrintSheetsBySection() {
        final CardDb cardDb = StaticData.instance().getCommonCards();

        List<PrintSheet> sheets = Lists.newArrayList();
        for (Map.Entry<String, java.util.Collection<EditionEntry>> section : cardMap.asMap().entrySet()) {
            if (section.getKey().equals(EditionSectionWithCollectorNumbers.CONJURED.getName())) {
                continue;
            }
            PrintSheet sheet = new PrintSheet(String.format("%s %s", this.getCode(), section.getKey()));

            for (EditionEntry card : section.getValue()) {
                sheet.add(cardDb.getCard(card.name, this.getCode(), card.collectorNumber));
            }

            sheets.add(sheet);
        }

        for (String sheetName : customPrintSheetsToParse.keySet()) {
            List<String> sheetToParse = customPrintSheetsToParse.get(sheetName);
            CardPool sheetPool = CardPool.fromCardList(sheetToParse);
            PrintSheet sheet = new PrintSheet(String.format("%s %s", this.getCode(), sheetName), sheetPool);
            sheets.add(sheet);
        }

        return sheets;
    }

    public static class Reader extends StorageReaderFolder<CardEdition> {

        public static final Pattern CARD_PATTERN = Pattern.compile(
            /*
            The following pattern will match the WAR Japanese art entries,
            it should also match the Un-set and older alternate art cards
            like Merseine from FEM.
             */
                /*  Ideally we'd use the named group above, but Android *25* and
                earlier doesn't appear to support named groups.
                So, until support for those devices is officially dropped,
                we'll have to suffice with numbered groups.
                We are looking for:
                    * cnum - grouping #2
                    * rarity - grouping #4
                    * name - grouping #5
                    * artist name - grouping #7
                    * extra parameters - grouping #9
                */
                // Collector numbers now should allow hyphens for Planeswalker Championship Promos
                "(^(.?[0-9A-Z-]+\\S*[A-Z]*)\\s)?(([SCURML])\\s)?([^@$]+)( @([^$]*))?( \\$\\{(.+)\\})?$"
                //"(?:^(?<cnum>.?[0-9A-Z-]+\\S*[A-Z]*)\\s)?(?:(?<rarity>[SCURML])\\s)?(?<name>[^@$]*)(?: @(?<artist>[^$]*))?(?: \\$\\{(?<params>.+)})?$"
        );

        public static final Pattern TOKEN_PATTERN = Pattern.compile(
                /*
                 * cnum - grouping #2
                 * name - grouping #3
                 * artist name - grouping #5
                 */
                //"(?:^(?<cnum>.?[0-9A-Z-]+\\S?[A-Z☇]*)\\s)?(?<name>[^@]*)(?: @(?<artist>.*))?$"
                "(^(.?[0-9A-Z-]+\\S?[A-Z☇]*)\\s)?([^@]+)( @(.*))?$"
        );

        public static final Pattern EXTRA_PARAMS_PATTERN = Pattern.compile(
                //Simple JSON string map parser - "key": "value". No support for escaping quotation marks or anything fancy.
                "\"([^\"]+)\"\\s*:\\s*\"([^\"]+)\",?"
        );

        private final boolean isCustomEditions;

        public Reader(File path) {
            this(path, false);
        }
        public Reader(File path, boolean isCustomEditions) {
            super(path, CardEdition::getCode);
            this.isCustomEditions = isCustomEditions;
        }

        protected Map<String, CardEdition> createMap() {
            // Create our own map to make it case-insensitive for set codes.
            return new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        }

        @Override
        protected CardEdition read(File file) {
            ListMultimap<String, EditionEntry> cardMap = ArrayListMultimap.create();
            Map<String, List<String>> customPrintSheetsToParse = new HashMap<>();
            List<String> editionSectionsWithCollectorNumbers = EditionSectionWithCollectorNumbers.getNames();

            final Map<String, List<String>> contents = FileSection.parseSections(FileUtil.readFile(file));
            FileSection metadata = FileSection.parse(contents.get("metadata"), FileSection.EQUALS_KV_SEPARATOR);

            List<String> boosterSlotsToParse = Lists.newArrayList();
            List<BoosterSlot> boosterSlots = null;
            if (metadata.contains("BoosterSlots")) {
                boosterSlotsToParse = Lists.newArrayList(metadata.get("BoosterSlots").split(","));
                boosterSlots = Lists.newArrayList();
            }

            for (String sectionName : contents.keySet()) {
                // skip reserved section names like 'metadata' and 'tokens' that are handled separately
                if (reservedSectionNames.contains(sectionName)) {
                    continue;
                }

                if (sectionName.endsWith("Types")) {
                    CardType.Helper.parseTypes(sectionName, contents.get(sectionName));
                } else if (editionSectionsWithCollectorNumbers.contains(sectionName)) {
                    // parse sections of the format "<collector number> <rarity> <name>"
                    for (String line : contents.get(sectionName)) {
                        Matcher matcher = CARD_PATTERN.matcher(line);

                        if (!matcher.matches()) {
                            continue;
                        }

                        String collectorNumber = matcher.group(2);
                        CardRarity r = CardRarity.smartValueOf(matcher.group(4));
                        String cardName = matcher.group(5);
                        String artistName = matcher.group(7);
                        String extraParamText = matcher.group(9);
                        Map<String, String> extraParams = null;
                        if(!StringUtils.isBlank(extraParamText)) {
                            Matcher paramMatcher = EXTRA_PARAMS_PATTERN.matcher(extraParamText);
                            if(!paramMatcher.lookingAt())
                                System.err.println("Ignoring malformed parameter text: " + extraParamText);
                            else {
                                extraParams = new HashMap<>(2);
                                do {
                                    String k = paramMatcher.group(1).trim().toLowerCase();
                                    String v = paramMatcher.group(2).trim();
                                    if(k.isEmpty() || v.isEmpty())
                                        continue;
                                    extraParams.put(k, v);
                                } while(paramMatcher.find());
                            }
                        }

                        EditionEntry cis = new EditionEntry(cardName, collectorNumber, r, artistName, extraParams);
                        cardMap.put(sectionName, cis);
                    }
                } else if (boosterSlotsToParse.contains(sectionName)) {
                    // parse booster slots of the format "Base=N\n|Replace=<amount> <sheet>"
                    boosterSlots.add(BoosterSlot.parseSlot(sectionName, contents.get(sectionName)));
                } else {
                    // save custom print sheets of the format "<amount> <name>|<setcode>|<art index>"
                    // to parse later when printsheets are loaded lazily (and the cardpool is already initialized)
                    customPrintSheetsToParse.put(sectionName, contents.get(sectionName));
                }
            }

            ListMultimap<String, EditionEntry> tokenMap = ArrayListMultimap.create();
            ListMultimap<String, EditionEntry> otherMap = ArrayListMultimap.create();
            // parse tokens section
            if (contents.containsKey("tokens")) {
                for (String line : contents.get("tokens")) {
                    if (StringUtils.isBlank(line))
                        continue;
                    Matcher matcher = TOKEN_PATTERN.matcher(line);

                    if (!matcher.matches()) {
                        continue;
                    }

                    String collectorNumber = matcher.group(2);
                    String cardName = matcher.group(3);
                    String artistName = matcher.group(5);
                    // rarity isn't used for this anyway
                    EditionEntry tis = new EditionEntry(cardName, collectorNumber, CardRarity.Token, artistName, null);
                    tokenMap.put(cardName, tis);
                }
            }
            if (contents.containsKey("other")) {
                for (String line : contents.get("other")) {
                    if (StringUtils.isBlank(line))
                        continue;
                    Matcher matcher = TOKEN_PATTERN.matcher(line);

                    if (!matcher.matches()) {
                        continue;
                    }
                    String collectorNumber = matcher.group(2);
                    String cardName = matcher.group(3);
                    String artistName = matcher.group(5);
                    EditionEntry tis = new EditionEntry(cardName, collectorNumber, CardRarity.Unknown, artistName, null);
                    otherMap.put(cardName, tis);
                }
            }

            CardEdition res = new CardEdition(cardMap, tokenMap, customPrintSheetsToParse);
            // parse metadata section
            res.name  = metadata.get("name");
            res.date  = parseDate(metadata.get("date"));
            res.code  = metadata.get("code");
            res.code2 = metadata.get("code2", res.code);
            res.scryfallCode = metadata.get("ScryfallCode", res.code);
            res.tokensCode = metadata.get("TokensCode", "T" + res.scryfallCode);
            res.tokenFallbackCode = metadata.get("TokenFallbackCode");
            res.cardsLanguage = metadata.get("CardLang", "en");
            res.tags.addAll(parseTags(metadata.get("Tags")));
            res.boosterArts = metadata.getInt("BoosterCovers", 1);

            res.otherMap = otherMap;

            res.boosterSlots = boosterSlots;
            String boosterDesc = metadata.get("Booster");

            if (metadata.contains("Booster")) {
                // Historical naming convention in Forge for "DraftBooster"
                if (res.boosterSlots != null) {
                    res.boosterTpl = new SealedTemplateWithSlots(res.code, SealedTemplate.Reader.parseSlots(boosterDesc), res.boosterSlots);
                } else {
                    res.boosterTpl = new SealedTemplate(res.code, SealedTemplate.Reader.parseSlots(boosterDesc));
                }

                res.boosterTemplates.put("Draft", res.boosterTpl);
            }

            String[] boostertype = { "Draft", "Collector", "Set" };
            // Theme boosters aren't here because they are closer to preconstructed decks, and should be treated as such
            for (String type : boostertype) {
                String name = type + "Booster";
                if (metadata.contains(name)) {
                    res.boosterTemplates.put(type, new SealedTemplate(res.code, SealedTemplate.Reader.parseSlots(metadata.get(name))));
                }
            }

            Type enumType = Type.UNKNOWN;
            if (this.isCustomEditions) {
                enumType = Type.CUSTOM_SET; // Forcing ThirdParty Edition Type to avoid inconsistencies
            } else {
                String type = metadata.get("type");
                if (null != type && !type.isEmpty()) {
                    try {
                        enumType = Type.valueOf(type.toUpperCase(Locale.ENGLISH));
                    } catch (IllegalArgumentException ignored) {
                        // ignore; type will get UNKNOWN
                        System.err.println("Ignoring unknown type in set definitions: name: " + res.name + "; type: " + type);
                    }
                }

            }
            res.type = enumType;
            if (res.hasBoosterTemplate()) {
                res.boosterBoxCount = Integer.parseInt(metadata.get("BoosterBox", enumType.getBoosterBoxDefault()));
                res.fatPackCount = Integer.parseInt(metadata.get("FatPack", enumType.getFatPackDefault()));
                res.fatPackExtraSlots = metadata.get("FatPackExtraSlots", "");
            }

            switch (metadata.get("foil", "newstyle").toLowerCase()) {
                case "oldstyle":
                case "classic":
                    res.foilType = FoilType.OLD_STYLE;
                    break;
                case "newstyle":
                case "modern":
                    res.foilType = FoilType.MODERN;
                    break;
                case "notsupported":
                default:
                    res.foilType = FoilType.NOT_SUPPORTED;
                    break;
            }
            String[] replaceCommon = metadata.get("ChanceReplaceCommonWith", "0F Common").split(" ", 2);
            res.chanceReplaceCommonWith = Double.parseDouble(replaceCommon[0]);
            res.slotReplaceCommonWith = replaceCommon[1];

            res.foilChanceInBooster = metadata.getDouble("FoilChanceInBooster", 21.43F) / 100.0F;

            res.foilAlwaysInCommonSlot = metadata.getBoolean("FoilAlwaysInCommonSlot", true);
            res.additionalSheetForFoils = metadata.get("AdditionalSheetForFoils", "");

            res.additionalUnlockSet = metadata.get("AdditionalSetUnlockedInQuest", ""); // e.g. Time Spiral Timeshifted (TSB) for Time Spiral

            res.smallSetOverride = metadata.getBoolean("TreatAsSmallSet", false); // for "small" sets with over 200 cards (e.g. Eldritch Moon)

            res.boosterMustContain = metadata.get("BoosterMustContain", ""); // e.g. Dominaria guaranteed legendary creature
            res.boosterReplaceSlotFromPrintSheet = metadata.get("BoosterReplaceSlotFromPrintSheet", ""); // e.g. Zendikar Rising guaranteed double-faced card
            res.sheetReplaceCardFromSheet = metadata.get("SheetReplaceCardFromSheet", "");
            res.sheetReplaceCardFromSheet2 = metadata.get("SheetReplaceCardFromSheet2", "");
            res.chaosDraftThemes = metadata.get("ChaosDraftThemes", "").split(";"); // semicolon separated list of theme names

            res.alias = metadata.get("alias");
            res.borderColor = BorderColor.valueOf(metadata.get("border", "Black").toUpperCase(Locale.ENGLISH));
            res.prerelease = metadata.get("Prerelease", null);

            // DraftType: governs the deck-building mode for this edition's draft (e.g. Normal or Commander)
            res.draftType = DraftType.fromString(metadata.get("DraftType", "Normal"));

            // Draft options
            String doublePick = metadata.get("DoublePick", "Never");
            int maxPodSize = metadata.getInt("MaxPodSize", 8);
            int recommendedPodSize = metadata.getInt("RecommendedPodSize", 8);
            int maxMatchPlayers = metadata.getInt("MaxMatchPlayers", 2);
            String freeCommander = metadata.get("DraftFreeCommander", "");
            String impliedPartner = metadata.get("DraftImpliedPartnership", "");

            res.draftOptions = new DraftOptions(
                    doublePick,
                    maxPodSize,
                    recommendedPodSize,
                    maxMatchPlayers,
                    res.draftType,
                    freeCommander,
                    impliedPartner
            );

            return res;
        }

        @Override
        protected FilenameFilter getFileFilter() {
            return TXT_FILE_FILTER;
        }

        public static final FilenameFilter TXT_FILE_FILTER = (dir, name) -> name.endsWith(".txt");
    }

    public static class Collection extends StorageBase<CardEdition> {
        private final Map<String, CardEdition> aliasToEdition = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        private boolean lock = false; //Lock once custom content has been added.
        public Collection(IItemReader<CardEdition> reader) {
            super("Card editions", reader);

            for (CardEdition ee : this) {
                initAliases(ee);
            }
        }
        /**
         * Reads a tag file of [Tag] sections. A line names an edition, followed by the collector numbers of its
         * tagged prints, or by nothing when the whole edition carries the tag. 1..21 stands for 1 to 21.
         */
        public void loadPrintTags(File file) {
            for (Entry<String, List<String>> section : FileSection.parseSections(FileUtil.readFile(file)).entrySet()) {
                String tag = section.getKey();
                for (String line : section.getValue()) {
                    String[] words = line.split("\\s+");
                    CardEdition edition = get(words[0]);
                    if (edition == null)
                        continue;
                    if (words.length == 1)
                        edition.tags.add(tag);
                    for (int i = 1; i < words.length; i++) {
                        String[] range = words[i].split("\\.\\.");
                        Integer first = range.length == 2 ? Ints.tryParse(range[0]) : null;
                        Integer last = range.length == 2 ? Ints.tryParse(range[1]) : null;
                        if (first != null && last != null) {
                            for (int n = first; n <= last; n++)
                                edition.addPrintTag(tag, String.valueOf(n));
                        } else {
                            edition.addPrintTag(tag, words[i]);
                        }
                    }
                }
            }
        }

        private void initAliases(CardEdition E) { //Add the alias to the edition here, to ensure it's always done equally.
            String alias = E.getAlias();
            if (null != alias)
                aliasToEdition.put(alias, E);
            aliasToEdition.put(E.getCode2(), E);
        }
        @Override
        public void add(CardEdition item) { //Even though we want it to be read only, make an exception for custom content.
            if (lock) throw new UnsupportedOperationException("This is a read-only storage");
            else map.put(item.getCode(), item);
        }
        public void append(CardEdition.Collection C) { //Append custom editions
            if (lock) throw new UnsupportedOperationException("This is a read-only storage");
            for (CardEdition E : C) { //Update the alias list as above or else it'll fail to look up.
                this.add(E);
                initAliases(E); //Made a method in case the system changes, so it's consistent.
            }
            CardEdition customBucket = new CardEdition("2990-01-01", "USER", "USER", Type.CUSTOM_SET, "USER", FoilType.NOT_SUPPORTED);
            this.add(customBucket);
            initAliases(customBucket);
            this.lock = true; //Consider it initialized and prevent from writing any more data.
        }

        //Gets a sets by code.  It will search first by three letter codes, then by aliases and two-letter codes.
        @Override
        public CardEdition get(final String code) {
            if (code == null) {
                return null;
            }

            CardEdition baseResult = super.get(code);
            return baseResult == null ? aliasToEdition.get(code) : baseResult;
        }

        public Iterable<CardEdition> getOrderedEditions() {
            List<CardEdition> res = Lists.newArrayList(this);
            Collections.sort(res);
            Collections.reverse(res);
            return res;
        }

        public Iterable<CardEdition> getPrereleaseEditions() {
            return this.stream()
                    .filter(edition -> edition.getPrerelease() != null)
                    .collect(Collectors.toList());
        }

        public CardEdition getEditionByCodeOrThrow(final String code) {
            final CardEdition set = this.get(code);
            if (null == set && code.equals(UNKNOWN_CODE)) //Hardcoded set ??? is not with the others, needs special check.
                return UNKNOWN;
            if (null == set) {
                throw new RuntimeException("Edition with code '" + code + "' not found");
            }
            return set;
        }

        // used by image generating code
        public String getCode2ByCode(final String code) {
            final CardEdition set = this.get(code);
            return set == null ? "" : set.getCode2();
        }

        public final Comparator<PaperCard> CARD_EDITION_COMPARATOR = Comparator.comparing(c -> Collection.this.get(c.getEdition()));

        public IItemReader<SealedTemplate> getBoosterGenerator() {
            return new StorageReaderBase<>(null) {
                @Override
                public Map<String, SealedTemplate> readAll() {
                    Map<String, SealedTemplate> map = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
                    for (CardEdition ce : Collection.this) {
                        List<String> boosterTypes = Lists.newArrayList(ce.getAvailableBoosterTypes());
                        for (String type : boosterTypes) {
                            String setAffix = type.equals("Draft") ? "" : type;

                            map.put(ce.getCode() + setAffix, ce.getBoosterTemplate(type));
                        }
                    }
                    return map;
                }

                @Override
                public String getItemKey(SealedTemplate item) {
                    return item.getEdition();
                }

                @Override
                public String getFullPath() {
                    return null;
                }
            };
        }

        /* @leriomaggio
          The original name "getEarliestEditionWithAllCards" was completely misleading, as it did
          not reflect at all what the method really does (and what's the original goal).

          What the method does is to return the **latest** (as in the most recent)
          Card Edition among all the different "Original" sets (as in "first print") were cards
          in the Pool can be found.
          Therefore, nothing to do with an Edition "including" all the cards.
         */
        public CardEdition getTheLatestOfAllTheOriginalEditionsOfCardsIn(CardPool cards) {
            Set<String> minEditions = new HashSet<>();
            CardDb db = StaticData.instance().getCommonCards();
            for (Entry<PaperCard, Integer> k : cards) {
                // NOTE: Even if we do force a very stringent Policy on Editions
                // (which only considers core, expansions, and reprint editions), the fetch method
                // is flexible enough to relax the constraint automatically, if no card can be found
                // under those conditions (i.e. ORIGINAL_ART_ALL_EDITIONS will be automatically used instead).
                PaperCard cp = db.getCardFromEditions(k.getKey().getName(),
                                                      CardArtPreference.ORIGINAL_ART_CORE_EXPANSIONS_REPRINT_ONLY);
                if (cp == null)   // it's unlikely, this code will ever run. Only Happens if card does not exist.
                    cp = k.getKey();
                minEditions.add(cp.getEdition());
            }
            for (CardEdition ed : getOrderedEditions()) {
                if (minEditions.contains(ed.getCode()))
                    return ed;
            }
            return UNKNOWN;
        }
    }

    public static class Predicates {
        public static final Predicate<CardEdition> CAN_MAKE_BOOSTER = CardEdition::hasBoosterTemplate;

        public static CardEdition getRandomSetWithAllBasicLands(Iterable<CardEdition> allEditions) {
            return Aggregates.random(IterableUtil.filter(allEditions, hasBasicLands));
        }

        public static CardEdition getPreferredArtEditionWithAllBasicLands() {
            CardDb.CardArtPreference artPreference = StaticData.instance().getCardArtPreference();
            Iterable<CardEdition> editionsWithBasicLands = IterableUtil.filter(
                    StaticData.instance().getEditions().getOrderedEditions(),
                    hasBasicLands.and(artPreference::accept));
            Iterator<CardEdition> editionsIterator = editionsWithBasicLands.iterator();
            List<CardEdition> selectedEditions = new ArrayList<>();
            while (editionsIterator.hasNext())
                selectedEditions.add(editionsIterator.next());
            if (selectedEditions.isEmpty())
                return null;
            int editionIndex = artPreference.latestFirst ? 0 : selectedEditions.size() - 1;
            return selectedEditions.get(editionIndex);
        }

        public static final Predicate<CardEdition> HAS_TOURNAMENT_PACK = edition -> StaticData.instance().getTournamentPacks().contains(edition.getCode());

        public static final Predicate<CardEdition> HAS_FAT_PACK = edition -> edition.getFatPackCount() > 0;

        public static final Predicate<CardEdition> HAS_BOOSTER_BOX = edition -> edition.getBoosterBoxCount() > 0;

        @Deprecated //Use CardEdition::hasBasicLands and a nonnull test.
        public static final Predicate<CardEdition> hasBasicLands = ed -> {
            if (ed == null) {
                // Happens for new sets with "???" code
                return false;
            }
            return ed.hasBasicLands();
        };
    }

    public static int getRandomFoil(final String setCode) {
        FoilType foilType = FoilType.NOT_SUPPORTED;
        if (setCode != null
                && StaticData.instance().getEditions().get(setCode) != null) {
            foilType = StaticData.instance().getEditions().get(setCode)
                    .getFoilType();
        }
        if (foilType != FoilType.NOT_SUPPORTED) {
            return foilType == FoilType.MODERN
                    ? MyRandom.getRandom().nextInt(9) +  1
                    : MyRandom.getRandom().nextInt(9) + 11;
        }
        return 0;
    }

    public boolean hasBasicLands() {
        for(String landName : MagicColor.Constant.BASIC_LANDS) {
            if (this.getCardInSet(landName).isEmpty())
                return false;
        }
        return true;
    }
}
