package forge.gamemodes.rogue;

import com.google.common.collect.ImmutableList;
import forge.card.ColorSet;
import forge.card.DeckHints;
import forge.card.MagicColor;
import forge.deck.CardPool;
import forge.deck.CardRelationMatrixGenerator;
import forge.deck.CommanderBracketCalculator;
import forge.deck.Deck;
import forge.deck.DeckFormat;
import forge.deck.DeckSection;
import forge.deck.DeckgenUtil;
import forge.gamemodes.limited.CardThemedCommanderDeckBuilder;
import forge.item.PaperCard;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.util.MyRandom;
import org.tinylog.Logger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/** Shared Commander selection and deck-generation machinery for Rogue content. */
public final class RogueCustomDeckGenerator {
    private RogueCustomDeckGenerator() {
    }

    public static List<PaperCard> getEligibleCommanders() {
        Set<String> commanderPoolNames = new HashSet<>();
        FModel.getCommanderPool().forEach(entry -> commanderPoolNames.add(entry.getKey().getName()));
        Map<String, PaperCard> commanders = new LinkedHashMap<>();
        for (PaperCard card : RogueConfig.getAllCards(candidate ->
            commanderPoolNames.contains(candidate.getName())
                && !candidate.getRules().canBeBackground()
                && DeckFormat.Commander.isLegalCard(candidate)
                && DeckFormat.Commander.isLegalCommander(candidate.getRules())
                && !candidate.getName().startsWith("A-"))) {
            PaperCard preferredPrint = RogueConfig.findPreferredPrint(card, RogueConfig::isEligibleRogueCard, null)
                .orElse(card);
            commanders.putIfAbsent(preferredPrint.getName(), preferredPrint);
        }
        return new ArrayList<>(commanders.values());
    }

    public static List<PaperCard> getEligiblePartnerCommanders(PaperCard commander) {
        if (commander == null || !commander.getRules().canBePartnerCommander()) {
            return Collections.emptyList();
        }
        return RogueConfig.getAllCards(candidate ->
            DeckFormat.Commander.isLegalCard(candidate)
                && DeckFormat.Commander.isLegalCommander(candidate.getRules())
                && !candidate.getName().startsWith("A-")
                && !candidate.getName().equals(commander.getName())
                && commander.getRules().canBePartnerCommanders(candidate.getRules())).stream()
            .map(card -> RogueConfig.findPreferredPrint(card, RogueConfig::isEligibleRogueCard, null).orElse(card))
            .collect(Collectors.collectingAndThen(Collectors.toList(), Collections::unmodifiableList));
    }

    /** Empty when they cannot command a deck together. */
    public static List<PaperCard> findChosenCommanders(List<PaperCard> chosenCommanders) {
        if (chosenCommanders == null || chosenCommanders.isEmpty() || chosenCommanders.size() > 2) {
            return Collections.emptyList();
        }
        PaperCard commander = getEligibleCommanders().stream()
            .filter(card -> card.getName().equals(chosenCommanders.get(0).getName()))
            .findFirst().orElse(null);
        if (commander == null) {
            return Collections.emptyList();
        }
        List<PaperCard> commanders = new ArrayList<>();
        commanders.add(commander);
        if (chosenCommanders.size() == 2) {
            PaperCard partner = getEligiblePartnerCommanders(commander).stream()
                .filter(card -> card.getName().equals(chosenCommanders.get(1).getName()))
                .findFirst().orElse(null);
            if (partner == null) {
                return Collections.emptyList();
            }
            commanders.add(partner);
        }
        return commanders;
    }

    static Map<String, List<Map.Entry<PaperCard, Integer>>> getSynergyMatrix() {
        if (!CardRelationMatrixGenerator.cardPools.containsKey(DeckFormat.Commander.toString())) {
            try {
                CardRelationMatrixGenerator.initializeFormat(DeckFormat.Commander);
            } catch (RuntimeException e) {
                Logger.warn(e, "Commander synergy data unavailable; using color-identity generation");
            }
        }
        return CardRelationMatrixGenerator.cardPools.get(DeckFormat.Commander.toString());
    }

    static List<Map.Entry<PaperCard, Integer>> getCommanderSynergy(List<PaperCard> commanders,
            Map<String, List<Map.Entry<PaperCard, Integer>>> matrix) {
        if (matrix == null) {
            return ImmutableList.of();
        }
        Map<String, Map.Entry<PaperCard, Integer>> synergy = new LinkedHashMap<>();
        for (PaperCard commander : commanders) {
            for (Map.Entry<PaperCard, Integer> entry : matrix.getOrDefault(commander.getName(), ImmutableList.of())) {
                synergy.merge(entry.getKey().getName(), entry,
                    (first, second) -> Map.entry(first.getKey(), first.getValue() + second.getValue()));
            }
        }
        return new ArrayList<>(synergy.values());
    }

    record CommanderDeckCandidates(LinkedHashMap<String, PaperCard> generatedSpells,
            LinkedHashMap<String, PaperCard> generatedRewardCards,
            LinkedHashMap<String, PaperCard> generatedLands, ThemeMatches themeMatches,
            long creatures, long nonlands) {
        int targetCreatures(int spellCount, int emptyTarget) {
            return nonlands == 0 ? emptyTarget : (int) Math.round((double) spellCount * creatures / nonlands);
        }
    }

    record ThemeMatches(Set<String> needs, Set<String> hints) {
        boolean matches(PaperCard card) {
            return needs.contains(card.getName()) || hints.contains(card.getName());
        }

        int count(Collection<PaperCard> cards) {
            return (int) cards.stream().filter(card -> !card.getRules().getType().isLand())
                .filter(this::matches).count();
        }

        List<List<PaperCard>> prioritize(List<List<PaperCard>> sources) {
            List<List<PaperCard>> prioritized = new ArrayList<>();
            for (Set<String> names : ImmutableList.of(needs, hints)) {
                for (List<PaperCard> source : sources) {
                    prioritized.add(source.stream().filter(card -> names.contains(card.getName())).collect(Collectors.toList()));
                }
            }
            return prioritized;
        }
    }

    static Stream<PaperCard> matchingCards(DeckHints hint, Iterable<PaperCard> cards, boolean includeColor) {
        if (hint == null || !hint.isValid()) {
            return Stream.empty();
        }
        return hint.filterByType(cards).entrySet().stream()
            .filter(entry -> includeColor || entry.getKey() != DeckHints.Type.COLOR)
            .flatMap(entry -> StreamSupport.stream(entry.getValue().spliterator(), false));
    }

    record CommanderInfo(ColorSet colorIdentity, Set<String> commanderNames, Set<String> bracketNames) {
        boolean isEligibleCard(PaperCard card) {
            return DeckFormat.Commander.isLegalCard(card)
                && card.getRules().getColorIdentity().hasNoColorsExcept(colorIdentity)
                && !commanderNames.contains(card.getName());
        }
    }

    static CommanderInfo getCommanderInfo(List<PaperCard> commanders) {
        ColorSet colorIdentity = ColorSet.C;
        Set<String> commanderNames = new HashSet<>();
        Set<String> bracketNames = new HashSet<>();
        for (PaperCard commander : commanders) {
            colorIdentity = ColorSet.combine(colorIdentity, commander.getRules().getColorIdentity());
            commanderNames.add(commander.getName());
            bracketNames.addAll(CommanderBracketCalculator.getCardNames(commander));
        }
        return new CommanderInfo(colorIdentity, Set.copyOf(commanderNames), Set.copyOf(bracketNames));
    }

    static CommanderDeckCandidates prepareCommanderDeckCandidates(List<PaperCard> commanders,
            List<Map.Entry<PaperCard, Integer>> synergy, Map<String, PaperCard> eligibleByName,
            Map<String, PaperCard> selectedPrintsByName, int maxBracket) {
        Set<String> needs = new HashSet<>();
        Set<String> hints = new HashSet<>();
        for (PaperCard commander : commanders) {
            matchingCards(commander.getRules().getAiHints().getDeckNeeds(), eligibleByName.values(), true)
                .map(PaperCard::getName).forEach(needs::add);
            matchingCards(commander.getRules().getAiHints().getDeckHints(), eligibleByName.values(), true)
                .map(PaperCard::getName).forEach(hints::add);
        }
        hints.removeAll(needs);

        Deck generated;
        try {
            generated = generateCommanderDeck(commanders, synergy, eligibleByName, maxBracket);
        } catch (RuntimeException e) {
            Logger.warn(e, "Could not generate Commander candidates for {}", commanders.get(0).getName());
            return null;
        }
        if (generated == null) {
            return null;
        }
        LinkedHashMap<String, PaperCard> generatedSpells = new LinkedHashMap<>();
        LinkedHashMap<String, PaperCard> generatedRewardCards = new LinkedHashMap<>();
        LinkedHashMap<String, PaperCard> generatedLands = new LinkedHashMap<>();
        List<PaperCard> generatedCards = generated.getMain().toFlatList();
        long generatedNonlands = generatedCards.stream()
            .filter(card -> !card.getRules().getType().isLand()).count();
        long generatedCreatures = generatedCards.stream()
            .filter(card -> !card.getRules().getType().isLand()
                && card.getRules().getType().isCreature()).count();
        for (PaperCard card : generatedCards) {
            addGeneratedCard(card, selectedPrintsByName, eligibleByName, generatedSpells,
                generatedRewardCards, generatedLands);
        }

        return new CommanderDeckCandidates(generatedSpells, generatedRewardCards, generatedLands,
            new ThemeMatches(needs, hints), generatedCreatures, generatedNonlands);
    }

    static Map<String, PaperCard> indexByName(List<PaperCard> cards) {
        Map<String, PaperCard> byName = new HashMap<>();
        for (PaperCard card : cards) {
            byName.putIfAbsent(card.getName(), card);
        }
        return byName;
    }

    private static Deck generateCommanderDeck(List<PaperCard> commanders,
            List<Map.Entry<PaperCard, Integer>> synergy, Map<String, PaperCard> eligibleByName, int maxBracket) {
        PaperCard commander = commanders.get(0);
        if (commanders.size() == 2 || commander.getRules().canBePartnerCommander()) {
            return generatePartnerCommanderDeck(commanders, synergy, eligibleByName, maxBracket);
        }
        Deck generated = null;
        if (!synergy.isEmpty()) {
            try {
                generated = DeckgenUtil.generateRandomCommanderDeck(commander,
                    DeckFormat.Commander, false, true, maxBracket);
            } catch (RuntimeException e) {
                Logger.warn(e, "Commander synergy generation failed for {}; using color-identity generation",
                    commander.getName());
            }
        }
        if (generated == null || generated.getMain().countAll() == 0) {
            generated = DeckgenUtil.generateRandomCommanderDeck(commander,
                DeckFormat.Commander, false, false, maxBracket);
        }
        return generated;
    }

    private static Deck generatePartnerCommanderDeck(List<PaperCard> commanders,
            List<Map.Entry<PaperCard, Integer>> synergy, Map<String, PaperCard> eligibleByName, int maxBracket) {
        List<PaperCard> synergyCards = getWeightedSynergyCards(synergy, eligibleByName);
        List<PaperCard> colorCards = new ArrayList<>(eligibleByName.values());
        Collections.shuffle(colorCards, MyRandom.getRandom());
        colorCards = colorCards.subList(0, Math.min(400, colorCards.size()));
        for (List<PaperCard> source : ImmutableList.of(synergyCards, colorCards)) {
            if (source.isEmpty()) {
                continue;
            }
            List<PaperCard> candidates = limitCardsToCommanderBracket(source, commanders, maxBracket);
            Deck generated = buildCommanderDeck(commanders, candidates);
            if (generated != null) {
                return generated;
            }
        }
        return null;
    }

    static List<PaperCard> getWeightedSynergyCards(List<Map.Entry<PaperCard, Integer>> synergy,
            Map<String, PaperCard> eligibleByName) {
        // Match DeckgenUtil's weighted random ordering of synergy candidates.
        List<Map.Entry<PaperCard, Integer>> weightedSynergy = new ArrayList<>(synergy);
        Map<Map.Entry<PaperCard, Integer>, Double> sortKeys = new IdentityHashMap<>();
        for (Map.Entry<PaperCard, Integer> entry : weightedSynergy) {
            sortKeys.put(entry, Math.log(MyRandom.getRandom().nextDouble()) / Math.max(1, entry.getValue()));
        }
        weightedSynergy.sort(Comparator.comparingDouble(sortKeys::get).reversed());
        return getSynergyCards(weightedSynergy, eligibleByName);
    }

    private static List<PaperCard> limitCardsToCommanderBracket(List<PaperCard> cards,
            List<PaperCard> commanders, int maxBracket) {
        if (maxBracket < 1 || maxBracket >= 4) {
            return cards;
        }
        Set<String> completeNames = new HashSet<>();
        for (PaperCard commander : commanders) {
            completeNames.addAll(CommanderBracketCalculator.getCardNames(commander));
        }
        List<PaperCard> candidates = new ArrayList<>();
        for (PaperCard card : cards) {
            Set<String> nextNames = new HashSet<>(completeNames);
            nextNames.addAll(CommanderBracketCalculator.getCardNames(card));
            if (CommanderBracketCalculator.calculate(nextNames).getBracket() <= maxBracket) {
                candidates.add(card);
                completeNames = nextNames;
            }
        }
        return candidates;
    }

    static Deck buildCommanderDeck(List<PaperCard> commanders, List<PaperCard> candidates) {
        PaperCard commander = commanders.get(0);
        PaperCard partner = commanders.size() == 2 ? commanders.get(1) : null;
        // The wrapper chooses its own partner; this builder keeps the selected command zone.
        try {
            CardThemedCommanderDeckBuilder builder = new CardThemedCommanderDeckBuilder(
                commander, partner, candidates, false, DeckFormat.Commander);
            builder.setSingleton(true);
            builder.setUseArtifacts(!FModel.getPreferences().getPrefBoolean(FPref.DECKGEN_ARTIFACTS));
            CardPool cards = builder.getDeck(DeckFormat.Commander.getMainRange().getMaximum(), false);
            if (cards.isEmpty()) {
                return null;
            }
            Deck generated = new Deck(commander.getName());
            generated.getMain().addAll(cards);
            generated.getOrCreate(DeckSection.Commander).addAllFlat(commanders);
            return generated;
        } catch (RuntimeException e) {
            Logger.warn(e, "Could not generate a deck for the selected command zone of {}",
                commander.getName());
            return null;
        }
    }

    private static void addGeneratedCard(PaperCard card, Map<String, PaperCard> startingByName,
            Map<String, PaperCard> eligibleByName, Map<String, PaperCard> generatedSpells,
            Map<String, PaperCard> generatedRewardCards, Map<String, PaperCard> generatedLands) {
        PaperCard eligibleCard = eligibleByName.get(card.getName());
        if (eligibleCard != null && !eligibleCard.getRules().getType().isBasicLand()) {
            generatedRewardCards.putIfAbsent(eligibleCard.getName(), eligibleCard);
        }
        PaperCard startingCard = startingByName.get(card.getName());
        if (startingCard == null) {
            return;
        }
        if (startingCard.getRules().getType().isLand()) {
            if (!startingCard.getRules().getType().isBasicLand()) {
                generatedLands.putIfAbsent(startingCard.getName(), startingCard);
            }
        } else {
            generatedSpells.putIfAbsent(startingCard.getName(), startingCard);
        }
    }

    static List<PaperCard> getHighCurveSynergyCards(List<Map.Entry<PaperCard, Integer>> synergy,
            Map<String, PaperCard> generatedSpells, int maxManaValue) {
        return getSynergyCards(synergy, generatedSpells).stream()
            .filter(card -> card.getRules().getManaCost().getCMC() >= 4
                && card.getRules().getManaCost().getCMC() <= maxManaValue)
            .collect(Collectors.toList());
    }

    static List<PaperCard> getSynergyCards(List<Map.Entry<PaperCard, Integer>> synergy,
            Map<String, PaperCard> cardsByName) {
        List<PaperCard> fallback = new ArrayList<>();
        for (Map.Entry<PaperCard, Integer> entry : synergy) {
            PaperCard card = cardsByName.get(entry.getKey().getName());
            if (card != null) {
                fallback.add(card);
            }
        }
        return fallback;
    }

    static int fixingColors(PaperCard land, ColorSet commanderColors) {
        if (land.getRules().getOracleText().toLowerCase(Locale.ROOT).contains("any color")) {
            return commanderColors.countColors();
        }
        return Integer.bitCount(land.getRules().getDeckbuildingColors().getColor()
            & commanderColors.getColor());
    }

    /** Fills the list to the target count with basic lands in the commander's colors. */
    public static boolean skipBasicLands(List<PaperCard> lands, ColorSet colors, String landEdition,
            int targetLandCount) {
        String[] basicNames = {"Plains", "Island", "Swamp", "Mountain", "Forest"};
        byte[] basicColors = {MagicColor.WHITE, MagicColor.BLUE, MagicColor.BLACK,
            MagicColor.RED, MagicColor.GREEN};
        List<PaperCard> basics = new ArrayList<>();
        for (int i = 0; i < basicNames.length; i++) {
            if (colors.hasAnyColor(basicColors[i])) {
                PaperCard basic = RogueConfig.getBasicLandPrint(basicNames[i], landEdition);
                if (basic == null) {
                    return true;
                }
                basics.add(basic);
            }
        }
        if (basics.isEmpty()) {
            PaperCard wastes = RogueConfig.getBasicLandPrint("Wastes", landEdition);
            if (wastes == null) {
                return true;
            }
            basics.add(wastes);
        }
        for (int i = 0; lands.size() < targetLandCount; i++) {
            lands.add(basics.get(i % basics.size()));
        }
        return false;
    }
}
