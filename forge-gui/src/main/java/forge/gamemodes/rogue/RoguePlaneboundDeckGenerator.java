package forge.gamemodes.rogue;

import com.google.common.collect.HashMultiset;
import com.google.common.collect.Multiset;
import forge.card.CardAiHints;
import forge.card.ColorSet;
import forge.card.DeckHints;
import forge.card.ICardFace;
import forge.deck.CommanderBracketCalculator;
import forge.deck.Deck;
import forge.deck.DeckFormat;
import forge.deck.DeckSection;
import forge.item.PaperCard;
import forge.localinstance.properties.ForgeConstants;
import forge.util.Aggregates;
import forge.util.FileSection;
import forge.util.MyRandom;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.tinylog.Logger;

/** Generates opponent decks in Rogue Commander's Planebound format. */
public final class RoguePlaneboundDeckGenerator {
    private static final Set<String> EXCLUDED_CARDS = Set.of(
        "Sol Ring", "Arcane Signet", "Path to Exile", "Swords to Plowshares",
        "Blood Crypt", "Breeding Pool", "Godless Shrine", "Hallowed Fountain", "Overgrown Tomb",
        "Sacred Foundry", "Steam Vents", "Stomping Ground", "Temple Garden", "Watery Grave",
        "Arid Mesa", "Bloodstained Mire", "Flooded Strand", "Marsh Flats", "Misty Rainforest",
        "Polluted Delta", "Scalding Tarn", "Verdant Catacombs", "Windswept Heath", "Wooded Foothills");

    private RoguePlaneboundDeckGenerator() {
    }

    public record GeneratedDeck(Deck deck, String planeName) {
    }

    public static Path generateAndSave(List<PaperCard> commanders) throws IOException {
        GeneratedDeck generated = generate(commanders, 1);
        if (generated == null) {
            throw new IllegalStateException("Could not fill a Bracket 1 Planebound deck for "
                + commanders.get(0).getName() + ".");
        }
        return save(generated.deck(), generated.planeName());
    }

    public static GeneratedDeck generate(List<PaperCard> commanders, int maxBracket) {
        return generateWithPlane(commanders, maxBracket, false, Set.of());
    }

    /** Tries different command zones from the eligible commander pool. */
    public static GeneratedDeck generateRandom(List<PaperCard> commanderPool, boolean randomPlane,
            Set<String> excludedPlaneNames) {
        int maxBracket = 3;
        int attempts = 0;
        List<PaperCard> candidates = new ArrayList<>(commanderPool);
        Collections.shuffle(candidates, MyRandom.getRandom());
        for (PaperCard commander : candidates) {
            List<PaperCard> solo = List.of(commander);
            if (!isWithinBracket(solo, maxBracket)) {
                continue;
            }
            List<PaperCard> partners = RogueCustomDeckGenerator.getEligiblePartnerCommanders(commander).stream()
                .filter(partner -> isWithinBracket(List.of(commander, partner), maxBracket)).toList();
            PaperCard partner = Aggregates.random(partners);
            List<PaperCard> commanders = partner == null ? solo : List.of(commander, partner);
            GeneratedDeck generated = generateWithPlane(commanders, maxBracket, randomPlane, excludedPlaneNames);
            if (generated != null) {
                return generated;
            }
            if (++attempts == 8) {
                break;
            }
        }
        Logger.warn("Could not generate a random Bracket {} Planebound deck after {} attempts", maxBracket, attempts);
        return null;
    }

    private static boolean isWithinBracket(List<PaperCard> commanders, int maxBracket) {
        Set<String> names = new HashSet<>();
        for (PaperCard commander : commanders) {
            names.addAll(CommanderBracketCalculator.getCardNames(commander));
        }
        return CommanderBracketCalculator.calculate(names).getBracket() <= maxBracket;
    }

    private static GeneratedDeck generateWithPlane(List<PaperCard> commanders, int maxBracket, boolean randomPlane,
            Set<String> excludedPlaneNames) {
        Deck deck = generateDeck(commanders, maxBracket);
        return deck == null ? null : new GeneratedDeck(deck,
            randomPlane ? RogueConfig.getRandomPlaneName(excludedPlaneNames)
                : selectPlane(commanders, RogueConfig.getEligiblePlanes(excludedPlaneNames)));
    }

    private static Deck generateDeck(List<PaperCard> commanders, int maxBracket) {
        PaperCard commander = commanders.get(0);
        int colorMask = 0;
        Set<String> commanderNames = new HashSet<>();
        Set<String> deckNames = new HashSet<>();
        for (PaperCard card : commanders) {
            colorMask |= card.getRules().getColorIdentity().getColor();
            commanderNames.add(card.getName());
            deckNames.addAll(CommanderBracketCalculator.getCardNames(card));
        }
        ColorSet colors = ColorSet.fromMask(colorMask);
        Predicate<PaperCard> eligible = card -> DeckFormat.Commander.isLegalCard(card)
            && card.getRules().getColorIdentity().hasNoColorsExcept(colors)
            && !commanderNames.contains(card.getName())
            && !EXCLUDED_CARDS.contains(card.getName())
            && !CardAiHints.isRemovedFromAiDecks(card.getRules());
        List<PaperCard> candidates = RogueCustomDeckGenerator.getStartingPrints(
            RogueConfig.getRandomCardsForEdition(eligible, commander.getEdition()),
            eligible, commander.getEdition());
        candidates.removeIf(RoguePlaneboundDeckGenerator::isOneManaRemoval);
        Collections.shuffle(candidates, MyRandom.getRandom());
        candidates.sort(Comparator.comparingInt(card -> card.getRules().getManaCost().getCMC()));

        Map<String, PaperCard> byName = RogueCustomDeckGenerator.indexByName(candidates);
        List<Map.Entry<PaperCard, Integer>> synergy = RogueCustomDeckGenerator.getCommanderSynergy(
            commanders, RogueCustomDeckGenerator.getSynergyMatrix());
        List<PaperCard> synergyCards = RogueCustomDeckGenerator.getWeightedSynergyCards(synergy, byName);
        Set<PaperCard> needs = new HashSet<>();
        Set<PaperCard> hints = new HashSet<>();
        for (PaperCard card : commanders) {
            CardAiHints aiHints = card.getRules().getAiHints();
            matchingCards(aiHints.getDeckNeeds(), candidates, true).forEach(needs::add);
            matchingCards(aiHints.getDeckHints(), candidates, true).forEach(hints::add);
        }
        List<PaperCard> ordered = Stream.of(synergyCards.stream(),
            candidates.stream().filter(needs::contains), candidates.stream().filter(hints::contains),
            candidates.stream()).flatMap(cards -> cards).distinct().toList();

        int landCount = 18;
        int spellCount = 43 - commanders.size() - landCount;
        // Use the full-deck builder for the creature mix only. All selected cards come from ordered.
        Deck template = RogueCustomDeckGenerator.buildCommanderDeck(commanders, new ArrayList<>(ordered));
        List<PaperCard> templateSpells = template == null ? List.of() : template.getMain().toFlatList()
            .stream().filter(card -> !card.getRules().getType().isLand()).toList();
        long creatures = templateSpells.stream().filter(card -> card.getRules().getType().isCreature()).count();
        int targetCreatures = templateSpells.isEmpty() ? -1
            : (int) Math.round((double) spellCount * creatures / templateSpells.size());
        List<PaperCard> spellCandidates = ordered.stream().filter(card -> !card.getRules().getType().isLand())
            .filter(card -> card.getRules().getManaCost().getCMC() <= RogueCustomDeckGenerator.MAX_STARTING_CMC)
            .toList();
        List<PaperCard> spells = new ArrayList<>();
        addSpells(spells, spellCandidates, deckNames, spellCount, targetCreatures, maxBracket);
        if (spells.size() < spellCount) {
            addSpells(spells, spellCandidates, deckNames, spellCount, -1, maxBracket);
        }

        int nonbasicLimit = switch (colors.countColors()) {
            case 1 -> 2;
            case 2 -> 8;
            case 3 -> 12;
            case 4 -> 10;
            case 5 -> 9;
            default -> 6;
        };
        List<PaperCard> nonbasicCandidates = ordered.stream()
            .filter(card -> card.getRules().getType().isLand() && !card.getRules().getType().isBasicLand())
            .sorted(Comparator.comparingInt((PaperCard card) ->
                RogueCustomDeckGenerator.fixingColors(card, colors)).reversed())
            .toList();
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
            Set<String> deckNames, int spellCount, int targetCreatures, int maxBracket) {
        long creatures = spells.stream().filter(card -> card.getRules().getType().isCreature()).count();
        for (PaperCard card : candidates) {
            if (spells.size() == spellCount) {
                return;
            }
            boolean creature = card.getRules().getType().isCreature();
            if (targetCreatures >= 0 && (creature ? creatures >= targetCreatures
                    : spells.size() - creatures >= spellCount - targetCreatures)) {
                continue;
            }
            if (addWithinBracket(spells, card, deckNames, maxBracket) && creature) {
                creatures++;
            }
        }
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

    private static Stream<PaperCard> matchingCards(DeckHints hint, Iterable<PaperCard> cards, boolean includeColor) {
        if (hint == null || !hint.isValid()) {
            return Stream.empty();
        }
        return hint.filterByType(cards).entrySet().stream()
            .filter(entry -> includeColor || entry.getKey() != DeckHints.Type.COLOR)
            .flatMap(entry -> StreamSupport.stream(entry.getValue().spliterator(), false));
    }

    private static Stream<PaperCard> matchingThemeCards(CardAiHints hints, Iterable<PaperCard> cards) {
        return Stream.concat(matchingCards(hints.getDeckNeeds(), cards, false),
            matchingCards(hints.getDeckHints(), cards, false));
    }

    private static String selectPlane(List<PaperCard> commanders, List<PaperCard> planes) {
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
        }).toList();
        return Aggregates.random(untaggedPlanes.isEmpty() ? planes : untaggedPlanes).getName();
    }

    private static PaperCard matchPlaneByDeckTags(List<PaperCard> commanders, List<PaperCard> planes) {
        List<PaperCard> sortedPlanes = planes.stream()
            .sorted(Comparator.comparing(PaperCard::getName, String.CASE_INSENSITIVE_ORDER)).toList();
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
        }).toList();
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
            .toList();
    }

    private static boolean isOneManaRemoval(PaperCard card) {
        return card.getRules().getAllFaces().stream()
            .filter(face -> face.getManaCost().getCMC() == 1)
            .anyMatch(face -> {
                Map<String, String> variables = new HashMap<>();
                face.getVariables().forEach(entry -> variables.put(entry.getKey(), entry.getValue()));
                for (String ability : face.getAbilities()) {
                    if (removesPermanent(parseEffect(ability), variables, new HashSet<>())) {
                        return true;
                    }
                }
                for (String trigger : face.getTriggers()) {
                    FileSection params = parseEffect(trigger);
                    if ("ChangesZone".equals(params.get("Mode")) && "Battlefield".equals(params.get("Destination"))
                            && "Card.Self".equals(params.get("ValidCard"))
                            && removesPermanent(params, variables, new HashSet<>())) {
                        return true;
                    }
                }
                return false;
            });
    }

    private static FileSection parseEffect(String script) {
        return FileSection.parse(List.of(script.split("[|]")), FileSection.DOLLAR_SIGN_KV_SEPARATOR);
    }

    private static boolean removesPermanent(FileSection params, Map<String, String> variables,
            Set<String> visited) {
        String api = params.get("SP", params.get("AB", params.get("DB", "")));
        String targets = params.get("ValidTgts", params.get("ValidCards", ""));
        boolean canAffectOpponent = targets.isEmpty() ? !"Self".equals(params.get("Defined"))
            : Stream.of(targets.split(",")).anyMatch(target -> !target.contains(".YouCtrl") && !target.contains(".Self"));
        boolean removal = switch (api) {
            case "Destroy", "DestroyAll", "Fight", "GainControl" -> canAffectOpponent;
            case "ChangeZone", "ChangeZoneAll" -> canAffectOpponent
                && "Battlefield".equals(params.get("Origin"))
                && Set.of("Exile", "Graveyard", "Hand", "Library").contains(params.get("Destination", ""));
            case "Sacrifice", "SacrificeAll" -> canAffectOpponent && !"You".equals(params.get("Defined"));
            case "DealDamage", "DamageAll" -> canAffectOpponent && (targets.contains("Any")
                || targets.contains("Creature") || targets.contains("Planeswalker") || targets.contains("Permanent")
                || targets.contains("Battle"));
            case "Pump", "PumpAll" -> canAffectOpponent && params.get("NumDef", "").startsWith("-");
            case "PutCounter" -> canAffectOpponent && "M1M1".equals(params.get("CounterType"));
            default -> false;
        };
        if (removal) {
            return true;
        }
        for (String key : List.of("SubAbility", "Execute", "Choices")) {
            for (String name : params.get(key, "").split(",")) {
                String variable = name.trim();
                String effect = variables.get(variable);
                if (effect != null && visited.add(variable)
                        && removesPermanent(parseEffect(effect), variables, visited)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Path save(Deck deck, String planeName) throws IOException {
        Path directory = Path.of(ForgeConstants.RES_DIR, "rogue", "planebounds");
        String slug = deck.getName().toLowerCase(Locale.ROOT)
            .replaceAll("[^a-z0-9]+", "_").replaceAll("^_|_$", "");
        String fileName = slug.isEmpty() ? "planebound" : slug;
        String separator = System.lineSeparator();
        List<String> lines = new ArrayList<>(List.of("[metadata]", "name=" + deck.getName(),
            "avatarIndex=" + RoguePlanebound.DEFAULT_AVATAR_INDEX, "type=0", "minRow=0"));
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
