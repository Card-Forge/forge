package forge.gamemodes.rogue;

import static forge.gamemodes.rogue.RogueCustomDeckGenerator.matchingCards;

import com.google.common.collect.HashMultiset;
import com.google.common.collect.Multiset;
import forge.card.CardAiHints;
import forge.card.ColorSet;
import forge.card.DeckHints;
import forge.card.MagicColor;
import forge.deck.CommanderBracketCalculator;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.gamemodes.rogue.RogueCustomDeckGenerator.CommanderDeckCandidates;
import forge.gamemodes.rogue.RogueCustomDeckGenerator.CommanderInfo;
import forge.item.PaperCard;
import forge.localinstance.properties.ForgeConstants;
import forge.util.Aggregates;
import forge.util.MyRandom;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.tinylog.Logger;

/** Generates opponent decks in Rogue Commander's Planebound format. */
public final class RoguePlaneboundDeckGenerator {
    private RoguePlaneboundDeckGenerator() {
    }

    public enum ActConfiguration {
        ACT_1("Act 1", 2, Set.of(
            "Sol Ring", "Arcane Signet", "Path to Exile", "Swords to Plowshares",
            "Blood Crypt", "Breeding Pool", "Godless Shrine", "Hallowed Fountain", "Overgrown Tomb",
            "Sacred Foundry", "Steam Vents", "Stomping Ground", "Temple Garden", "Watery Grave",
            "Arid Mesa", "Bloodstained Mire", "Flooded Strand", "Marsh Flats", "Misty Rainforest",
            "Polluted Delta", "Scalding Tarn", "Verdant Catacombs", "Windswept Heath", "Wooded Foothills")),
        ACT_2("Act 2", 3, Set.of("Sol Ring")),
        ACT_3("Act 3", 4, Set.of());

        private final String displayName;
        private final int maxBracket;
        private final Set<String> excludedCards;

        ActConfiguration(String displayName, int maxBracket, Set<String> excludedCards) {
            this.displayName = displayName;
            this.maxBracket = maxBracket;
            this.excludedCards = excludedCards;
        }

        public String getDisplayName() {
            return displayName;
        }

        @Override
        public String toString() {
            return displayName;
        }
    }

    public record GeneratedDeck(Deck deck, String planeName) {
    }

    public static Path generateAndSave(List<PaperCard> commanders, ActConfiguration act) throws IOException {
        GeneratedDeck generated = generate(commanders, act);
        if (generated == null) {
            throw new IllegalStateException("Could not fill a Planebound deck in " + act.getDisplayName() + " for "
                + commanders.get(0).getName() + ".");
        }
        return save(generated.deck(), generated.planeName());
    }

    public static GeneratedDeck generate(List<PaperCard> commanders, ActConfiguration act) {
        return generateWithPlane(commanders, act, false, Set.of());
    }

    /** Tries different command zones from the eligible commander pool. */
    public static GeneratedDeck generateRandom(List<PaperCard> commanderPool, ActConfiguration act, boolean randomPlane,
            Set<String> excludedPlaneNames) {
        int maxBracket = act.maxBracket;
        int attempts = 0;
        List<PaperCard> candidates = new ArrayList<>(commanderPool);
        Collections.shuffle(candidates, MyRandom.getRandom());
        for (PaperCard commander : candidates) {
            List<PaperCard> solo = List.of(commander);
            if (!isWithinBracket(solo, maxBracket)) {
                continue;
            }
            List<PaperCard> partners = RogueCustomDeckGenerator.getEligiblePartnerCommanders(commander).stream()
                .filter(partner -> isWithinBracket(List.of(commander, partner), maxBracket))
                .collect(Collectors.toList());
            PaperCard partner = Aggregates.random(partners);
            List<PaperCard> commanders = partner == null ? solo : List.of(commander, partner);
            GeneratedDeck generated = generateWithPlane(commanders, act, randomPlane, excludedPlaneNames);
            if (generated != null) {
                return generated;
            }
            if (++attempts == 8) {
                break;
            }
        }
        Logger.warn("Could not generate a random {} Planebound deck after {} attempts", act.getDisplayName(), attempts);
        return null;
    }

    private static boolean isWithinBracket(List<PaperCard> commanders, int maxBracket) {
        Set<String> names = new HashSet<>();
        for (PaperCard commander : commanders) {
            names.addAll(CommanderBracketCalculator.getCardNames(commander));
        }
        return CommanderBracketCalculator.calculate(names).getBracket() <= maxBracket;
    }

    private static GeneratedDeck generateWithPlane(List<PaperCard> commanders, ActConfiguration act, boolean randomPlane,
            Set<String> excludedPlaneNames) {
        Deck deck = generateDeck(commanders, act);
        return deck == null ? null : new GeneratedDeck(deck,
            randomPlane ? RogueConfig.getRandomPlaneName(excludedPlaneNames)
                : selectPlane(commanders, RogueConfig.getEligiblePlanes(excludedPlaneNames)));
    }

    private static Deck generateDeck(List<PaperCard> commanders, ActConfiguration act) {
        int maxBracket = act.maxBracket;
        PaperCard commander = commanders.get(0);
        CommanderInfo commanderInfo = RogueCustomDeckGenerator.getCommanderInfo(commanders);
        Set<String> deckNames = new HashSet<>(commanderInfo.bracketNames());
        ColorSet colors = commanderInfo.colorIdentity();
        Predicate<PaperCard> eligible = card -> commanderInfo.isEligibleCard(card)
            && !act.excludedCards.contains(card.getName())
            && !CardAiHints.isRemovedFromAiDecks(card.getRules());
        List<PaperCard> candidates = new ArrayList<>(
            RogueConfig.getRandomCardsForEdition(eligible, commander.getEdition()));
        Collections.shuffle(candidates, MyRandom.getRandom());

        Map<String, PaperCard> byName = RogueCustomDeckGenerator.indexByName(candidates);
        List<Map.Entry<PaperCard, Integer>> synergy = RogueCustomDeckGenerator.getCommanderSynergy(
            commanders, RogueCustomDeckGenerator.getSynergyMatrix());
        List<PaperCard> synergyCards = RogueCustomDeckGenerator.getWeightedSynergyCards(synergy, byName);
        CommanderDeckCandidates generated = RogueCustomDeckGenerator.prepareCommanderDeckCandidates(
            commanders, synergy, byName, byName, maxBracket);
        if (generated == null) {
            return null;
        }
        List<PaperCard> generatedSpells = new ArrayList<>(generated.generatedSpells().values());
        Collections.shuffle(generatedSpells, MyRandom.getRandom());
        List<PaperCard> ordered = Stream.of(generatedSpells.stream(), synergyCards.stream(),
            candidates.stream().filter(card -> generated.themeMatches().needs().contains(card.getName())),
            candidates.stream().filter(card -> generated.themeMatches().hints().contains(card.getName())),
            candidates.stream()).flatMap(cards -> cards).distinct().collect(Collectors.toList());

        int landCount = 18;
        int spellCount = 43 - commanders.size() - landCount;
        int targetCreatures = generated.targetCreatures(spellCount, -1);
        int maxFallbackManaValue = 6;
        List<PaperCard> spellCandidates = ordered.stream().filter(card -> !card.getRules().getType().isLand())
            .collect(Collectors.toCollection(ArrayList::new));
        List<PaperCard> expensiveSpells = spellCandidates.stream()
            .filter(card -> card.getRules().getManaCost().getCMC() > maxFallbackManaValue)
            .collect(Collectors.toList());
        Set<String> thematicFinishers = synergy.stream().filter(entry -> entry.getValue() > 0)
            .map(entry -> entry.getKey().getName()).collect(Collectors.toSet());
        for (PaperCard card : commanders) {
            matchingThemeCards(card.getRules().getAiHints(), expensiveSpells)
                .map(PaperCard::getName).forEach(thematicFinishers::add);
        }
        spellCandidates.removeIf(card -> card.getRules().getManaCost().getCMC() > maxFallbackManaValue
            && !thematicFinishers.contains(card.getName()));

        List<PaperCard> spells = new ArrayList<>();
        // Index 1 covers mana values 0-1, and index 5 covers 5 and above.
        int[] remainingCurveSlots = {0, 4, 7, 7, 4, 2};
        for (PaperCard card : RogueCustomDeckGenerator.getHighCurveSynergyCards(synergy,
                generated.generatedSpells(), Integer.MAX_VALUE)) {
            if (thematicFinishers.contains(card.getName())) {
                addSpells(spells, List.of(card), deckNames, spellCount, targetCreatures, maxBracket,
                    remainingCurveSlots, false);
            }
            if (spells.size() == 4) {
                break;
            }
        }
        addSpells(spells, spellCandidates, deckNames, spellCount, targetCreatures, maxBracket,
            remainingCurveSlots, false);
        if (spells.size() < spellCount) {
            addSpells(spells, spellCandidates, deckNames, spellCount, -1, maxBracket, remainingCurveSlots, false);
        }
        if (spells.size() < spellCount) {
            remainingCurveSlots[2] += remainingCurveSlots[3] + remainingCurveSlots[4];
            addSpells(spells, spellCandidates, deckNames, spellCount, -1, maxBracket, remainingCurveSlots, true);
        }

        int nonbasicLimit = switch (colors.countColors()) {
            case 1 -> 2;
            case 2 -> 8;
            case 3 -> 12;
            case 4 -> 10;
            case 5 -> 9;
            default -> 6;
        };
        Comparator<PaperCard> fixing = Comparator.comparingInt((PaperCard card) ->
            RogueCustomDeckGenerator.fixingColors(card, colors)).reversed();
        List<PaperCard> generatedLands = new ArrayList<>(generated.generatedLands().values());
        Collections.shuffle(generatedLands, MyRandom.getRandom());
        generatedLands.sort(fixing);
        List<PaperCard> fallbackLands = ordered.stream()
            .filter(card -> card.getRules().getType().isLand() && !card.getRules().getType().isBasicLand())
            .sorted(fixing)
            .collect(Collectors.toList());
        List<PaperCard> nonbasicCandidates = Stream.concat(generatedLands.stream(), fallbackLands.stream())
            .distinct().collect(Collectors.toList());
        List<PaperCard> lands = new ArrayList<>();
        for (PaperCard card : nonbasicCandidates) {
            if (lands.size() == nonbasicLimit) {
                break;
            }
            addWithinBracket(lands, card, deckNames, maxBracket);
        }
        if (spells.size() != spellCount || RogueCustomDeckGenerator.skipBasicLands(lands, colors,
                RogueConfig.getBasicLandEdition(null, commander), landCount)) {
            return null;
        }

        Deck deck = new Deck(commander.getName());
        deck.getOrCreate(DeckSection.Commander).addAllFlat(commanders);
        deck.getMain().addAllFlat(spells);
        deck.getMain().addAllFlat(lands);
        return deck;
    }

    private static void addSpells(List<PaperCard> spells, List<PaperCard> candidates,
            Set<String> deckNames, int spellCount, int targetCreatures, int maxBracket,
            int[] remainingCurveSlots, boolean shareMiddleSlots) {
        long creatures = spells.stream().filter(card -> card.getRules().getType().isCreature()).count();
        for (PaperCard card : candidates) {
            if (spells.size() == spellCount) {
                return;
            }
            int manaGroup = getManaGroup(card, shareMiddleSlots);
            if (remainingCurveSlots[manaGroup] == 0) {
                continue;
            }
            boolean creature = card.getRules().getType().isCreature();
            if (targetCreatures >= 0 && (creature ? creatures >= targetCreatures
                    : spells.size() - creatures >= spellCount - targetCreatures)) {
                continue;
            }
            if (addWithinBracket(spells, card, deckNames, maxBracket)) {
                remainingCurveSlots[manaGroup]--;
                if (creature) {
                    creatures++;
                }
            }
        }
    }

    private static int getManaGroup(PaperCard card, boolean shareMiddleSlots) {
        int manaGroup = Math.max(1, Math.min(5, card.getRules().getManaCost().getCMC()));
        return shareMiddleSlots && manaGroup >= 2 && manaGroup <= 4 ? 2 : manaGroup;
    }

    private static boolean addWithinBracket(List<PaperCard> cards, PaperCard card, Set<String> deckNames,
            int maxBracket) {
        if (cards.contains(card)) {
            return false;
        }
        Set<String> nextNames = new HashSet<>(deckNames);
        nextNames.addAll(CommanderBracketCalculator.getCardNames(card));
        if (CommanderBracketCalculator.calculate(nextNames).getBracket() > maxBracket) {
            return false;
        }
        deckNames.addAll(nextNames);
        cards.add(card);
        return true;
    }

    private static Stream<PaperCard> matchingThemeCards(CardAiHints hints, Iterable<PaperCard> cards) {
        return Stream.concat(matchingCards(hints.getDeckNeeds(), cards, false),
            matchingCards(hints.getDeckHints(), cards, false));
    }

    private static String selectPlane(List<PaperCard> commanders, List<PaperCard> planes) {
        ColorSet commanderColors = RogueCustomDeckGenerator.getCommanderInfo(commanders).colorIdentity();
        planes = planes.stream().filter(plane -> {
            String oracleText = plane.getRules().getOracleText();
            if (oracleText == null) {
                return true;
            }
            List<String> words = Arrays.asList(oracleText.replace("\\n", " ")
                .toLowerCase(Locale.ROOT).split("\\P{L}+"));
            int mentionedColors = 0;
            for (String color : MagicColor.Constant.ONLY_COLORS) {
                if (words.contains(color)) {
                    mentionedColors |= MagicColor.fromName(color);
                }
            }
            return mentionedColors == 0 || commanderColors.hasAnyColor(mentionedColors);
        }).collect(Collectors.toList());
        if (planes.isEmpty()) {
            return null;
        }
        PaperCard matchedPlane = matchPlaneByDeckTags(commanders, planes);
        if (matchedPlane == null) {
            matchedPlane = matchPlaneByRulesText(commanders, planes);
        }
        if (matchedPlane != null) {
            return matchedPlane.getName();
        }

        List<PaperCard> untaggedPlanes = planes.stream().filter(plane -> {
            CardAiHints hints = plane.getRules().getAiHints();
            return Stream.of(hints.getDeckNeeds(), hints.getDeckHints())
                .noneMatch(hint -> hint != null && hint.isValid());
        }).collect(Collectors.toList());
        return Aggregates.random(untaggedPlanes.isEmpty() ? planes : untaggedPlanes).getName();
    }

    private static PaperCard matchPlaneByDeckTags(List<PaperCard> commanders, List<PaperCard> planes) {
        List<PaperCard> sortedPlanes = planes.stream()
            .sorted(Comparator.comparing(PaperCard::getName, String.CASE_INSENSITIVE_ORDER))
            .collect(Collectors.toList());
        PaperCard oneWayMatch = null;
        for (PaperCard plane : sortedPlanes) {
            List<PaperCard> singlePlane = List.of(plane);
            CardAiHints planeHints = plane.getRules().getAiHints();
            for (PaperCard commander : commanders) {
                boolean commanderMatch = matchingThemeCards(commander.getRules().getAiHints(), singlePlane)
                    .findAny().isPresent();
                boolean planeMatch = matchesCommander(planeHints, List.of(commander), commanderMatch);
                if (commanderMatch && planeMatch) {
                    return plane;
                }
                if (oneWayMatch == null && (commanderMatch || planeMatch)) {
                    oneWayMatch = plane;
                }
            }
        }
        return oneWayMatch;
    }

    private static boolean matchesCommander(CardAiHints planeHints, List<PaperCard> commander, boolean commanderMatch) {
        if (matchingCards(planeHints.getDeckNeeds(), commander, false).findAny().isPresent()) {
            return true;
        }
        DeckHints hints = planeHints.getDeckHints();
        if (hints == null || !hints.isValid()) {
            return false;
        }
        // A broad type hint such as Legendary can reinforce the commander's tags.
        return hints.filterByType(commander).entrySet().stream()
            .filter(entry -> entry.getKey() != DeckHints.Type.COLOR)
            .filter(entry -> commanderMatch || entry.getKey() != DeckHints.Type.TYPE)
            .anyMatch(entry -> entry.getValue().iterator().hasNext());
    }

    private static PaperCard matchPlaneByRulesText(List<PaperCard> commanders, List<PaperCard> availablePlanes) {
        // Count words across the full eligible pool, including Planes already assigned on the path.
        Map<String, List<String>> wordsByPlane = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (PaperCard plane : RogueConfig.getEligiblePlanes(Set.of())) {
            wordsByPlane.computeIfAbsent(plane.getName(), name -> getRulesWords(plane));
        }
        Multiset<String> wordOccurrences = HashMultiset.create();
        wordsByPlane.values().forEach(words -> wordOccurrences.addAll(new HashSet<>(words)));
        int maxWordOccurrences = wordsByPlane.size() / 4;

        Set<List<String>> commanderPhrases = new HashSet<>();
        for (PaperCard commander : commanders) {
            List<String> words = getRulesWords(commander);
            for (int i = 1; i < words.size(); i++) {
                List<String> phrase = words.subList(i - 1, i + 1);
                if (phrase.stream().allMatch(word -> word.length() >= 3
                        && wordOccurrences.count(word) <= maxWordOccurrences)) {
                    commanderPhrases.add(phrase);
                }
            }
        }
        List<PaperCard> matches = availablePlanes.stream().filter(plane -> {
            List<String> words = wordsByPlane.getOrDefault(plane.getName(), List.of());
            return commanderPhrases.stream().anyMatch(phrase -> Collections.indexOfSubList(words, phrase) >= 0);
        }).collect(Collectors.toList());
        return Aggregates.random(matches);
    }

    private static List<String> getRulesWords(PaperCard card) {
        String oracleText = card.getRules().getOracleText();
        if (oracleText == null || oracleText.isBlank()) {
            return List.of();
        }
        // A short separator keeps word pairs within clauses and away from removed names and reminder text.
        String text = oracleText.toLowerCase(Locale.ROOT).replace(card.getName().toLowerCase(Locale.ROOT), " | ")
            .replace("\\n", "\n").replaceAll("\\([^)]*\\)|[.,;:!?\\r\\n]+", " | ");
        return Arrays.stream(text.split("[^\\p{L}\\p{N}+/|-]+"))
            .map(word -> word.length() > 3 && word.endsWith("s") && !word.endsWith("ss")
                ? word.substring(0, word.length() - 1) : word)
            .collect(Collectors.toList());
    }

    private static Path save(Deck deck, String planeName) throws IOException {
        Path directory = Paths.get(ForgeConstants.RES_DIR, "rogue", "planebounds");
        String slug = deck.getName().toLowerCase(Locale.ROOT)
            .replaceAll("[^a-z0-9]+", "_").replaceAll("^_|_$", "");
        String fileName = slug.isEmpty() ? "planebound" : slug;
        String separator = System.lineSeparator();
        List<String> lines = new ArrayList<>(List.of("[metadata]", "name=" + deck.getName(),
            "avatarIndex=" + RoguePlanebound.randomAvatarIndex(), "type=0", "minRow=0"));
        if (planeName != null) {
            lines.add("planeName=" + planeName);
        }
        lines.add("[Commander]");
        lines.add(deck.get(DeckSection.Commander).toCardList(separator));
        lines.add("[Main]");
        lines.add(deck.getMain().toCardList(separator));

        Path draft = Files.createTempFile(directory, "planebound_", ".tmp");
        try {
            Files.write(draft, lines);
            Path target = directory.resolve(fileName + ".dck");
            for (int suffix = 2; ; suffix++) {
                try {
                    return Files.move(draft, target);
                } catch (FileAlreadyExistsException e) {
                    target = directory.resolve(fileName + "_" + suffix + ".dck");
                }
            }
        } finally {
            Files.deleteIfExists(draft);
        }
    }
}
