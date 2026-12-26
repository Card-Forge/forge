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
package forge.deck;

import com.google.common.collect.Lists;
import forge.StaticData;
import forge.card.CardDb;
import forge.card.CardEdition;
import forge.card.CardRules;
import forge.card.CardType;
import forge.item.IPaperCard;
import forge.item.PaperCard;
import forge.util.StreamUtil;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;

import java.io.ObjectStreamException;
import java.io.Serial;
import java.time.LocalDate;
import java.util.*;
import java.util.Map.Entry;
import java.util.stream.Collectors;
import java.util.Locale;

/**
 * <p>
 * Deck class.
 * </p>
 * 
 * The set of MTG legal cards that become player's library when the game starts.
 * Any other data is not part of a deck and should be stored elsewhere. Current
 * fields allowed for deck metadata are Name, Title, Description and Deck Type.
 */
@SuppressWarnings("serial")
public class Deck extends DeckBase implements Iterable<Entry<DeckSection, CardPool>> {
    // Pinned to the computed UID from before sleeveArtKey/sleeveArtOffset were added, so decks
    // serialized into Adventure saves by older builds keep deserializing (new fields default).
    private static final long serialVersionUID = -8539667316828440829L;

    // Crop offset (0..1000 along the slack axis) used when framing this deck's card-art sleeve
    public static final int DEFAULT_SLEEVE_OFFSET = 500;

    private final Map<DeckSection, CardPool> parts = new EnumMap<>(DeckSection.class);
    private final Set<String> tags = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    // Supports deferring loading a deck until we actually need its contents. This works in conjunction with
    // the lazy card load feature to ensure we don't need to load all cards on start up.
    private final Set<String> aiHints = new TreeSet<>();
    private final List<String> keyCards = new ArrayList<>();
    // Officially suggested alternate commanders (card names), in the order they should be offered
    private final List<String> altCommanders = new ArrayList<>();
    private final Map<String, String> draftNotes = new HashMap<>();
    private Map<String, List<String>> deferredSections = null;
    private Map<String, List<String>> loadedSections = null;
    private DeckFormat deckFormat;
    private String sourceUrl;
    /** From a precon's file. Not saved or cloned, so a user's copy is dated by its own file. */
    private transient String releaseSet;
    private transient LocalDate releaseDate;
    private String lastCardArtPreferenceUsed = "";
    private Boolean lastCardArtOptimisationOptionUsed = null;
    private transient int lastPrintExclusionVersion;
    private boolean includeCardsFromUnspecifiedSet = false;
    private String sleeveArtKey = "";
    private int sleeveArtOffset = DEFAULT_SLEEVE_OFFSET;
    private transient UnplayableAICards unplayableAI = null;

    public Deck() {
        this("");
    }

    /**
     * Instantiates a new deck.
     *
     * @param name0 the name0
     */
    public Deck(final String name0) {
        super(name0);
        getOrCreate(DeckSection.Main);
    }

    /**
     * Copy constructor.
     * 
     * @param other
     *            the {@link Deck} to copy.
     */
    public Deck(final Deck other) {
        this(other, other.getName());
    }

    /**
     * Copy constructor with a different name for the new deck.
     * 
     * @param other
     *            the {@link Deck} to copy.
     * @param newName
     *            the name of the new deck.
     */
    public Deck(final Deck other, final String newName) {
        super(newName);
        other.cloneFieldsTo(this);
    }

    @Override
    public String getItemType() {
        return "Deck";
    }

    @Override
    public int hashCode() {
        return this.getName().hashCode();
    }

    /** {@inheritDoc} */
    @Override
    public String toString() {
        return this.getName();
    }

    public CardPool getMain() {
        loadDeferredSections();
        return parts.get(DeckSection.Main);
    }

    public Pair<Deck, List<PaperCard>> getValid() {
        List<PaperCard> unsupported = new ArrayList<>();
        for (Entry<DeckSection, CardPool> kv : parts.entrySet()) {
            CardPool pool = kv.getValue();
            for (Entry<PaperCard, Integer> pc : pool) {
                if (pc.getKey().getRules() != null && pc.getKey().getRules().isUnsupported()) {
                    unsupported.add(pc.getKey());
                    pool.remove(pc.getKey());
                }
            }
        }
        return Pair.of(this, unsupported);
    }

    public List<PaperCard> getCommanders() {
        List<PaperCard> result = Lists.newArrayList();
        final CardPool cp = get(DeckSection.Commander);
        if (cp == null) {
            return result;
        }
        for (final Entry<PaperCard, Integer> c : cp) {
            result.add(c.getKey());
        }
        if (result.size() > 1) { //sort by type so signature spell comes after oathbreaker
            result.sort(Comparator.comparing(c -> c.getRules().canBeSignatureSpell()));
        }
        return result;
    }

    //at least for now, Oathbreaker will only support one oathbreaker and one signature spell
    public PaperCard getOathbreaker() {
        final CardPool cp = get(DeckSection.Commander);
        if (cp == null) {
            return null;
        }
        for (final Entry<PaperCard, Integer> c : cp) {
            PaperCard card = c.getKey();
            if (card.getRules().canBeOathbreaker()) {
                return card;
            }
        }
        return null;
    }
    public PaperCard getSignatureSpell() {
        final CardPool cp = get(DeckSection.Commander);
        if (cp == null) {
            return null;
        }
        for (final Entry<PaperCard, Integer> c : cp) {
            PaperCard card = c.getKey();
            if (card.getRules().canBeSignatureSpell()) {
                return card;
            }
        }
        return null;
    }

    // may return nulls
    public CardPool get(DeckSection deckSection) {
        loadDeferredSections();
        return parts.get(deckSection);
    }

    public boolean has(DeckSection deckSection) {
        final CardPool cp = get(deckSection);
        return cp != null && !cp.isEmpty();
    }

    public PaperCard removeCardName(String name) {
        PaperCard paperCard;
        for (Entry<DeckSection, CardPool> kv : parts.entrySet()) {
            CardPool pool = kv.getValue();
            for (Entry<PaperCard, Integer> pc : pool) {
                if (pc.getKey().getName().equalsIgnoreCase(name)) {
                    paperCard = pc.getKey();
                    pool.remove(paperCard);
                    return paperCard;
                }
            }
        }
        return null;
    }

    /**
     * Removes a card from any section it's found in, prioritizing the sideboard over other sections.
     */
    public void removeAnteCard(PaperCard card) {
        if (has(DeckSection.Sideboard) && get(DeckSection.Sideboard).contains(card)) {
            get(DeckSection.Sideboard).remove(card);
            return;
        }
        for (CardPool pool : parts.values()) {
            if(pool.contains(card)) {
                pool.remove(card);
                return;
            }
        }
    }

    // will return new if it was absent
    public CardPool getOrCreate(DeckSection deckSection) {
        CardPool p = get(deckSection);
        if (p != null)
            return p;
        p = new CardPool();
        this.parts.put(deckSection, p);
        return p;
    }
    
    public void putSection(DeckSection section, CardPool pool) {
        this.parts.put(section, pool);
    }

    public void setDeferredSections(Map<String, List<String>> deferredSections) {
        this.deferredSections = deferredSections;
    }

    /* (non-Javadoc)
     * @see forge.deck.DeckBase#cloneFieldsTo(forge.deck.DeckBase)
     */
    @Override
    protected void cloneFieldsTo(final DeckBase clone) {
        super.cloneFieldsTo(clone);
        final Deck result = (Deck) clone;
        loadDeferredSections();
        // parts shouldn't be null
        if (parts != null) {
            for (Entry<DeckSection, CardPool> kv : parts.entrySet()) {
                CardPool cp = new CardPool();
                result.parts.put(kv.getKey(), cp);
                cp.addAll(kv.getValue());
            }
        }
        result.setAiHints(StringUtils.join(aiHints, " | "));
        result.setDraftNotes(draftNotes);
        result.setDeckFormat(deckFormat);
        result.setSourceUrl(sourceUrl);
        //noinspection ConstantValue
        if(tags != null) //Can happen deserializing old Decks.
            result.tags.addAll(this.tags);
        if(keyCards != null)
            result.keyCards.addAll(this.keyCards);
        //noinspection ConstantValue
        if(altCommanders != null) //Can happen deserializing old Decks.
            result.altCommanders.addAll(this.altCommanders);
        result.sleeveArtKey = this.sleeveArtKey;
        result.sleeveArtOffset = this.sleeveArtOffset;
    }

    /*
     * (non-Javadoc)
     * 
     * @see forge.deck.DeckBase#newInstance(java.lang.String)
     */
    @Override
    protected DeckBase newInstance(final String name0) {
        return new Deck(name0);
    }

    private void loadDeferredSections() {
        if (deferredSections == null && loadedSections == null)
            return;

        if (loadedSections != null && !includeCardsFromUnspecifiedSet)
            return;  // deck loaded, and does not include ANY card with no specified edition: all good!

        String cardArtPreference = StaticData.instance().getCardArtPreferenceName();
        boolean smartCardArtSelection = StaticData.instance().isEnabledCardArtSmartSelection();
        int printExclusionVersion = StaticData.instance().getCommonCards().getPrintExclusionVersion();

        if (lastCardArtOptimisationOptionUsed == null)  // first time here
            lastCardArtOptimisationOptionUsed = smartCardArtSelection;

        if (loadedSections != null && cardArtPreference.equals(lastCardArtPreferenceUsed) &&
                lastCardArtOptimisationOptionUsed == smartCardArtSelection &&
                lastPrintExclusionVersion == printExclusionVersion)
            return;  // deck loaded already - card with no set have been found, but no change since last time: all good!

        Map<String, List<String>> referenceDeckLoadingMap;
        if (deferredSections != null) {
            this.normalizeDeferredSections(getNamesToKeepWithNoEdition(this.deferredSections));
            referenceDeckLoadingMap = new HashMap<>(this.deferredSections);
        } else
            referenceDeckLoadingMap = new HashMap<>(loadedSections);

        loadedSections = new HashMap<>();
        lastCardArtPreferenceUsed = cardArtPreference;
        lastCardArtOptimisationOptionUsed = smartCardArtSelection;
        lastPrintExclusionVersion = printExclusionVersion;
        Map<DeckSection, ArrayList<String>> cardsWithNoEdition = null;
        if (smartCardArtSelection)
             cardsWithNoEdition = new EnumMap<>(DeckSection.class);

        for (Entry<String, List<String>> s : referenceDeckLoadingMap.entrySet()) {
            // first thing, update loaded section
            loadedSections.put(s.getKey(), s.getValue());
            DeckSection sec = DeckSection.smartValueOf(s.getKey());
            if (sec == null)
                continue;
            final List<String> cardsInSection = s.getValue();
            ArrayList<String> cardNamesWithNoEdition = getAllCardNamesWithNoSpecifiedEdition(cardsInSection);
            if (!cardNamesWithNoEdition.isEmpty()) {
                includeCardsFromUnspecifiedSet = true;
                if (smartCardArtSelection)
                    cardsWithNoEdition.put(sec, cardNamesWithNoEdition);
            }

            CardPool pool = CardPool.fromCardList(cardsInSection);
            putSection(sec, pool);
        }
        deferredSections = null;  // set to null, just in case!
        if (includeCardsFromUnspecifiedSet && smartCardArtSelection)
            optimiseCardArtSelectionInDeckSections(cardsWithNoEdition);
    }

    /**
     * Collect the names of cards that were requested ONLY without a specified edition (in any section).
     * These must stay edition-less after normalisation, otherwise the normalisation would pin them to
     * the edition resolved at that very moment, and neither the Card Art Preference nor the Smart Card Art
     * Selection would ever be applied to them (nor re-applied when the preference changes).
     */
    private Set<String> getNamesToKeepWithNoEdition(Map<String, List<String>> sections) {
        Set<String> noEdition = new HashSet<>();
        Set<String> withEdition = new HashSet<>();
        for (Entry<String, List<String>> s : sections.entrySet()) {
            if (DeckSection.smartValueOf(s.getKey()) == null)
                continue;
            for (Pair<String, Integer> pair : CardPool.processCardList(s.getValue())) {
                CardDb.CardRequest request = CardDb.CardRequest.fromString(pair.getLeft());
                if (request.edition == null)
                    noEdition.add(request.cardName);
                else
                    withEdition.add(request.cardName);
            }
        }
        noEdition.removeAll(withEdition);
        return noEdition;
    }

    private void normalizeDeferredSections(Set<String> namesToKeepWithNoEdition) {
        /*
         Construct a temporary (DeckSection, CardPool) Maps, to be sanitised and finalised
         before copying into `this.parts`. This sanitization is applied because of the
         validation schema introduced in DeckSections.
         */
        Map<String, List<String>> validatedSections = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Entry<String, List<String>> s : this.deferredSections.entrySet()) {
            final DeckSection deckSection = DeckSection.smartValueOf(s.getKey());
            if (deckSection == null) {
                validatedSections.put(s.getKey(), s.getValue());
                continue;
            }

            final List<String> cardsInSection = s.getValue();
            CardPool pool = CardPool.fromCardList(cardsInSection);
            if (pool.countDistinct() == 0)
                continue;  // pool empty, no card has been found!

            List<String> validatedSection = validatedSections.computeIfAbsent(s.getKey(), (k) -> new ArrayList<>());
            for (Entry<PaperCard, Integer> entry : pool) {
                PaperCard card = entry.getKey();
                String normalizedRequest = getPoolRequest(entry, namesToKeepWithNoEdition);
                // The deck editors allow any card as commander when deck legality is off
                if(deckSection.validate(card) || (deckSection == DeckSection.Commander && DeckSection.Main.validate(card)))
                    validatedSection.add(normalizedRequest);
                else {
                    // Card was in the wrong section. Move it to the right section.
                    DeckSection cardSection = DeckSection.matchingSection(card);
                    assert(cardSection.validate(card)); //Card doesn't fit in the matchingSection?
                    List<String> sectionCardList = validatedSections.computeIfAbsent(cardSection.name(), (k) -> new ArrayList<>());
                    sectionCardList.add(normalizedRequest);
                }
            }
        } // end main for on deferredSections

        // Overwrite deferredSections
        this.deferredSections = validatedSections;
    }

    private String getPoolRequest(Entry<PaperCard, Integer> entry, Set<String> namesToKeepWithNoEdition) {
        int amount = entry.getValue();
        PaperCard card = entry.getKey();
        if (namesToKeepWithNoEdition.contains(card.getName()) && card.getMarkedFlags().toMap().isEmpty())
            return String.format("%d %s", amount, CardDb.CardRequest.compose(card.getName(), card.isFoil()));
        String poolCardRequest = CardDb.CardRequest.compose(card);
        return String.format("%d %s", amount, poolCardRequest);
    }

    private ArrayList<String> getAllCardNamesWithNoSpecifiedEdition(List<String> cardsInSection) {
        ArrayList<String> cardNamesWithNoEdition = new ArrayList<>();
        List<Pair<String, Integer>> cardRequests = CardPool.processCardList(cardsInSection);
        for (Pair<String, Integer> pair : cardRequests) {
            String requestString = pair.getLeft();
            CardDb.CardRequest request = CardDb.CardRequest.fromString(requestString);
            if (request.edition == null)
                cardNamesWithNoEdition.add(request.cardName);
        }
        return cardNamesWithNoEdition;
    }

    /**
     * Harmonise the card art of a deck whose cards already carry (arbitrary) editions, e.g. a generated deck,
     * following the Card Art Preference and the Smart Card Art Selection (if enabled): all cards of a section
     * are brought close to the same era and card border.
     *
     * @param allowedSetCodes  if not null/empty, only prints from these sets are used (e.g. the format's sets)
     */
    public void optimiseCardArt(List<String> allowedSetCodes) {
        if (!StaticData.instance().isEnabledCardArtSmartSelection()) {
            //System.out.println("[CardArt] optimiseCardArt skipped: smart card art selection is OFF");
            return;
        }
        Map<DeckSection, ArrayList<String>> allNames = new EnumMap<>(DeckSection.class);
        for (Entry<DeckSection, CardPool> part : parts.entrySet()) {
            ArrayList<String> names = new ArrayList<>();
            for (Entry<PaperCard, Integer> cp : part.getValue())
                names.add(cp.getKey().getName());
            if (!names.isEmpty())
                allNames.put(part.getKey(), names);
        }
        optimiseCardArtSelectionInDeckSections(allNames, allowedSetCodes);
    }

    private void optimiseCardArtSelectionInDeckSections(Map<DeckSection, ArrayList<String>> cardsWithNoEdition) {
        optimiseCardArtSelectionInDeckSections(cardsWithNoEdition, null);
    }

    private void optimiseCardArtSelectionInDeckSections(Map<DeckSection, ArrayList<String>> cardsWithNoEdition,
                                                        List<String> allowedSetCodes) {
        StaticData data = StaticData.instance();
        // Get current Card Art Preference Settings
        boolean isCardArtPreferenceLatestArt = data.cardArtPreferenceIsLatest();
        boolean cardArtPreferenceHasFilter = data.isCoreExpansionOnlyFilterSet();

        // Snapshot taken before any section is updated: the Main deck is the reference for the other sections,
        // so that e.g. the Sideboard (or the Commander) doesn't end up in a different era than the Main deck.
        final CardPool mainReference = parts.get(DeckSection.Main) != null ? new CardPool(parts.get(DeckSection.Main)) : null;

        for (Entry<DeckSection, CardPool> part : parts.entrySet()) {
            DeckSection deckSection = part.getKey();
            if (deckSection != DeckSection.Main && deckSection != DeckSection.Sideboard && deckSection != DeckSection.Commander)
                continue;

            // == 0. First Off, check if there is anything at all to do for the current section
            ArrayList<String> cardNamesWithNoEditionInSection = cardsWithNoEdition.getOrDefault(deckSection, null);
            if (cardNamesWithNoEditionInSection == null || cardNamesWithNoEditionInSection.size() == 0)
                continue; // nothing to do here

            CardPool pool = part.getValue();
            // The statistics (pivot edition, frame, border) come from the Main deck when there is one
            CardPool referencePool = pool;
            if (deckSection != DeckSection.Main && mainReference != null
                    && mainReference.getPivotCardEdition(isCardArtPreferenceLatestArt) != null)
                referencePool = mainReference;
            // Set options for the alternative card print search
            boolean isExpansionTheMajorityInThePool = (referencePool.getTheMostFrequentEditionType() == CardEdition.Type.EXPANSION);
            boolean isPoolModernFramed = referencePool.isModern();
            // A Black Border Card Art Preference is explicit: enforce it rather than following the deck's majority
            CardEdition.BorderColor poolBorder = data.cardArtPreferenceIsBlackBorder()
                    ? CardEdition.BorderColor.BLACK : referencePool.getDominantBorderColor();

            // == Get the most representative (Pivot) Edition in the Pool
            // Note: Card Art Updates (if any) will be determined based on the Pivot Edition.
            CardEdition pivotEdition = referencePool.getPivotCardEdition(isCardArtPreferenceLatestArt);
            if (pivotEdition == null)
                continue;

            // == Inspect and Update the Pool
            Date releaseDatePivotEdition = pivotEdition.getDate();
            //System.out.println("[CardArt] section=" + deckSection + " pref=" + data.getCardArtPreferenceName()
                    //+ " pivot=" + pivotEdition.getCode() + " (" + releaseDatePivotEdition + ") border=" + poolBorder
                    //+ " modern=" + isPoolModernFramed + " allowedSets=" + (allowedSetCodes == null ? "any" : allowedSetCodes.size()));
            CardPool newPool = new CardPool();
            for (Entry<PaperCard, Integer> cp : pool) {
                PaperCard card = cp.getKey();
                int totalToAddToPool = cp.getValue();
                // A. Skip cards not requiring any update, because they add the edition specified!
                if (!cardNamesWithNoEditionInSection.contains(card.getName())) {
                    addCardToPool(newPool, card, totalToAddToPool, card.isFoil());
                    continue;
                }
                // B. Determine if current card requires update
                boolean cardArtNeedsOptimisation = this.isCardArtUpdateRequired(card, releaseDatePivotEdition)
                        || (!card.getRules().isVariant() && (data.hasBorderMismatch(card, poolBorder)
                                || card.getRules().getType().isBasicLand()));  // basics always follow the pivot
                if (!cardArtNeedsOptimisation) {
                    addCardToPool(newPool, card, totalToAddToPool, card.isFoil());
                    continue;
                }
                PaperCard alternativeCardPrint = data.getAlternativeCardPrint(card, releaseDatePivotEdition,
                                                                              isCardArtPreferenceLatestArt,
                                                                              cardArtPreferenceHasFilter,
                                                                              isExpansionTheMajorityInThePool,
                                                                              isPoolModernFramed, allowedSetCodes, poolBorder);
                if (alternativeCardPrint == null) {  // no alternative found, add original card in Pool
                    //System.out.println("[CardArt]   " + card.getName() + " " + card.getEdition() + " -> (no alternative)");
                    addCardToPool(newPool, card, totalToAddToPool, card.isFoil());
                } else {
                    //System.out.println("[CardArt]   " + card.getName() + " " + card.getEdition() + " -> " + alternativeCardPrint.getEdition());
                    addCardToPool(newPool, alternativeCardPrint, totalToAddToPool, card.isFoil());
                }
            }
            parts.put(deckSection, newPool);
        }
    }

    private void addCardToPool(CardPool pool, PaperCard card, int totalToAdd, boolean isFoil) {
        StaticData data = StaticData.instance();
        if (card.getArtIndex() != IPaperCard.NO_ART_INDEX && card.getArtIndex() != IPaperCard.DEFAULT_ART_INDEX)
            pool.add(isFoil ? card.getFoiled() : card, totalToAdd);  // art index requested, keep that way!
        else {
            /* Only the traditional frame arts are used (not the borderless, extended art, showcase, etched...
               ones), so that e.g. 4 copies of a card are not spread over special versions of it. When the card
               has no traditional print in the edition all of its arts are used, as before. */
            List<PaperCard> traditionalArts = data.getCommonCards().getTraditionalFramePrints(card);
            if (traditionalArts.size() > 1) {
                List<Integer> artIndices = new ArrayList<>();
                for (PaperCard art : traditionalArts)
                    artIndices.add(art.getArtIndex());
                addAlternativeCardPrintInPoolWithMultipleArt(card, pool, totalToAdd, artIndices);
            } else if (traditionalArts.size() == 1) {
                PaperCard art = traditionalArts.get(0);
                pool.add(isFoil ? art.getFoiled() : art, totalToAdd);
            } else {
                int artCount = data.getCardArtCount(card);
                if (artCount > 1) {
                    List<Integer> artIndices = new ArrayList<>();
                    for (int artIndex = 1; artIndex <= artCount; artIndex++)
                        artIndices.add(artIndex);
                    addAlternativeCardPrintInPoolWithMultipleArt(card, pool, totalToAdd, artIndices);
                } else
                    pool.add(isFoil ? card.getFoiled() : card, totalToAdd);
            }
        }
    }

    private void addAlternativeCardPrintInPoolWithMultipleArt(PaperCard alternativeCardPrint, CardPool pool,
                                                              int totalNrToAdd, List<Integer> availableArtIndices) {
        StaticData data = StaticData.instance();

        // distribute available card art
        int nrOfAvailableArts = availableArtIndices.size();
        String cardName = alternativeCardPrint.getName();
        String setCode = alternativeCardPrint.getEdition();
        boolean isFoil = alternativeCardPrint.isFoil();
        int cardsPerArtIndex = totalNrToAdd / nrOfAvailableArts;
        int restOfCardsToAdd = cardsPerArtIndex > 0 ? totalNrToAdd % nrOfAvailableArts : 0;
        cardsPerArtIndex = Math.max(1, cardsPerArtIndex);  // make sure is never zero
        int cardsAdded = 0;
        PaperCard alternativeCardArt = null;
        for (int artIndex : availableArtIndices) {
            alternativeCardArt = data.getOrLoadCommonCard(cardName, setCode, artIndex, isFoil);
            cardsAdded += cardsPerArtIndex;
            pool.add(alternativeCardArt, cardsPerArtIndex);
            if (cardsAdded == totalNrToAdd)
                break;
        }
        if (restOfCardsToAdd > 0)
            pool.add(alternativeCardArt, restOfCardsToAdd);
    }

    private boolean isCardArtUpdateRequired(PaperCard card, Date referenceReleaseDate) {
        /* A Card Art update is required ONLY IF the current edition of the card is either
        newer (older) than pivot edition when LATEST ART (ORIGINAL ART) Card Art Preference
        is selected.
        This is because what we're trying to "FIX" is the card art selection that is
        "too new" wrt. PivotEdition (or, "too old" with ORIGINAL ART Preference, respectively).
        Example:
        - Case 1: [Latest Art]
        We don't want Lands automatically selected from AFR (too new) within a Deck of mostly Core21 (Pivot)
        - Case 2: [Original Art]
        We don't want an Atog from LEA (too old) in a Deck of Mirrodin (Pivot)

        NOTE: the control implemented in release date also consider the case when the input PaperCard
        is exactly from the Pivot Edition. In this case, NO update will be required!
        */

        if (card.getRules().isVariant())
            return false;  // skip variant cards
        if (StaticData.instance().getCommonCards().hasPreferredArt(card.getName())) {
            // if there is any preferred art, never update it!
            CardDb.CardRequest request = CardDb.CardRequest.fromString(card.getName());
            if (request.edition.equals(card.getEdition()) && request.artIndex == card.getArtIndex())
                return false;
        }
        boolean isLatestCardArtPreference = StaticData.instance().cardArtPreferenceIsLatest();
        CardEdition cardEdition = StaticData.instance().getCardEdition(card.getEdition());
        if (cardEdition == null)  return false;
        Date releaseDate = cardEdition.getDate();
        if (releaseDate == null)  return false;
        if (isLatestCardArtPreference)  // Latest Art
            return releaseDate.compareTo(referenceReleaseDate) > 0;
        // Original Art
        return releaseDate.compareTo(referenceReleaseDate) < 0;
    }

    /* (non-Javadoc)
     * @see java.lang.Iterable#iterator()
     */
    @Override
    public Iterator<Entry<DeckSection, CardPool>> iterator() {
        loadDeferredSections();
        return parts.entrySet().iterator();
    }

    /**
     * @return the associated tags, a writable set
     */
    public Set<String> getTags() {
        return tags;
    }

    public CardPool getAllCardsInASinglePool() {
        return getAllCardsInASinglePool(true, false);
    }
    public CardPool getAllCardsInASinglePool(final boolean includeCommander, boolean includeExtras) {
        final CardPool allCards = new CardPool(); // will count cards in this pool to enforce restricted
        allCards.addAll(this.getMain());
        if (this.has(DeckSection.Sideboard)) {
            allCards.addAll(this.get(DeckSection.Sideboard));
        }
        if (includeCommander && this.has(DeckSection.Commander)) {
            allCards.addAll(this.get(DeckSection.Commander));
        }
        if (includeExtras) {
            for (DeckSection section : DeckSection.NONTRADITIONAL_SECTIONS)
                if (this.has(section))
                    allCards.addAll(this.get(section));
        }
        // do not include schemes / avatars and any non-regular cards
        return allCards;
    }

    /**
     * Counts the number of cards with the given name across all deck sections.
     */
    public int countByName(String cardName) {
        int sum = 0;
        for (Entry<DeckSection, CardPool> section : this) {
            sum += section.getValue().countByName(cardName);
        }
        return sum;
    }

    /**
     * Counts the number of copies of this exact card print across all deck sections.
     */
    public int count(PaperCard card) {
        int sum = 0;
        for (Entry<DeckSection, CardPool> section : this) {
            sum += section.getValue().count(card);
        }
        return sum;
    }

    /** Card image key whose art_crop is this deck's sleeve, or "" to use the built-in sleeve. */
    public String getSleeveArtKey() {
        // null when deserialized from a stream written before this field existed
        return sleeveArtKey == null ? "" : sleeveArtKey;
    }
    public void setSleeveArtKey(final String key) {
        sleeveArtKey = key == null ? "" : key;
    }

    public int getSleeveArtOffset() {
        return sleeveArtOffset;
    }
    public void setSleeveArtOffset(final int offset) {
        sleeveArtOffset = offset;
    }

    public List<String> getKeyCards() {
        return new ArrayList<>(keyCards);
    }

    public void addKeyCard(String cardName) {
        if (cardName != null && !cardName.trim().isEmpty()) {
            String trimmed = cardName.trim();
            if (!keyCards.contains(trimmed)) {
                keyCards.add(trimmed);
            }
        }
    }

    public void removeKeyCard(String cardName) {
        if (cardName != null) {
            keyCards.remove(cardName.trim());
        }
    }

    public boolean isKeyCard(String cardName) {
        if (cardName == null) {
            return false;
        }
        return keyCards.contains(cardName.trim());
    }

    public List<String> getAltCommanders() {
        //noinspection ConstantValue
        return altCommanders == null ? new ArrayList<>() : new ArrayList<>(altCommanders);
    }

    public void addAltCommander(String cardName) {
        if (cardName != null && !cardName.trim().isEmpty()) {
            String trimmed = cardName.trim();
            if (!altCommanders.contains(trimmed)) {
                altCommanders.add(trimmed);
            }
        }
    }

    public void setDraftNotes(Map<String, String> draftNotes) {
        if (draftNotes == null) {
            return;
        }

        for(String key : draftNotes.keySet()) {
            String notes = draftNotes.get(key);
            if (notes == null || notes.isEmpty()) {
                continue;
            }
            this.draftNotes.put(key, notes.trim());
        }
    }

    public Map<String, String> getDraftNotes() {
        return draftNotes;
    }

    public void setDeckFormat(DeckFormat deckFormat0) {
        deckFormat = deckFormat0;
    }

    public DeckFormat getDeckFormat() {
        return deckFormat;
    }

    public void setSourceUrl(String sourceUrl0) {
        sourceUrl = sourceUrl0;
    }

    public String getSourceUrl() {
        return sourceUrl;
    }

    public void setReleaseSet(String releaseSet0) {
        releaseSet = releaseSet0;
    }

    public String getReleaseSet() {
        return releaseSet;
    }

    public void setReleaseDate(LocalDate releaseDate0) {
        releaseDate = releaseDate0;
    }

    public LocalDate getReleaseDate() {
        return releaseDate;
    }

    public void setAiHints(String aiHintsInfo) {
        if (aiHintsInfo == null || aiHintsInfo.trim().isEmpty()) {
            return;
        }
        String[] hints = aiHintsInfo.split("\\|");
        for (String hint : hints) {
            aiHints.add(hint.trim());
        }
    }

    public Set<String> getAiHints() {
        return aiHints;
    }

    public String getAiHint(String name) {
        for (String aiHint : aiHints) {
            if (aiHint.toLowerCase(Locale.ROOT).startsWith(name.toLowerCase(Locale.ROOT) + "$")) {
                return aiHint.substring(aiHint.indexOf("$") + 1).trim();
            }
        }
        return "";
    }

    public void setAiHint(String hintType, String hintValue) {
        if (hintValue == null || hintValue.trim().isEmpty()) {
            return;
        }

        // Remove existing hint of the same type, if any
        aiHints.removeIf(hint -> hint.toLowerCase(Locale.ROOT).startsWith(hintType.toLowerCase(Locale.ROOT) + "$"));

        // Add new hint if it's not empty
        aiHints.add(hintType + "$" + hintValue.trim());
    }

    public UnplayableAICards getUnplayableAICards() {
        if (unplayableAI == null) {
            unplayableAI = new UnplayableAICards(this);
        }
        return unplayableAI;
    }

    public static final class UnplayableAICards {
        public final Map<DeckSection, List<? extends PaperCard>> unplayable = new HashMap<>();
        public final int inMainDeck;

        private UnplayableAICards(Deck myDeck) {
            int mainDeck = 0;
            for (Entry<DeckSection, CardPool> ds : myDeck) {
                List<PaperCard> result = Lists.newArrayList();
                for (Entry<PaperCard, Integer> cp : ds.getValue()) {
                    if (forge.card.CardAiHints.isRemovedFromAiDecks(cp.getKey().getRules())) {
                        result.add(cp.getKey());
                    }
                }
                if (ds.getKey().equals(DeckSection.Main)) {
                  mainDeck = result.size();
                }
                if (!result.isEmpty()) {
                    unplayable.put(ds.getKey(), result);
                }
            }
            inMainDeck = mainDeck;
        }
    }

    @Override
    public boolean isEmpty() {
        loadDeferredSections();
        for (CardPool part : parts.values()) {
            if (!part.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    @Override
    public String getImageKey(boolean altState) {
        return null;
    }

    @Override
    public Deck getHumanDeck() {
        return this;
    }

    @Serial
    private Object readResolve() throws ObjectStreamException {
        //If we deserialized an old deck that doesn't have tags, fix it here.
        if(this.tags == null)
            return new Deck(this, this.getName() == null ? "" : this.getName());
        return this;
    }

    /** {@inheritDoc} */
    @Override
    public boolean equals(final Object o) {
        if (o instanceof DeckBase deckBase) {
            boolean deckBaseEquals = super.equals(deckBase);
            if (!deckBaseEquals)
                return false;
            // ok so far we made sure they do have the same name. Now onto comparing parts
            final Deck d = (Deck) o;
            for (DeckSection deckSection : this.parts.keySet()) {
                CardPool otherPool = d.get(deckSection);
                CardPool thisPool = this.parts.get(deckSection);
                if (!thisPool.equals(otherPool))  // this also accounts for null from d.get
                    return false;
            }
            // if we reached this far, it means all sections in this.parts are identical to d.parts
            // now let's consider the other way around, as in any section in d not in parts.
            for (DeckSection deckSection: d.parts.keySet()){
                CardPool otherPool = d.get(deckSection);
                if (!this.parts.containsKey(deckSection) && otherPool.countAll() > 0)
                    return false;
            }
            return true;
        }
        return false;
    }

    public int getAverageCMC() {
        int totalCMC = 0;
        int totalCount = 0;
        for (final Entry<DeckSection, CardPool> deckEntry : this) {
            switch (deckEntry.getKey()) {
            case Main:
            case Commander:
                for (final Entry<PaperCard, Integer> poolEntry : deckEntry.getValue()) {
                    CardRules rules = poolEntry.getKey().getRules();
                    CardType type = rules.getType();
                    if (!type.isLand() && (type.isArtifact() || type.isCreature() || type.isEnchantment() || type.isPlaneswalker() || type.isInstant() || type.isSorcery())) {
                        totalCMC += rules.getManaCost().getCMC();
                        totalCount++;
                    }
                }
                break;
            default:
                break; //ignore other sections
            }
        }
        return totalCount == 0 ? 0 : Math.round(totalCMC / totalCount);
    }

    public String generateTextExport() {
        final String nl = System.lineSeparator();
        final StringBuilder deckList = new StringBuilder();
        String dName = getName();
        //fix copying a commander netdeck then importing it again...
        if (dName.startsWith("[Commander")||dName.contains("Commander"))
            dName = "";
        deckList.append(dName == null ? "" : "Deck: "+dName + nl + nl);

        for (DeckSection s : DeckSection.values()) {
            CardPool cp = get(s);
            if (cp == null || cp.isEmpty()) {
                continue;
            }
            deckList.append(s.toString()).append(": ");
            deckList.append(nl);

            for (final Entry<String, Integer> ev: StreamUtil.stream(cp).collect(Collectors.groupingBy(ev -> ev.getKey().getCardName(), TreeMap::new, Collectors.summingInt(ev -> ev.getValue()))).entrySet()) {
                deckList.append(ev.getValue()).append(" ").append(ev.getKey()).append(nl);
            }
            deckList.append(nl);
        }
        return deckList.toString();
    }
}
