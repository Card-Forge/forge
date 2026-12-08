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

import com.google.common.collect.Iterables;
import forge.StaticData;
import forge.card.*;
import forge.deck.generation.DeckGenPool;
import forge.deck.generation.DeckGeneratorBase.FilterCMC;
import forge.deck.generation.IDeckGenPool;
import forge.game.GameFormat;
import forge.item.IPaperCard;
import forge.item.PaperCard;
import forge.item.PaperCardPredicates;
import forge.util.Aggregates;
import forge.util.Localizer;
import forge.util.TextUtil;
import org.apache.commons.lang3.Range;
import org.apache.commons.lang3.tuple.ImmutablePair;

import java.util.*;
import java.util.Map.Entry;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class DeckFormat {
    public static final String CONSTRUCTED = "Constructed";
    public static final String QUEST_DECK = "QuestDeck";
    public static final String LIMITED = "Limited";
    public static final String COMMANDER = "Commander";
    public static final String ROGUE_COMMANDER = "RogueCommander";
    public static final String COMMANDER_DRAFT = "CommanderDraft";
    public static final String OATHBREAKER = "Oathbreaker";
    public static final String BRAWL = "Brawl";
    public static final String TINY_LEADERS = "Tiny Leaders";
    public static final String DUEL_COMMANDER = "Duel Commander";
    public static final String PLANAR_CONQUEST = "PlanarConquest";
    public static final String ADVENTURE = "Adventure";
    public static final String ADVENTURE_COMMANDER = "AdventureCommander";
    public static final String VANGUARD = "Vanguard";
    public static final String PLANECHASE = "Planechase";
    public static final String ARCHENEMY = "Archenemy";
    public static final String PUZZLE = "Puzzle";

    // CR 123.2a
    public static final int CHOSEN_STICKER_SHEETS = 3;

    private final static String ADVPROCLAMATION = "Advantageous Proclamation";
    // private final static String SOVREALM = "Sovereign's Realm";

    public static DeckFormat named(String name) {
        final StaticData data = StaticData.instance();
        final GameFormat.Collection formats = data == null ? null : data.getFormats();
        if (formats == null) {
            throw new IllegalStateException("No formats are loaded, so there is no deck format named " + name);
        }
        final GameFormat format = formats.findNamed(name);
        if (format == null) {
            throw new IllegalArgumentException("No deck format named " + name);
        }
        return format.getDeckFormat();
    }

    private final GameFormat format;
    private final Range<Integer> mainRange;
    private final Range<Integer> sideRange;
    private final int maxCardCopies;
    private final boolean commandZone;
    private final boolean signatureSpell;
    private final boolean planeswalkerCommanders;
    private final boolean sideboardCompanionOnly;
    private final boolean draftedExtraSections;
    private final boolean draftedCommanders;
    private final boolean allowCustomCards;
    private final Set<DeckSection> sections; // null => derived from the other rules
    private final Integer maxManaValue;

    /**
     * The deck rules of a format file. A format built in code, or loaded without Constructed's file, has no deck size,
     * sideboard or copy limit, so it takes Constructed's.
     */
    public DeckFormat(GameFormat format0) {
        format = format0;
        final GameFormat.DeckRules rules = format.getDeckRules();
        commandZone = rules.commandZone();
        sideboardCompanionOnly = rules.sideboardCompanionOnly();
        mainRange = rules.deckSize() != null ? rules.deckSize() : Range.of(60, Integer.MAX_VALUE);
        sideRange = rules.sideboard() != null ? rules.sideboard() : Range.of(0, 15);
        maxCardCopies = rules.maxCopies() != null ? rules.maxCopies() : 4;
        signatureSpell = rules.signatureSpell();
        planeswalkerCommanders = rules.planeswalkerCommanders();
        draftedExtraSections = rules.draftedExtraSections();
        draftedCommanders = rules.draftedCommanders();
        allowCustomCards = rules.allowCustomCards();
        sections = rules.sections();
        maxManaValue = rules.maxManaValue();
    }

    public String getName() {
        return format.getName();
    }

    public GameFormat getGameFormat() {
        return format;
    }

    @Override
    public String toString() {
        return getName();
    }

    public boolean hasCommander() {
        return commandZone;
    }

    public boolean hasSignatureSpell() {
        return signatureSpell;
    }

    public boolean hasDraftedExtraSections() {
        return draftedExtraSections;
    }

    public boolean hasDraftedCommanders() {
        return draftedCommanders;
    }

    /** True if the format allows custom cards whatever the preference says. */
    public boolean allowsCustomCards() {
        return allowCustomCards;
    }

    /**
     * @return the sideRange
     */
    public Range<Integer> getSideRange() {
        return sideRange;
    }

    /**
     * @return the mainRange
     */
    public Range<Integer> getMainRange() {
        return mainRange;
    }

    /**
     * @return the default maximum copies of a card in this format.
     */
    public int getMaxCardCopies() {
        return maxCardCopies;
    }

    /**
     * @return the maximum copies of the specified card allowed in this format. This does not include ban or restricted lists.
     */
    public int getMaxCardCopies(PaperCard card) {
        if(canHaveSpecificNumberInDeck(card) != null)
            return canHaveSpecificNumberInDeck(card);
        if (canHaveAnyNumberOf(card))
            return Integer.MAX_VALUE;
        if (card.getRules().isVariant()) {
            DeckSection section = DeckSection.matchingSection(card);
            if(section == DeckSection.Planes && card.getRules().getType().isPhenomenon())
                return 2; //These are two-of.
            return getExtraSectionMaxCopies(section);
        }
        return this.getMaxCardCopies();
    }

    public int getExtraSectionMaxCopies(DeckSection section) {
        if (draftedExtraSections && (section == DeckSection.Attractions || section == DeckSection.Contraptions))
            return Integer.MAX_VALUE;
        return switch (section) {
            case Avatar, Commander, Planes, Dungeon, Attractions, Contraptions, Stickers -> 1;
            case Schemes -> 2;
            case Conspiracy -> Integer.MAX_VALUE;
            default -> maxCardCopies;
        };
    }

    /**
     * @return the deck sections used by most decks in this format.
     */
    public EnumSet<DeckSection> getPrimaryDeckSections() {
        if(sections != null)
            return EnumSet.copyOf(sections);
        EnumSet<DeckSection> out = EnumSet.of(DeckSection.Main);
        if(sideRange.getMaximum() > 0)
            out.add(DeckSection.Sideboard);
        if(hasCommander())
            out.add(DeckSection.Commander);
        return out;
    }

    public String getDeckConformanceProblem(Deck deck) {
        if (deck == null) {
            return "is not selected";
        }

        int deckSize = deck.getMain().countAll();

        int min = getMainRange().getMinimum();
        int max = getMainRange().getMaximum();
        // boolean noBasicLands = false;

        // Adjust minimum base on number of Advantageous Proclamation or similar cards
        CardPool conspiracies = deck.get(DeckSection.Conspiracy);
        if (conspiracies != null) {
            min -= (5 * conspiracies.countByName(ADVPROCLAMATION));
            // Commented out to remove warnings from the code.
            // noBasicLands = conspiracies.countByName(SOVREALM) > 0;
        }

        // Commander DeckRules (forge.deck.DeckRule), gathered once for use below.
        final List<DeckRuleColorIdentity> commanderCIRules = new ArrayList<>();
        final List<DeckRuleSize> commanderSizeRules = new ArrayList<>();
        if (hasCommander()) {
            for (final PaperCard cmd : deck.getCommanders()) {
                for (final DeckRule rule : DeckRule.parseAll(cmd)) {
                    if (!rule.isActiveFor(DeckSection.Commander)) {
                        continue;
                    }
                    if (rule instanceof DeckRuleColorIdentity) {
                        commanderCIRules.add((DeckRuleColorIdentity) rule);
                    } else if (rule instanceof DeckRuleSize) {
                        commanderSizeRules.add((DeckRuleSize) rule);
                    }
                }
            }
        }
        for (final DeckRuleSize sizeRule : commanderSizeRules) {
            if (sizeRule.removesMaxDeckSize()) {
                max = Integer.MAX_VALUE;
            } else if (max != Integer.MAX_VALUE) {
                max += sizeRule.getMaxDelta();
            }
        }

        if (hasCommander()) {
            final String commanderProblem = getCommanderConformanceProblem(deck, commanderCIRules);
            if (commanderProblem != null) {
                return commanderProblem;
            }
            if (!signatureSpell && deck.getCommanders().size() == 2) {
                // Two commander = 98 cards
                min--;
                max--;
            }
        }

        if (deckSize < min) {
            return TextUtil.concatWithSpace("should have at least", String.valueOf(min), "cards");
        }

        if (deckSize > max) {
            return TextUtil.concatWithSpace("should have no more than", String.valueOf(max), "cards");
        }

        if (deck.has(DeckSection.Attractions)) {
            String attractionError = getAttractionDeckConformanceProblem(deck);
            if (attractionError != null)
                return attractionError;
        }

        if (deck.has(DeckSection.Stickers)) {
            String stickerError = getStickerSheetConformanceProblem(deck);
            if (stickerError != null)
                return stickerError;
        }

        if (deck.has(DeckSection.Contraptions)) {
            String contraptionError = getContraptionDeckConformanceProblem(deck);
            if (contraptionError != null)
                return contraptionError;
        }

        final int maxCopies = getMaxCardCopies();
        // Must contain no more than 4 of the same card shared among the main deck and sideboard, except
        // basic lands, Shadowborn Apostle, Relentless Rats and Rat Colony.
        // Seven Dwarves can have 7 in the deck. More than 7 in deck + sb is ok in Limited

        final CardPool allCards = deck.getAllCardsInASinglePool(hasCommander(), false);

        // Should group all cards by name, so that different editions of same card are really counted as the same card
        for (final Entry<String, Integer> cp : Aggregates.groupSumBy(allCards, pc -> StaticData.instance().getCommonCards().getNormalizedName(pc.getName()))) {
            IPaperCard simpleCard = StaticData.instance().getCommonCards().getCard(cp.getKey());
            if (simpleCard != null && simpleCard.getRules().isCustom() && !allowCustomCards && !StaticData.instance().allowCustomCardsInDecksConformance())
                return TextUtil.concatWithSpace("contains a Custom Card:", cp.getKey(), "\nPlease Enable Custom Cards in Forge Preferences to use this deck.");
            // Might cause issues since it ignores "Special" Cards
            if (simpleCard == null) {
                simpleCard = StaticData.instance().getVariantCards().getCard(cp.getKey());
                if (simpleCard == null) {
                    return TextUtil.concatWithSpace("contains the nonexisting card", cp.getKey());
                }
            }

            if (canHaveAnyNumberOf(simpleCard)) {
                continue;
            }

            Integer cardCopies = canHaveSpecificNumberInDeck(simpleCard);
            if (cardCopies != null && deck.getMain().countByName(cp.getKey()) > cardCopies) {
                return TextUtil.concatWithSpace("must not contain more than", String.valueOf(cardCopies), "copies of the card", cp.getKey());
            }

            if (cardCopies == null && cp.getValue() > maxCopies) {
                return TextUtil.concatWithSpace("must not contain more than", String.valueOf(maxCopies), "copies of the card", cp.getKey());
            }
        }

        // The sideboard must contain either 0 or 15 cards
        int sideboardSize = deck.has(DeckSection.Sideboard) ? deck.get(DeckSection.Sideboard).countAll() : 0;
        Range<Integer> sbRange = getSideRange();
        if (sideboardSize > 0 && !sbRange.contains(sideboardSize)) {
            return sbRange.getMinimum().equals(sbRange.getMaximum())
                ? TextUtil.concatWithSpace("must have a sideboard of", String.valueOf(sbRange.getMinimum()), "cards or no sideboard at all")
                : TextUtil.concatWithSpace("must have a sideboard of", String.valueOf(sbRange.getMinimum()), "to", String.valueOf(sbRange.getMaximum()), "cards or no sideboard at all");
        }

        if (sideboardCompanionOnly && deck.has(DeckSection.Sideboard)) {
            for (final Entry<PaperCard, Integer> cp : deck.get(DeckSection.Sideboard)) {
                CardRules rules = cp.getKey().getRules();
                if (!rules.hasStartOfKeyword("Companion")) {
                    return Localizer.getInstance().getMessage("lblDuelCommanderOnlyCompanion", cp.getKey().getName(), getName());
                }
                if (format.getBannedAsCompanionCardNames().contains(rules.getName())) {
                    return Localizer.getInstance().getMessage("lblDuelCommanderBannedAsCompanion", cp.getKey().getName(), getName());
                }
            }
        }

        return format.getDeckConformanceProblem(deck);
    }

    /**
     * Checks only the commander part of a deck: the commander(s) themselves, partnerships,
     * and that every card in the main deck and sideboard fits their color identity
     * (the main deck only for Commander Draft).
     * Deck size and card copies are not checked.
     * @return a description of the problem, or null if the commanders are fine
     */
    public String getCommanderConformanceProblem(final Deck deck) {
        if (!hasCommander()) {
            return null;
        }
        final List<DeckRuleColorIdentity> commanderCIRules = new ArrayList<>();
        for (final PaperCard cmd : deck.getCommanders()) {
            for (final DeckRule rule : DeckRule.parseAll(cmd)) {
                if (rule instanceof DeckRuleColorIdentity && rule.isActiveFor(DeckSection.Commander)) {
                    commanderCIRules.add((DeckRuleColorIdentity) rule);
                }
            }
        }
        return getCommanderConformanceProblem(deck, commanderCIRules);
    }

    private String getCommanderConformanceProblem(final Deck deck, final List<DeckRuleColorIdentity> commanderCIRules) {
        byte cmdCI = 0;
        int wildColors = 0;
        if (signatureSpell) { // 1 Oathbreaker and 1 Signature Spell
            PaperCard oathbreaker = deck.getOathbreaker();
            if (oathbreaker == null) {
                return "is missing an oathbreaker";
            }
            if (deck.getSignatureSpell() == null) {
                return "is missing a signature spell";
            }
            if (deck.getCommanders().size() > 2) {
                return "has too many commanders";
            }
            cmdCI = oathbreaker.getRules().getColorIdentity().getColor();
        } else { // 1 Commander or 2 Partner Commanders
            final List<PaperCard> commanders = deck.getCommanders();

            if (commanders.isEmpty()) {
                return Localizer.getInstance().getMessage("lblPlayerDoesntHaveCommander");
            }

            if (commanders.size() > 2) {
                return "has too many commanders";
            }

            for (PaperCard pc : commanders) {
                if (!isEligibleCommander(pc.getRules()) || !isLegalCard(pc)) {
                    return "has an illegal commander";
                }
                cmdCI |= pc.getRules().getColorIdentity().getColor();
                wildColors += pc.getRules().getAddsWildCardColor() ? 1 : 0;
            }

            // Special check for Partner
            if (commanders.size() == 2) {
                PaperCard a = commanders.get(0);
                PaperCard b = commanders.get(1);

                if (!canPartner(deck, a.getRules(), b.getRules())) {
                    return "has an illegal commander partnership";
                }
            }
        }

        final List<PaperCard> erroneousCI = new ArrayList<>();

        Set<String> basicLandNames = new HashSet<>();
        for (final Entry<PaperCard, Integer> cp : deck.get(DeckSection.Main)) {
            // If colourless commander allow one type of basic land
            if (cmdCI == 0 && cp.getKey().getRules().getType().isBasicLand()){
                basicLandNames.add(cp.getKey().getName());
                if(basicLandNames.size() < 2){
                    continue;
                }
            }
            if (allowsOffColorIdentity(commanderCIRules, cp.getKey().getRules())) {
                continue;
            }
            if (approvesAdditionalColor(commanderCIRules, cp.getKey().getRules(), cmdCI)) {
                continue;
            }
            ColorSet missingColors = cp.getKey().getRules().getColorIdentity().getMissingColors(cmdCI);
            if (missingColors.countColors() > 0) {
                if (missingColors.countColors() <= wildColors) {
                    wildColors -= missingColors.countColors();
                    cmdCI |= missingColors.getColor();
                } else {
                    erroneousCI.add(cp.getKey());
                }
            }
        }
        // A commander draft sideboard holds the rest of the drafted pool
        if (deck.has(DeckSection.Sideboard) && !draftedCommanders) {
            for (final Entry<PaperCard, Integer> cp : deck.get(DeckSection.Sideboard)) {
                if (allowsOffColorIdentity(commanderCIRules, cp.getKey().getRules())) {
                    continue;
                }
                if (approvesAdditionalColor(commanderCIRules, cp.getKey().getRules(), cmdCI)) {
                    continue;
                }
                if (!cp.getKey().getRules().getColorIdentity().hasNoColorsExcept(cmdCI)) {
                    erroneousCI.add(cp.getKey());
                }
            }
        }

        if (!erroneousCI.isEmpty()) {
            StringBuilder sb = new StringBuilder("contains one or more cards that do not match the commanders color identity:");

            for (PaperCard cp : erroneousCI) {
                sb.append("\n").append(cp.getName());
            }

            return sb.toString();
        }
        return null;
    }

    /** True if any active commander DeckRule:ColorIdentity exempts this candidate card. */
    public static boolean allowsOffColorIdentity(final List<DeckRuleColorIdentity> ciRules, final CardRules candidate) {
        for (final DeckRuleColorIdentity rule : ciRules) {
            if (rule.allowsOffColorIdentity(candidate)) {
                return true;
            }
        }
        return false;
    }

    /** True if some active commander DeckRule:ColorIdentity's player-chosen AllowedAdditionalColor$ colors cover this candidate. */
    public static boolean approvesAdditionalColor(final List<DeckRuleColorIdentity> ciRules, final CardRules candidate, final byte commanderCI) {
        for (final DeckRuleColorIdentity rule : ciRules) {
            if (rule.approvesAdditionalColor(candidate, commanderCI)) {
                return true;
            }
        }
        return false;
    }

    public String getAttractionDeckConformanceProblem(Deck deck) {
        if (draftedExtraSections) {
            //Limited attraction decks have a minimum size of 3 and no singleton restriction.
            if (deck.get(DeckSection.Attractions).countAll() < 3)
                return "must contain at least 3 attractions, or none at all";
            return null;
        }
        CardPool attractionDeck = deck.get(DeckSection.Attractions);
        if (attractionDeck.countAll() < 10)
            return "must contain at least 10 attractions, or none at all";
        for (Entry<PaperCard, Integer> cp : attractionDeck) {
            // Constructed Attraction deck must be singleton
            if (attractionDeck.countByName(cp.getKey()) > 1)
                return TextUtil.concatWithSpace("contains more than 1 copy of the attraction", cp.getKey().getName());
        }
        return null;
    }

    public String getStickerSheetConformanceProblem(Deck deck) {
        if (draftedExtraSections) {
            //CR 123.2b
            if (deck.get(DeckSection.Stickers).countAll() > CHOSEN_STICKER_SHEETS)
                return TextUtil.concatWithSpace("must contain no more than",
                        String.valueOf(CHOSEN_STICKER_SHEETS), "sticker sheets");
            return null;
        }
        CardPool stickerSheets = deck.get(DeckSection.Stickers);
        //CR 123.2a
        if (stickerSheets.countAll() < 10)
            return "must contain at least 10 sticker sheets, or none at all";
        for (Entry<PaperCard, Integer> cp : stickerSheets) {
            if (stickerSheets.countByName(cp.getKey()) > 1)
                return TextUtil.concatWithSpace("contains more than 1 copy of the sticker sheet",
                        cp.getKey().getName());
        }
        return null;
    }

    public String getContraptionDeckConformanceProblem(Deck deck) {
        //Limited contraption decks have no restrictions.
        if (draftedExtraSections)
            return null;
        CardPool contraptionDeck = deck.get(DeckSection.Contraptions);
        if (contraptionDeck.countAll() < 15)
            return "must contain at least 15 contraptions, or none at all";
        for (Entry<PaperCard, Integer> cp : contraptionDeck) {
            // Constructed Contraption deck must be singleton
            if (contraptionDeck.countByName(cp.getKey()) > 1)
                return TextUtil.concatWithSpace("contains more than 1 copy of the contraption", cp.getKey().getName());
        }
        return null;
    }

    public static boolean canHaveAnyNumberOf(final IPaperCard iCard) {
        return iCard.getRules().getType().isBasicLand()
            || Iterables.contains(iCard.getRules().getMainPart().getKeywords(),
                "A deck can have any number of cards named CARDNAME.");
    }

    public static Integer canHaveSpecificNumberInDeck(final IPaperCard card) {
        // Ideally, this would be parsed during card parsing and set this value
        return card.getRules().getKeywordMagnitude("DeckLimit");
    }

    public static String getPlaneSectionConformanceProblem(final CardPool planes) {
        // Must contain at least 10 planes/phenomenons, but max 2 phenomenons. Singleton.
        if (planes == null || planes.countAll() < 10) {
            return "should have at least 10 planes";
        }
        int phenoms = 0;
        for (Entry<PaperCard, Integer> cp : planes) {
            if (cp.getKey().getRules().getType().hasType(CardType.CoreType.Phenomenon)) {
                phenoms++;
            }
            if (cp.getValue() > 1) {
                return "must not contain multiple copies of any Plane or Phenomena";
            }
        }
        if (phenoms > 2) {
            return "must not contain more than 2 Phenomena";
        }
        return null;
    }

    public static String getSchemeSectionConformanceProblem(final CardPool schemes) {
        // Must contain at least 20 schemes, max 2 of each.
        if (schemes == null || schemes.countAll() < 20) {
            return "must contain at least 20 schemes";
        }

        for (Entry<PaperCard, Integer> cp : schemes) {
            if (cp.getValue() > 2) {
                return TextUtil.concatWithSpace("must not contain more than 2 copies of any Scheme, but has", String.valueOf(cp.getValue()), "of", TextUtil.enclosedSingleQuote(cp.getKey().getName()));
            }
        }
        return null;
    }

    public IDeckGenPool getCardPool(IDeckGenPool basePool) {
        if (!format.hasCardFilter()) {
            return basePool;
        }
        DeckGenPool filteredPool = new DeckGenPool();
        for (PaperCard pc : basePool.getAllCards()) {
            if (format.getFilterRules().test(pc)) {
                filteredPool.add(pc);
            }
        }
        return filteredPool;
    }

    public void adjustCMCLevels(List<ImmutablePair<FilterCMC, Integer>> cmcLevels) {
        if (maxManaValue == null) {
            return;
        }
        cmcLevels.clear();
        cmcLevels.add(ImmutablePair.of(new FilterCMC(0, 1), 3));
        for (int cmc = 2; cmc <= maxManaValue; cmc++) {
            cmcLevels.add(ImmutablePair.of(new FilterCMC(cmc, cmc), 3));
        }
    }

    public boolean isLegalCard(PaperCard pc) {
        return format.getFilterRules().test(pc);
    }

    public boolean isLegalCommander(CardRules rules) {
        // The filter judges a card by its rules, so any printing stands for them
        final PaperCard card = StaticData.instance().getCommonCards().getCard(rules.getName());
        return (card == null || isLegalCard(card)) && isEligibleCommander(rules);
    }

    private boolean isEligibleCommander(CardRules rules) {
        if (format.getBannedAsCommanderCardNames().contains(rules.getName())) {
            return false;
        }
        if (signatureSpell) {
            return rules.canBeOathbreaker();
        }
        if (planeswalkerCommanders) {
            return rules.canBeBrawlCommander();
        }
        return rules.canBeCommander();
    }

    /** Without legality checks any creature or planeswalker may command, except in signature spell formats. */
    public boolean isAllowedCommander(CardRules rules, boolean enforceLegality) {
        if (isLegalCommander(rules)) {
            return true;
        }
        return !enforceLegality && !hasSignatureSpell() && (rules.canBeCreature() || rules.getType().isPlaneswalker());
    }

    /** Without legality checks any two allowed commanders may command together. */
    public boolean isAllowedPartnership(Deck deck, CardRules a, CardRules b, boolean enforceLegality) {
        if (canPartner(deck, a, b)) {
            return !enforceLegality || isLegalCommander(a) && isLegalCommander(b);
        }
        return !enforceLegality && isAllowedCommander(a, false) && isAllowedCommander(b, false);
    }

    /** The deck's only commander, if the card may join it as a partner. */
    public PaperCard getPartnerableCommander(Deck deck, PaperCard card, boolean enforceLegality) {
        // Oathbreaker partners would need to track whose signature spell is whose
        if (hasSignatureSpell()) {
            return null;
        }
        List<PaperCard> commanders = deck.getCommanders();
        if (commanders.size() != 1) {
            return null;
        }
        PaperCard commander = commanders.get(0);
        if (maxCardCopies == 1 && commander.getName().equals(card.getName())) {
            return null;
        }
        return isAllowedPartnership(deck, commander.getRules(), card.getRules(), enforceLegality) ? commander : null;
    }

    /**
     * @param partnerOf the commander the card joins, or null when it replaces the current commander
     * @return the warning to confirm before placing the card, or null if the placement is legal
     */
    public String getIllegalCommanderWarning(Deck deck, PaperCard card, PaperCard partnerOf) {
        if (partnerOf != null && !canPartner(deck, partnerOf.getRules(), card.getRules())) {
            return Localizer.getInstance().getMessage("lblConfirmIllegalPartner", card.getName(), partnerOf.getName());
        }
        if (hasSignatureSpell() || isEligibleCommander(card.getRules()) && isLegalCard(card)) {
            return null;
        }
        return Localizer.getInstance().getMessage("lblConfirmIllegalCommander", card.getName());
    }

    private boolean canPartner(Deck deck, CardRules a, CardRules b) {
        return a.canBePartnerCommanders(b, draftedCommanders
                && hasImpliedPartnership(deck.getAllCardsInASinglePool(false, false).toFlatList()));
    }

    /**
     * The Commander Draft rules of each drafted card's set, or null for a card from another set.
     * Basic lands are added after the draft. A draft that mixes sets gets every set's rules.
     */
    private static Stream<DraftOptions> getCommanderDraftOptions(Collection<PaperCard> drafted) {
        return drafted.stream().filter(pc -> !pc.getRules().getType().isBasicLand()).map(pc -> {
            CardEdition edition = StaticData.instance().getEditions().get(pc.getEdition());
            return edition != null && edition.getDraftType() == CardEdition.DraftType.Commander ? edition.getDraftOptions() : null;
        });
    }

    /** True only if every non-basic card comes from a Commander Draft set, since cubes and Full drafts mix in printings from those sets. */
    public static boolean isCommanderDraft(Collection<PaperCard> drafted) {
        return getCommanderDraftOptions(drafted).anyMatch(Objects::nonNull)
                && getCommanderDraftOptions(drafted).allMatch(Objects::nonNull);
    }

    public static boolean hasImpliedPartnership(Collection<PaperCard> drafted) {
        return getCommanderDraftOptions(drafted).filter(Objects::nonNull).anyMatch(DraftOptions::impliesMonocoloredPartnership);
    }

    /** The commanders a player may use without drafting them, such as The Prismatic Piper. */
    public static List<String> getFreeCommanders(Collection<PaperCard> drafted) {
        return getCommanderDraftOptions(drafted).filter(Objects::nonNull).map(DraftOptions::getFreeCommander)
                .filter(name -> !name.isEmpty()).distinct().collect(Collectors.toList());
    }

    public Predicate<Deck> isLegalDeckPredicate() {
        return deck -> getDeckConformanceProblem(deck) == null;
    }

    public Predicate<Deck> hasLegalCardsPredicate(boolean enforceDeckLegality) {
        return deck -> {
            if (!enforceDeckLegality)
                return true;
            for (final Entry<PaperCard, Integer> cp : deck.getAllCardsInASinglePool()) {
                if (!isLegalCard(cp.getKey())) {
                    System.err.println(
                            "Excluding deck: '" + deck +
                            "' Reason: '" + cp.getKey() + "' is not legal."
                    );
                    return false;
                }
            }
            return true;
        };
    }

    public Predicate<PaperCard> isLegalCardPredicate() {
        return this::isLegalCard;
    }

    public Predicate<PaperCard> isLegalCommanderPredicate() {
        return card -> isEligibleCommander(card.getRules()) && isLegalCard(card);
    }

    /**
     * @param commanders the deck's current commander(s); their AllowedAdditionalColor$ picks live
     * on their marked colors, so no priming from the rest of the deck is needed.
     */
    public Predicate<PaperCard> isLegalCardForCommanderPredicate(List<PaperCard> commanders) {
        byte cmdCI = 0;
        final List<DeckRuleColorIdentity> ciRules = new ArrayList<>();
        for (final PaperCard p : commanders) {
            cmdCI |= p.getRules().getColorIdentity().getColor();
            for (final DeckRule rule : DeckRule.parseAll(p)) {
                if (rule instanceof DeckRuleColorIdentity && rule.isActiveFor(DeckSection.Commander)) {
                    ciRules.add((DeckRuleColorIdentity) rule);
                }
            }
        }
        if(cmdCI == MagicColor.ALL_COLORS)
            return x -> true;
        final byte finalCmdCI = cmdCI;
        Predicate<CardRules> predicate = CardRulesPredicates.hasColorIdentity(cmdCI)
                .or(candidate -> allowsOffColorIdentity(ciRules, candidate))
                .or(candidate -> approvesAdditionalColor(ciRules, candidate, finalCmdCI));
        if (commanders.size() == 1 && commanders.get(0).getRules().canBePartnerCommander()) {
            // Also show available partners a commander can have a partner.
            // 702.124g If a legendary card has more than one partner ability, you may choose which one to use when designating your commander, but you can’t use both.
            // Notably, no partner ability or combination of partner abilities can ever let a player have more than two commanders.
            predicate = predicate.or(CardRulesPredicates.canBePartnerCommanderWith(commanders.get(0).getRules()));
        }
        return PaperCardPredicates.fromRules(predicate);
    }
}
