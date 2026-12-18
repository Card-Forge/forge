package forge.gamemodes.rogue;

import static forge.gamemodes.rogue.RogueCustomDeckGenerator.findChosenCommanders;
import static forge.gamemodes.rogue.RogueCustomDeckGenerator.fixingColors;
import static forge.gamemodes.rogue.RogueCustomDeckGenerator.getCommanderInfo;
import static forge.gamemodes.rogue.RogueCustomDeckGenerator.getCommanderSynergy;
import static forge.gamemodes.rogue.RogueCustomDeckGenerator.getEligibleCommanders;
import static forge.gamemodes.rogue.RogueCustomDeckGenerator.getEligiblePartnerCommanders;
import static forge.gamemodes.rogue.RogueCustomDeckGenerator.getHighCurveSynergyCards;
import static forge.gamemodes.rogue.RogueCustomDeckGenerator.getSynergyCards;
import static forge.gamemodes.rogue.RogueCustomDeckGenerator.getSynergyMatrix;
import static forge.gamemodes.rogue.RogueCustomDeckGenerator.indexByName;
import static forge.gamemodes.rogue.RogueCustomDeckGenerator.prepareCommanderDeckCandidates;
import static forge.gamemodes.rogue.RogueCustomDeckGenerator.skipBasicLands;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import forge.card.CardRarity;
import forge.card.ColorSet;
import forge.deck.CardPool;
import forge.deck.CommanderBracketCalculator;
import forge.deck.Deck;
import forge.deck.DeckFormat;
import forge.deck.DeckSection;
import forge.gamemodes.rogue.RogueCustomDeckGenerator.CommanderDeckCandidates;
import forge.gamemodes.rogue.RogueCustomDeckGenerator.CommanderInfo;
import forge.gamemodes.rogue.RogueCustomDeckGenerator.ThemeMatches;
import forge.item.PaperCard;
import forge.localinstance.properties.ForgeConstants;
import forge.util.MyRandom;
import org.tinylog.Logger;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.function.Predicate;

/** Builds and saves Rogue Commander starting decks and reward pools. */
public final class RogueCommanderDeckGenerator {
    private static final int MAX_GENERATION_ATTEMPTS = 8;
    private static final int STARTING_SPELL_COUNT = 19;
    private static final int STARTING_LAND_COUNT = 14;
    private static final int STARTING_THEME_TARGET = 5;
    static final int MAX_STARTING_CMC = 6;
    private static final int MAX_STARTING_SUPPORT_BRACKET = 2;
    private static final int REWARD_POOL_SIZE = 180;
    private static final int MIN_REWARD_CREATURE_PERCENT = 30;
    private static final int MAX_REWARD_CREATURE_PERCENT = 55;

    private RogueCommanderDeckGenerator() {
    }

    public static RogueDeck generate() {
        List<PaperCard> commanders = getEligibleCommanders();
        if (commanders.isEmpty()) {
            return null;
        }
        Collections.shuffle(commanders, MyRandom.getRandom());
        PaperCard commander = commanders.get(0);
        List<PaperCard> partners = getEligiblePartnerCommanders(commander);
        List<PaperCard> selectedCommanders = partners.isEmpty() ? ImmutableList.of(commander)
            : ImmutableList.of(commander, partners.get(MyRandom.getRandom().nextInt(partners.size())));

        Map<String, List<Map.Entry<PaperCard, Integer>>> matrix = getSynergyMatrix();
        for (int i = 0; i < MAX_GENERATION_ATTEMPTS; i++) {
            RogueDeck deck = tryGenerate(selectedCommanders, matrix, true);
            if (deck != null) {
                return deck;
            }
        }
        return null;
    }

    public static RogueDeck generateForChosenCommander(List<PaperCard> chosenCommanders) {
        List<PaperCard> commanders = findChosenCommanders(chosenCommanders);
        if (commanders.isEmpty()) {
            return null;
        }

        Map<String, List<Map.Entry<PaperCard, Integer>>> matrix = getSynergyMatrix();
        for (int i = 0; i < MAX_GENERATION_ATTEMPTS; i++) {
            RogueDeck deck = tryGenerate(commanders, matrix, false);
            if (deck != null) {
                return deck;
            }
        }
        return null;
    }

    /** Save a generated Commander, its rewards, and experimental metadata without replacing existing content. */
    public static Path save(RogueDeck rogueDeck) throws IOException {
        Path directory = Paths.get(ForgeConstants.RES_DIR, "rogue", "commanders");
        String name = rogueDeck.getCommanderCardName();
        String slug = name.toLowerCase(Locale.ROOT)
            .replaceAll("[^a-z0-9]+", "_").replaceAll("^_|_$", "");
        String fileName = slug.isEmpty() ? "commander" : slug;
        CardPool rewards = new CardPool();
        rewards.addAllFlat(rogueDeck.getRewardPoolCards());
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("_rewards.dck", serializeDeck(name + " Rewards", null, rewards));
        files.put(".meta", serializeMetadata(rogueDeck));
        files.put(".dck", serializeDeck(name, rogueDeck.getStartDeck().get(DeckSection.Commander),
            rogueDeck.getStartDeck().getMain()));

        for (int suffix = 1; ; suffix++) {
            String stem = suffix == 1 ? fileName : fileName + "_" + suffix;
            try {
                saveFiles(directory, stem, files);
                return directory.resolve(stem + ".dck");
            } catch (FileAlreadyExistsException e) {
                if (e.getSuppressed().length > 0) {
                    throw e;
                }
                // Try the next numeric suffix, as with generated Planebounds.
            }
        }
    }

    private static byte[] serializeDeck(String name, CardPool commanders, CardPool main) {
        String separator = System.lineSeparator();
        List<String> lines = new ArrayList<>(List.of("[metadata]", "Name=" + name));
        if (commanders != null) {
            lines.add("[Commander]");
            lines.add(commanders.toCardList(separator));
        }
        lines.add("[Main]");
        lines.add(main.toCardList(separator));
        return (String.join(separator, lines) + separator).getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] serializeMetadata(RogueDeck rogueDeck) throws IOException {
        Properties meta = new Properties();
        meta.setProperty("name", rogueDeck.getCommanderCardName());
        meta.setProperty("description", "Custom Rogue Commander, created at " + LocalDate.now());
        meta.setProperty("theme", "???");
        meta.setProperty("experimental", "true");
        meta.setProperty("avatarIndex", Integer.toString(rogueDeck.getAvatarIndex()));
        meta.setProperty("sleeveIndex", Integer.toString(rogueDeck.getSleeveIndex()));
        meta.setProperty("landEdition", RogueConfig.getBasicLandEdition(
            rogueDeck.getLandEdition(), rogueDeck.getCommanderCard()));
        meta.setProperty("includeColorlessBasics", Boolean.toString(rogueDeck.shouldIncludeColorlessBasics()));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        meta.store(bytes, null);
        return bytes.toByteArray();
    }

    private static void saveFiles(Path directory, String stem, Map<String, byte[]> files) throws IOException {
        List<Path> created = new ArrayList<>();
        try {
            for (Map.Entry<String, byte[]> file : files.entrySet()) {
                Path target = directory.resolve(stem + file.getKey());
                try (OutputStream out = Files.newOutputStream(target,
                        StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                    created.add(target);
                    out.write(file.getValue());
                }
            }
        } catch (IOException | RuntimeException e) {
            for (Path file : created) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException cleanup) {
                    e.addSuppressed(cleanup);
                }
            }
            throw e;
        }
    }

    public static RogueDeck generateStartingDeck(RogueDeck selectedDeck) {
        return generateModifiedDeck(selectedDeck, true);
    }

    public static RogueDeck generateRewardPool(RogueDeck selectedDeck) {
        return generateModifiedDeck(selectedDeck, false);
    }

    private static RogueDeck generateModifiedDeck(RogueDeck selectedDeck,
            boolean replaceStartingDeck) {
        if (selectedDeck == null || selectedDeck.getStartDeck() == null
            || selectedDeck.getStartDeck().getCommanders().size() != 1) {
            return null;
        }
        PaperCard commander = selectedDeck.getStartDeck().getCommanders().get(0);
        List<Map.Entry<PaperCard, Integer>> synergy = getCommanderSynergy(ImmutableList.of(commander), getSynergyMatrix());
        for (int i = 0; i < MAX_GENERATION_ATTEMPTS; i++) {
            RogueDeck deck = tryGenerateModifiedDeck(selectedDeck, commander, synergy,
                replaceStartingDeck);
            if (deck != null) {
                return deck;
            }
        }
        return null;
    }

    private static RogueDeck tryGenerateModifiedDeck(RogueDeck selectedDeck, PaperCard commander,
            List<Map.Entry<PaperCard, Integer>> synergy, boolean replaceStartingDeck) {
        try {
            DeckGenerationContext context = prepareDeckGenerationContext(ImmutableList.of(commander), synergy);
            RogueDeck deck = selectedDeck.copy();
            if (replaceStartingDeck) {
                Deck start = buildStartingDeck(context, selectedDeck.getName(),
                    selectedDeck.getLandEdition());
                if (start == null) {
                    return null;
                }
                deck.setStartDeck(start);
            } else {
                CardPool rewards = buildRewardPool(context, deck.getStartDeck());
                if (rewards == null) {
                    return null;
                }
                deck.setRewardPool(rewards);
            }
            return deck;
        } catch (RuntimeException e) {
            Logger.warn(e, "Could not generate custom deck part for {}", commander.getName());
            return null;
        }
    }

    private static RogueDeck tryGenerate(List<PaperCard> commanders,
            Map<String, List<Map.Entry<PaperCard, Integer>>> matrix, boolean randomlyChosen) {
        List<Map.Entry<PaperCard, Integer>> synergy = getCommanderSynergy(commanders, matrix);
        try {
            return generateForCommander(commanders, synergy, randomlyChosen);
        } catch (RuntimeException e) {
            Logger.warn(e, "Could not generate Rogue deck for {}", commanders.get(0).getName());
            return null;
        }
    }

    private static RogueDeck generateForCommander(List<PaperCard> commanders,
            List<Map.Entry<PaperCard, Integer>> synergy, boolean randomlyChosen) {
        PaperCard commander = commanders.get(0);
        DeckGenerationContext context = prepareDeckGenerationContext(commanders, synergy);
        Deck start = buildStartingDeck(context,
            (randomlyChosen ? "Random " : "Chosen ") + commander.getName(), null);
        if (start == null) {
            return null;
        }
        CardPool rewardPool = buildRewardPool(context, start);
        if (rewardPool == null) {
            return null;
        }

        RogueDeck rogueDeck = new RogueDeck();
        rogueDeck.setName(start.getName());
        rogueDeck.setCommanderCardName(commander.getName());
        rogueDeck.setStartDeck(start);
        rogueDeck.setRewardPool(rewardPool);
        rogueDeck.setDescription(randomlyChosen ? "A random Commander and starting deck."
            : "A chosen Commander and generated starting deck.");
        rogueDeck.setThemeDescription("Generated from Commander synergy and color identity.");
        rogueDeck.setAvatarIndex(0);
        rogueDeck.setSleeveIndex(1);
        rogueDeck.setLandEdition("");
        rogueDeck.setIncludeColorlessBasics(context.commanderColors().isColorless());
        return rogueDeck;
    }

    private record DeckGenerationContext(List<PaperCard> commanders, ColorSet commanderColors,
            List<PaperCard> startingCards,
            Map<String, PaperCard> startingByName, List<PaperCard> eligibleCards,
            Map<String, PaperCard> eligibleByName, LinkedHashMap<String, PaperCard> generatedSpells,
            LinkedHashMap<String, PaperCard> generatedRewardCards,
            LinkedHashMap<String, PaperCard> generatedLands,
            List<Map.Entry<PaperCard, Integer>> rankedSynergy, int maxBracket,
            int targetStartingCreatures, ThemeMatches themeMatches) {}

    private enum RewardThemeCategory {
        MYTHICS, CREATURES, SPELLS;

        private boolean matches(PaperCard card) {
            if (card.getRules().getType().isLand()) {
                return false;
            }
            return switch (this) {
                case MYTHICS -> card.getRarity() == CardRarity.MythicRare;
                case CREATURES -> card.getRarity() != CardRarity.MythicRare
                    && card.getRules().getType().isCreature();
                case SPELLS -> card.getRarity() != CardRarity.MythicRare
                    && !card.getRules().getType().isCreature();
            };
        }
    }

    private static DeckGenerationContext prepareDeckGenerationContext(List<PaperCard> commanders,
            List<Map.Entry<PaperCard, Integer>> synergy) {
        CommanderInfo commanderInfo = getCommanderInfo(commanders);
        Predicate<PaperCard> eligible = commanderInfo::isEligibleCard;
        String preferredEdition = commanders.get(0).getEdition();
        List<PaperCard> eligibleCards = new ArrayList<>(
            RogueConfig.getRandomCardsForEdition(eligible, preferredEdition));
        List<PaperCard> startingCards = getStartingPrints(eligibleCards, eligible, preferredEdition);
        Set<String> excludedStartingCardNames = ImmutableSet.of("Sol Ring", "Arcane Signet");
        startingCards.removeIf(card -> excludedStartingCardNames.contains(card.getName()));
        Map<String, PaperCard> eligibleByName = indexByName(eligibleCards);
        Map<String, PaperCard> startingByName = indexByName(startingCards);
        int commanderBracket = CommanderBracketCalculator.calculate(commanderInfo.bracketNames()).getBracket();
        int maxBracket = Math.max(MAX_STARTING_SUPPORT_BRACKET, commanderBracket);
        List<Map.Entry<PaperCard, Integer>> rankedSynergy = new ArrayList<>(synergy);
        Collections.shuffle(rankedSynergy, MyRandom.getRandom());
        rankedSynergy.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        CommanderDeckCandidates candidates = prepareCommanderDeckCandidates(commanders, rankedSynergy,
            eligibleByName, startingByName, maxBracket);
        if (candidates == null) {
            throw new IllegalStateException("Could not generate a deck for the selected commanders");
        }

        return new DeckGenerationContext(ImmutableList.copyOf(commanders), commanderInfo.colorIdentity(),
            startingCards, startingByName, eligibleCards,
            eligibleByName, candidates.generatedSpells(), candidates.generatedRewardCards(), candidates.generatedLands(),
            rankedSynergy, maxBracket, candidates.targetCreatures(STARTING_SPELL_COUNT, 0), candidates.themeMatches());
    }

    static List<PaperCard> getStartingPrints(List<PaperCard> eligibleCards,
            Predicate<PaperCard> eligible, String preferredEdition) {
        List<PaperCard> startingCards = new ArrayList<>();
        for (PaperCard card : eligibleCards) {
            PaperCard startingCard = card.getRarity() == CardRarity.MythicRare
                ? RogueConfig.getNonMythicRandomPrint(card, eligible, preferredEdition) : card;
            if (startingCard != null) {
                startingCards.add(startingCard);
            }
        }
        return startingCards;
    }

    private static Deck buildStartingDeck(DeckGenerationContext context, String name,
            String landEdition) {
        List<PaperCard> spellCandidates = new ArrayList<>(context.generatedSpells().values());
        Collections.shuffle(spellCandidates, MyRandom.getRandom());
        spellCandidates.sort(Comparator.comparingInt(card -> card.getRules().getManaCost().getCMC()));
        List<PaperCard> synergyCandidates = getSynergyCards(context.rankedSynergy(), context.startingByName());
        Collections.shuffle(synergyCandidates, MyRandom.getRandom());
        List<PaperCard> broadCandidates = new ArrayList<>(context.startingCards());
        Collections.shuffle(broadCandidates, MyRandom.getRandom());
        // Prefer Forge's generated deck, then other synergy cards, then the legal pool.
        List<List<PaperCard>> sources = ImmutableList.of(spellCandidates, synergyCandidates, broadCandidates);
        List<PaperCard> nonbasicLands = new ArrayList<>(context.generatedLands().values());
        Collections.shuffle(nonbasicLands, MyRandom.getRandom());

        Deck start = selectStartingDeck(context, name, landEdition, sources, nonbasicLands, false);
        if (start == null || isStartingDeckInvalid(context, start)) {
            return null;
        }
        if (context.themeMatches().count(start.getMain().toFlatList()) >= STARTING_THEME_TARGET
            || context.themeMatches().count(context.startingCards()) == 0) {
            return start;
        }
        Deck retry = selectStartingDeck(context, name, landEdition, sources, nonbasicLands, true);
        if (retry != null && !isStartingDeckInvalid(context, retry)
            && context.themeMatches().count(retry.getMain().toFlatList()) >= STARTING_THEME_TARGET) {
            return retry;
        }
        return start;
    }

    private static Deck selectStartingDeck(DeckGenerationContext context, String name,
            String landEdition, List<List<PaperCard>> sources, List<PaperCard> nonbasicLands,
            boolean prioritizeTheme) {
        Set<String> supportingNames = new HashSet<>();
        Set<String> completeNames = new HashSet<>();
        for (PaperCard commander : context.commanders()) {
            completeNames.addAll(CommanderBracketCalculator.getCardNames(commander));
        }
        Map<String, PaperCard> spells = selectStartingSpells(context, supportingNames, completeNames,
            sources, prioritizeTheme);
        if (spells.size() != STARTING_SPELL_COUNT) {
            return null;
        }
        List<PaperCard> lands = selectStartingLands(context, supportingNames, completeNames,
            landEdition, nonbasicLands);
        if (lands.isEmpty()) {
            return null;
        }

        Deck start = new Deck(name);
        start.getOrCreate(DeckSection.Commander).addAllFlat(context.commanders());
        for (PaperCard card : spells.values()) {
            start.getMain().add(card);
        }
        for (PaperCard card : lands) {
            start.getMain().add(card);
        }
        return start;
    }

    private static Map<String, PaperCard> selectStartingSpells(DeckGenerationContext context,
            Set<String> supportingNames, Set<String> completeNames,
            List<List<PaperCard>> sources, boolean prioritizeTheme) {
        LinkedHashMap<String, PaperCard> spells = new LinkedHashMap<>();
        addHighCurveSynergySpells(spells, supportingNames, completeNames, context);

        if (prioritizeTheme) {
            int targetSize = spells.size()
                + Math.max(0, STARTING_THEME_TARGET - context.themeMatches().count(spells.values()));
            for (List<PaperCard> source : context.themeMatches().prioritize(sources)) {
                addSpells(spells, source, supportingNames, completeNames, context.maxBracket(),
                    context.targetStartingCreatures(), targetSize);
            }
        }
        for (List<PaperCard> source : sources) {
            addSpells(spells, source, supportingNames, completeNames, context.maxBracket(),
                context.targetStartingCreatures(), STARTING_SPELL_COUNT);
        }
        if (spells.size() < STARTING_SPELL_COUNT) {
            // Relax only the creature target if the preferred mix cannot fill every slot.
            for (List<PaperCard> source : sources) {
                addSpells(spells, source, supportingNames, completeNames, context.maxBracket(), -1,
                    STARTING_SPELL_COUNT);
            }
        }
        return spells;
    }

    private static void addHighCurveSynergySpells(Map<String, PaperCard> spells,
            Set<String> supportingNames, Set<String> completeNames, DeckGenerationContext context) {
        // Reserve a few signature cards before the remaining Forge cards are sorted by cost.
        for (PaperCard card : getHighCurveSynergyCards(context.rankedSynergy(), context.generatedSpells(),
                MAX_STARTING_CMC)) {
            if (isWithinStartingRatio(spells, card, context.targetStartingCreatures())) {
                addSupportingCard(spells, card, supportingNames, completeNames,
                    context.maxBracket());
                if (spells.size() == 4) {
                    break;
                }
            }
        }
    }

    private static List<PaperCard> selectStartingLands(DeckGenerationContext context,
            Set<String> supportingNames, Set<String> completeNames, String landEdition,
            List<PaperCard> nonbasicLands) {
        ColorSet commanderColors = context.commanderColors();
        nonbasicLands.sort(Comparator.comparingInt(
            (PaperCard card) -> fixingColors(card, commanderColors)).reversed());
        int nonbasicLimit = switch (commanderColors.countColors()) {
            case 3 -> 8;
            case 4 -> 10;
            case 5 -> 9;
            default -> 6;
        };
        List<PaperCard> lands = new ArrayList<>();
        for (PaperCard card : nonbasicLands) {
            if (canAddSupportingCard(card, supportingNames, completeNames, context.maxBracket())) {
                lands.add(card);
                supportingNames.addAll(CommanderBracketCalculator.getCardNames(card));
                completeNames.addAll(CommanderBracketCalculator.getCardNames(card));
            }
            if (lands.size() == nonbasicLimit) {
                break;
            }
        }
        if (skipBasicLands(lands, commanderColors,
            RogueConfig.getBasicLandEdition(landEdition, context.commanders().get(0)), STARTING_LAND_COUNT)) {
            return Collections.emptyList();
        }
        return lands;
    }

    private static CardPool buildRewardPool(DeckGenerationContext context, Deck start) {
        List<PaperCard> generatedCards = new ArrayList<>(context.generatedRewardCards().values());
        Collections.shuffle(generatedCards, MyRandom.getRandom());
        List<PaperCard> synergyCards = getSynergyCards(context.rankedSynergy(), context.eligibleByName());
        List<PaperCard> eligibleCards = new ArrayList<>(context.eligibleCards());
        Collections.shuffle(eligibleCards, MyRandom.getRandom());
        // The full synergy list remains available even if Forge's one generated deck omitted a card.
        List<List<PaperCard>> sources = ImmutableList.of(generatedCards, synergyCards, eligibleCards);
        Set<String> used = new HashSet<>();
        for (PaperCard card : start.getMain().toFlatList()) {
            used.add(card.getName());
        }
        Map<RewardThemeCategory, Integer> targets = new EnumMap<>(RewardThemeCategory.class);
        CardPool normal = selectRewardPool(context, sources, used, targets);
        if (isRewardPoolInvalid(normal)) {
            return null;
        }
        List<PaperCard> normalCards = normal.toFlatList();
        for (RewardThemeCategory category : RewardThemeCategory.values()) {
            int availableMatches = (int) context.eligibleCards().stream()
                .filter(card -> !used.contains(card.getName())
                    && category.matches(card) && context.themeMatches().matches(card))
                .map(PaperCard::getName).distinct().count();
            if (availableMatches > 0) {
                int count = (int) normalCards.stream().filter(category::matches).count();
                targets.put(category, Math.min((int) Math.ceil(count * 0.25), availableMatches));
            }
        }
        if (meetsRewardThemeTargets(normal, context.themeMatches(), targets)) {
            return normal;
        }
        CardPool retry = selectRewardPool(context, sources, used, targets);
        if (!isRewardPoolInvalid(retry)
            && meetsRewardThemeTargets(retry, context.themeMatches(), targets)) {
            return retry;
        }
        return normal;
    }

    private static boolean meetsRewardThemeTargets(CardPool rewardPool, ThemeMatches themeMatches,
            Map<RewardThemeCategory, Integer> targets) {
        List<PaperCard> cards = rewardPool.toFlatList();
        for (Map.Entry<RewardThemeCategory, Integer> target : targets.entrySet()) {
            long matches = cards.stream().filter(target.getKey()::matches).filter(themeMatches::matches).count();
            if (matches < target.getValue()) {
                return false;
            }
        }
        return true;
    }

    private static CardPool selectRewardPool(DeckGenerationContext context,
            List<List<PaperCard>> sources, Set<String> startingNames,
            Map<RewardThemeCategory, Integer> targets) {
        Set<String> used = new HashSet<>(startingNames);
        List<List<PaperCard>> themeSources = targets.isEmpty()
            ? ImmutableList.of() : context.themeMatches().prioritize(sources);
        CardPool rewardPool = new CardPool();
        // Reserve each required category from the same priority-ordered sources.
        addRewards(rewardPool, used, themeSources, targets.getOrDefault(RewardThemeCategory.MYTHICS, 0),
            RewardThemeCategory.MYTHICS::matches);
        addRewards(rewardPool, used, sources, 40,
            card -> card.getRarity() == CardRarity.MythicRare);
        int mythics = rewardPool.countAll();
        int nonMythics = REWARD_POOL_SIZE - mythics;
        int targetLands = (int) Math.round(nonMythics * 0.10);
        addRewards(rewardPool, used, sources, rewardPool.countAll() + targetLands,
            card -> card.getRarity() != CardRarity.MythicRare
                && card.getRules().getType().isLand());
        int lands = rewardPool.countAll() - mythics;
        int nonlandNonMythics = nonMythics - lands;
        int minCreatures = (int) Math.ceil(nonlandNonMythics * MIN_REWARD_CREATURE_PERCENT / 100.0);
        int maxCreatures = (int) Math.floor(nonlandNonMythics * MAX_REWARD_CREATURE_PERCENT / 100.0);
        int creatureTargetSize = rewardPool.countAll() + minCreatures;
        addRewards(rewardPool, used, themeSources, rewardPool.countAll()
            + targets.getOrDefault(RewardThemeCategory.CREATURES, 0),
            RewardThemeCategory.CREATURES::matches);
        addRewards(rewardPool, used, sources, creatureTargetSize, RewardThemeCategory.CREATURES::matches);
        addRewards(rewardPool, used, themeSources, rewardPool.countAll()
            + targets.getOrDefault(RewardThemeCategory.SPELLS, 0),
            RewardThemeCategory.SPELLS::matches);
        addRemainingNonlandRewards(rewardPool, used, sources, maxCreatures);
        return rewardPool;
    }

    private static void addRewards(CardPool rewardPool, Set<String> used,
            List<List<PaperCard>> sources, int targetSize, Predicate<PaperCard> filter) {
        int remaining = targetSize - rewardPool.countAll();
        for (List<PaperCard> source : sources) {
            for (PaperCard card : source) {
                if (remaining == 0) {
                    return;
                }
                if (filter.test(card) && addReward(rewardPool, used, card)) {
                    remaining--;
                }
            }
        }
    }

    private static void addRemainingNonlandRewards(CardPool rewardPool, Set<String> used,
            List<List<PaperCard>> sources, int maxCreatures) {
        int creatures = (int) rewardPool.toFlatList().stream()
            .filter(RewardThemeCategory.CREATURES::matches).count();
        int remaining = REWARD_POOL_SIZE - rewardPool.countAll();
        for (List<PaperCard> source : sources) {
            for (PaperCard card : source) {
                if (remaining == 0) {
                    return;
                }
                boolean creature = card.getRules().getType().isCreature();
                if (card.getRarity() == CardRarity.MythicRare
                    || card.getRules().getType().isLand()
                    || (creature && creatures >= maxCreatures)
                    || !addReward(rewardPool, used, card)) {
                    continue;
                }
                remaining--;
                if (creature) {
                    creatures++;
                }
            }
        }
    }

    private static boolean isStartingDeckInvalid(DeckGenerationContext context, Deck start) {
        Predicate<PaperCard> colorIdentity = card -> card.getRules().getColorIdentity()
            .hasNoColorsExcept(context.commanderColors());
        List<PaperCard> mainCards = start.getMain().toFlatList();
        Deck supportingDeck = new Deck("Supporting cards");
        for (PaperCard card : mainCards) {
            supportingDeck.getMain().add(card);
        }
        return start.getCommanders().size() != context.commanders().size()
            || !new HashSet<>(start.getCommanders()).containsAll(context.commanders())
            || start.getMain().countAll() != STARTING_SPELL_COUNT + STARTING_LAND_COUNT
            || mainCards.stream().filter(card -> card.getRules().getType().isLand()).count() != STARTING_LAND_COUNT
            || mainCards.stream().anyMatch(card -> !DeckFormat.Commander.isLegalCard(card)
                || !colorIdentity.test(card))
            || CommanderBracketCalculator.getBracket(supportingDeck) > MAX_STARTING_SUPPORT_BRACKET
            || CommanderBracketCalculator.getBracket(start) > context.maxBracket();
    }

    private static boolean isRewardPoolInvalid(CardPool rewardPool) {
        List<PaperCard> cards = rewardPool.toFlatList();
        int mythics = (int) cards.stream()
            .filter(card -> card.getRarity() == CardRarity.MythicRare).count();
        int nonMythics = cards.size() - mythics;
        int lands = (int) cards.stream()
            .filter(card -> card.getRarity() != CardRarity.MythicRare
                && card.getRules().getType().isLand()).count();
        int nonlandNonMythics = nonMythics - lands;
        int creatures = (int) cards.stream()
            .filter(RewardThemeCategory.CREATURES::matches).count();
        return cards.size() != REWARD_POOL_SIZE || mythics < 30 || mythics > 45
            || lands * 100 < nonMythics * 8 || lands * 100 > nonMythics * 12
            || creatures * 100 < nonlandNonMythics * MIN_REWARD_CREATURE_PERCENT
            || creatures * 100 > nonlandNonMythics * MAX_REWARD_CREATURE_PERCENT;
    }

    private static void addSpells(Map<String, PaperCard> spells, List<PaperCard> candidates,
            Set<String> supportingNames, Set<String> completeNames, int maxBracket,
            int targetCreatures, int targetSize) {
        for (PaperCard card : candidates) {
            if (spells.size() >= targetSize) {
                return;
            }
            if (!card.getRules().getType().isLand()
                && card.getRules().getManaCost().getCMC() <= MAX_STARTING_CMC
                && isWithinStartingRatio(spells, card, targetCreatures)) {
                addSupportingCard(spells, card, supportingNames, completeNames, maxBracket);
            }
        }
    }

    private static boolean isWithinStartingRatio(Map<String, PaperCard> spells, PaperCard card,
            int targetCreatures) {
        if (targetCreatures < 0) {
            return true;
        }
        long creatures = spells.values().stream()
            .filter(selected -> selected.getRules().getType().isCreature()).count();
        return card.getRules().getType().isCreature()
            ? creatures < targetCreatures : spells.size() - creatures < STARTING_SPELL_COUNT - targetCreatures;
    }

    private static void addSupportingCard(Map<String, PaperCard> spells, PaperCard card,
            Set<String> supportingNames, Set<String> completeNames, int maxBracket) {
        if (spells.containsKey(card.getName())
            || !canAddSupportingCard(card, supportingNames, completeNames, maxBracket)) {
            return;
        }
        spells.put(card.getName(), card);
        supportingNames.addAll(CommanderBracketCalculator.getCardNames(card));
        completeNames.addAll(CommanderBracketCalculator.getCardNames(card));
    }

    private static boolean canAddSupportingCard(PaperCard card, Set<String> supportingNames,
            Set<String> completeNames, int maxBracket) {
        if (card.getRarity() == CardRarity.MythicRare) {
            return false;
        }
        Set<String> cardNames = CommanderBracketCalculator.getCardNames(card);
        Set<String> nextSupporting = new HashSet<>(supportingNames);
        nextSupporting.addAll(cardNames);
        // Supporting cards stay at bracket 2; the Commander may make the complete deck higher.
        if (CommanderBracketCalculator.calculate(nextSupporting).getBracket() > MAX_STARTING_SUPPORT_BRACKET) {
            return false;
        }
        Set<String> nextComplete = new HashSet<>(completeNames);
        nextComplete.addAll(cardNames);
        return CommanderBracketCalculator.calculate(nextComplete).getBracket() <= maxBracket;
    }

    private static boolean addReward(CardPool rewards, Set<String> used, PaperCard card) {
        if (card == null || card.getRules().getType().isBasicLand() || !used.add(card.getName())) {
            return false;
        }
        rewards.add(card);
        return true;
    }
}
