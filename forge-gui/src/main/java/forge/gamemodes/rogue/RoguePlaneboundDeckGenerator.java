package forge.gamemodes.rogue;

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
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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
        return generateWithPlane(commanders, maxBracket, false);
    }

    /** Tries different command zones from the eligible commander pool. */
    public static GeneratedDeck generateRandom(List<PaperCard> commanderPool, boolean randomPlane) {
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
            GeneratedDeck generated = generateWithPlane(commanders, maxBracket, randomPlane);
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

    private static GeneratedDeck generateWithPlane(List<PaperCard> commanders, int maxBracket, boolean randomPlane) {
        Deck deck = generateDeck(commanders, maxBracket);
        return deck == null ? null : new GeneratedDeck(deck,
            randomPlane ? RogueConfig.getRandomPlaneName() : selectPlane(deck));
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

    private static Stream<PaperCard> matchingCards(DeckHints hint, List<PaperCard> cards, boolean includeColor) {
        if (hint == null || !hint.isValid()) {
            return Stream.empty();
        }
        return hint.filterByType(cards).entrySet().stream()
            .filter(entry -> includeColor || entry.getKey() != DeckHints.Type.COLOR)
            .flatMap(entry -> StreamSupport.stream(entry.getValue().spliterator(), false));
    }

    private record PlaneMatch(PaperCard plane, boolean commanderMatch, long matchedSpells) {
    }

    private static String selectPlane(Deck deck) {
        List<PaperCard> planes = RogueConfig.getEligiblePlanes();
        if (planes.isEmpty()) {
            return null;
        }
        List<PaperCard> spells = deck.getMain().toFlatList().stream()
            .filter(card -> !card.getRules().getType().isLand()).toList();
        Set<String> directMatches = new HashSet<>();
        for (PaperCard commander : deck.getCommanders()) {
            CardAiHints hints = commander.getRules().getAiHints();
            Stream.concat(matchingCards(hints.getDeckNeeds(), planes, false),
                matchingCards(hints.getDeckHints(), planes, false))
                .map(PaperCard::getName).forEach(directMatches::add);
        }
        return planes.stream().map(plane -> {
            CardAiHints hints = plane.getRules().getAiHints();
            long matches = Stream.concat(matchingCards(hints.getDeckNeeds(), spells, true),
                matchingCards(hints.getDeckHints(), spells, true)).map(PaperCard::getName).distinct().count();
            return new PlaneMatch(plane, directMatches.contains(plane.getName()), matches);
        }).filter(match -> match.commanderMatch() || match.matchedSpells() >= 3)
            .min(Comparator.comparing(PlaneMatch::commanderMatch).reversed()
                .thenComparing(Comparator.comparingLong(PlaneMatch::matchedSpells).reversed())
                .thenComparing(match -> match.plane().getName(), String.CASE_INSENSITIVE_ORDER))
            .map(match -> match.plane().getName()).orElseGet(() -> Aggregates.random(planes).getName());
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
