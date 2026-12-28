package forge.adventure.data;

import com.badlogic.gdx.scenes.scene2d.ui.Image;
import com.badlogic.gdx.utils.Array;
import forge.Forge;
import forge.adventure.character.EnemySprite;
import forge.adventure.pointofintrest.PointOfInterestChanges;
import forge.adventure.scene.RewardScene;
import forge.adventure.util.AdventureEventController;
import forge.adventure.util.AdventureOverrides;
import forge.adventure.util.CardUtil;
import forge.adventure.util.Config;
import forge.adventure.util.Current;
import forge.adventure.util.Reward;
import forge.card.CardEdition;
import forge.deck.CardPool;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.GameType;
import forge.gamemodes.limited.BoosterDraft;
import forge.gamemodes.limited.LimitedPlayer;
import forge.gamemodes.limited.LimitedPoolType;
import forge.gamemodes.limited.SealedDeckBuilder;
import forge.gamemodes.tournament.Tournament;
import forge.gamemodes.tournament.TournamentView;
import forge.gamemodes.tournament.system.TournamentPairing;
import forge.item.SealedTemplate;
import forge.item.generation.IUnOpenedProduct;
import forge.model.CardBlock;
import forge.model.FModel;
import forge.util.Aggregates;
import forge.util.IterableUtil;
import forge.util.Localizer;
import forge.util.MyRandom;
import forge.util.StreamUtil;
import org.tinylog.Logger;

import java.io.IOException;
import java.io.ObjectOutputStream;
import java.io.Serial;
import java.io.Serializable;
import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;

public class AdventureEventData implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;
    private static final int JUMPSTART_TO_PICK_FROM = 6;
    public transient BoosterDraft draft;
    public AdventureEventParticipant[] participants;
    public AdventureEventRules eventRules = new AdventureEventRules();
    public AdventureEventReward[] rewards;
    public int eventOrigin;
    public String sourceID;
    public long eventSeed;
    public AdventureEventController.EventStyle style;
    public AdventureEventController.EventStatus eventStatus;
    public AdventureEventController.EventFormat format;
    private transient Random random = new Random();
    public Deck registeredDeck;
    public Deck rewardDeck; //Copy of registered before basic lands are added for event reward purposes
    public List<Deck> jumpstartBoosters = new ArrayList<>();
    public boolean isDraftComplete = false;
    public String description = "";
    public String[] packConfiguration = new String[0];
    public transient CardBlock cardBlock;
    public String cardBlockName;
    public boolean playerWon;
    public int matchesWon, matchesLost;
    private Deck[] rewardPacks;

    public AdventureEventData(AdventureEventData other) {
        participants = other.participants.clone();
        eventRules = other.eventRules;
        rewards = other.rewards.clone();
        eventOrigin = other.eventOrigin;
        sourceID = other.sourceID;
        eventSeed = other.eventSeed;
        style = other.style;
        random.setSeed(eventSeed);
        eventStatus = other.eventStatus;
        format = other.format;
        registeredDeck = other.registeredDeck;
        isDraftComplete = other.isDraftComplete;
        description = other.description;
        cardBlockName = other.cardBlockName;
        packConfiguration = other.packConfiguration;
        playerWon = other.playerWon;
        matchesWon = other.matchesWon;
        matchesLost = other.matchesLost;
    }

    public Deck[] getRewardPacks(int count) {
        Deck[] ret = new Deck[count];
        for (int i = 0; i < count; i++) {
            ret[i] = AdventureEventController.instance().generateBooster(Aggregates.random(getCardBlock().getSets()).getCode());
        }
        return ret;
    }

    private Random getEventRandom() {
        if (random == null)
            random = (eventSeed > 0 ? new Random(eventSeed) : new Random());
        return random;
    }

    public AdventureEventData(Long seed, AdventureEventController.EventFormat selectedFormat) {
        this(seed, selectedFormat, null, pickCardBlockByFormat(selectedFormat));
    }

    public AdventureEventData(Long seed, AdventureEventController.EventFormat selectedFormat, CardBlock cardBlock) {
        this(seed, selectedFormat, null, cardBlock);
    }

    public AdventureEventData(Long seed, AdventureEventController.EventFormat selectedFormat, AdventureEventController.EventStyle style, CardBlock cardBlock) {
        setEventSeed(seed);
        eventStatus = AdventureEventController.EventStatus.Available;
        registeredDeck = new Deck();
        format = selectedFormat;
        this.cardBlock = cardBlock;
        if (cardBlock == null)
            return;
        cardBlockName = cardBlock.getName();
        if (format == AdventureEventController.EventFormat.Draft) {
            setupDraftRewards();
        } else if (format == AdventureEventController.EventFormat.Sealed) {
            setupSealedRewards();
        } else if (format == AdventureEventController.EventFormat.Jumpstart) {
            jumpstartBoosters = AdventureEventController.instance().getJumpstartBoosters(cardBlock, JUMPSTART_TO_PICK_FROM);
            packConfiguration = new String[]{cardBlock.getLandSet().getCode(), cardBlock.getLandSet().getCode(), cardBlock.getLandSet().getCode()};

            setupJumpstartRewards();
        }

        if(style == null) {
            // If the chosen event seed recommends a four-person pod, run it as a RoundRobin
            if (getRecommendedPodSize(cardBlock) == 4)
                style = AdventureEventController.EventStyle.RoundRobin;
            else
                style = AdventureEventController.EventStyle.Bracket;
        }
        this.style = style;
    }

    public void setEventSeed(long seed) {
        getEventRandom().setSeed(seed);
    }

    public CardBlock getCardBlock() {
        if (cardBlock == null) {
            cardBlock = AdventureOverrides.instance().getBlock(cardBlockName);
        }
        return cardBlock;
    }

    public BoosterDraft getDraft() {
        if (format != AdventureEventController.EventFormat.Draft)
            return null;

        Random placeholder = MyRandom.getRandom();
        MyRandom.setRandom(getEventRandom());
        if (draft == null && (eventStatus == AdventureEventController.EventStatus.Available || eventStatus == AdventureEventController.EventStatus.Entered)) {
            CardBlock block = getCardBlock();
            CardUtil.withRestrictedAwareBoosterResolver(block, () -> {
                draft = BoosterDraft.createDraft(LimitedPoolType.Block, block, packConfiguration, participants.length);
                registeredDeck = draft.getHumanPlayer().getDeck();
                assignPlayerNames(draft);
            });
        }
        if (packConfiguration == null) {
            packConfiguration = getBoosterConfiguration(getCardBlock());
        }
        MyRandom.setRandom(placeholder);
        return draft;
    }

    private static CardBlock pickCardBlockByFormat(AdventureEventController.EventFormat format) {
        return switch (format) {
            case Draft, Sealed -> pickWeightedCardBlock();
            case Jumpstart -> pickJumpstartCardBlock();
            case Constructed -> null;
        };
    }

    private static final Predicate<CardEdition> filterPioneer = FModel.getFormats().getPioneer().editionLegalPredicate;
    private static final Predicate<CardEdition> filterModern = FModel.getFormats().getModern().editionLegalPredicate;
    private static final Predicate<CardEdition> filterVintage = FModel.getFormats().getVintage().editionLegalPredicate;
    private static final Predicate<CardEdition> filterStandard = FModel.getFormats().getStandard().editionLegalPredicate;

    public static Predicate<CardEdition> selectSetPool() {
        if (Config.instance().getConfigData().vintageOnlyEditions) {
            return filterVintage;
        }

        final int rollD100 = MyRandom.getRandom().nextInt(100);
        Predicate<CardEdition> rolledFilter;
        if (rollD100 < 30) {
            rolledFilter = filterStandard;
        } else if (rollD100 < 60) {
            // Remove standard from older pools because its representation is already inflated.
            rolledFilter = filterPioneer.and(filterStandard.negate());
        } else if (rollD100 < 80) {
            rolledFilter = filterModern.and(filterStandard.negate());
        } else {
            rolledFilter = filterVintage.and(filterStandard.negate());
        }
        return rolledFilter;
    }

    private static CardBlock pickWeightedCardBlock() {
        CardEdition.Collection editions = FModel.getMagicDb().getEditions();
        ConfigData configData = Config.instance().getConfigData();
        Predicate<CardEdition> filter = CardEdition.Predicates.CAN_MAKE_BOOSTER;

        if(configData.allowedEvents != null && configData.allowedEvents.length > 0) {
            Set<String> allowedEvents = Set.of(configData.allowedEvents);
            filter = filter.and(q -> allowedEvents.contains(q.getCode()));
        }
        else
        {
            //The whitelist beats all other filters.
            if(configData.restrictedEvents != null) {
                //Temporary restriction until rewards are more diverse - don't want to award restricted cards so these editions need different rewards added.
                //Also includes sets that use conspiracy or commander drafts.
                Set<String> restrictedEvents = Set.of(configData.restrictedEvents);
                filter = filter.and((q) -> !restrictedEvents.contains(q.getCode()));
            }
            if (configData.allowedEditions != null && configData.allowedEditions.length > 0) {
                Set<String> allowed = Set.of(configData.allowedEditions);
                filter = filter.and(q -> allowed.contains(q.getCode()));
            } else if(configData.restrictedEditions != null) {
                List<String> restrictedList = Arrays.asList(configData.restrictedEditions);
                Set<String> restricted = new HashSet<>(restrictedList); //Would use Set.of but that throws an error if there's any duplicates, and users edit these lists all the time.
                filter = filter.and(q -> !restricted.contains(q.getCode()));
            }

            Predicate<CardEdition> setPoolFilter = selectSetPool();
            if(editions.stream().anyMatch(setPoolFilter))
                filter = filter.and(setPoolFilter);
        }
        if (Config.instance().appliesUserExclusions()) {
            Set<String> excluded = Config.instance().getExcludedEditionCodes();
            filter = filter.and(q -> !excluded.contains(q.getCode()));
        }

        List<CardEdition> allEditions = new ArrayList<>();
        StreamUtil.stream(editions)
                .filter(filter)
                .filter(CardEdition::hasBoosterTemplate)
                .forEach(allEditions::add);

        List<CardBlock> legalBlocks = getValidDraftBlocks(allEditions);

        return legalBlocks.isEmpty() ? null : Aggregates.random(legalBlocks);
    }

    public static List<CardBlock> getValidDraftBlocks(List<CardEdition> validEditions) {
        List<CardBlock> legalBlocks = new ArrayList<>();
        for (CardBlock b : AdventureOverrides.instance().allBlocks()) { // for each block
            if (b.getSets().isEmpty() || (b.getCntBoostersDraft() < 1))
                continue;
            if (!isValidDraftBlock(b, validEditions))
                continue;
            legalBlocks.add(b);
        }
        return legalBlocks;
    }

    private static boolean isValidDraftBlock(CardBlock b, List<CardEdition> validEditions) {
        for (CardEdition c : b.getSets()) {
            if (!validEditions.contains(c))
                return false;
            if (!c.hasBoosterTemplate())
                return false;
            if(c.getBoosterTemplate().getNumberOfCardsExpected() <= 7)
                return false;
        }
        return true;
    }

    private static CardBlock pickJumpstartCardBlock() {
        Iterable<CardBlock> src = AdventureOverrides.instance().allBlocks(); //all blocks
        List<CardBlock> legalBlocks = new ArrayList<>();
        ConfigData configData = Config.instance().getConfigData();
        if (configData.allowedJumpstart != null) {
            Set<String> allowed = Set.of(configData.allowedJumpstart);
            for (CardBlock b : src) { // for each block
                if (allowed.contains(b.getName())) {
                    legalBlocks.add(b);
                }
            }
            for (CardBlock b : FModel.getFantasyBlocks()) {
                if (allowed.contains(b.getName())) {
                    legalBlocks.add(b);
                }
            }
        }
        else {
            for (CardBlock b : src) { // for each block
                //I hate doing this, but it seems like the simplest way to reliably filter out prereleases
                if (b.getName().toUpperCase().contains("JUMPSTART")) {
                    legalBlocks.add(b);
                }
            }
            if (configData.allowedEditions != null) {
                Set<String> allowed = Set.of(configData.allowedEditions);
                legalBlocks.removeIf(q -> !allowed.contains(q.getName()));
            } else {
                for (String restricted : configData.restrictedEditions) {
                    legalBlocks.removeIf(q -> q.getName().equals(restricted));
                }
            }
        }
        return legalBlocks.isEmpty() ? null : Aggregates.random(legalBlocks);
    }

    /**
     * Opens the player's boosters and stores the result as the registered deck's sideboard.
     * The opponents' pools and decks are deliberately not built here: building an AI deck is by far the most
     * expensive part of a sealed event (especially for sets with a lot of tokens/deck hints). They are built before
     * the player's first match instead. See {@link #generateOpponentDeck(AdventureEventParticipant)}.
     */
    public void generateSealedPool() {
        //cardBlock is transient, so it is null for an event that was loaded from a save.
        CardBlock block = getCardBlock();
        if (block == null) return;

        try {
            // Open all boosters; restricted cards are excluded from non-meta packs.
            CardPool humanPool = new CardPool();

            for (String setCode : packConfiguration) {
                IUnOpenedProduct booster = openSealedBooster(block, setCode);
                if (booster == null) {
                    continue;
                }
                humanPool.addAllFlat(booster.get());
            }

            if (humanPool.isEmpty()) return;

            // Store the pool in sideboard
            registeredDeck = new Deck();
            registeredDeck.getOrCreate(DeckSection.Sideboard).addAll(humanPool);
            registeredDeck.setName("Sealed Pool - " + cardBlockName);

            // Store the reward deck consisting of every card in the opened sealed boosters
            rewardDeck = new Deck();
            rewardDeck.getOrCreate(DeckSection.Main).addAll(humanPool);
            rewardDeck.setName("Sealed Pool Cards");

            eventStatus = AdventureEventController.EventStatus.Entered;

        } catch (Exception e) {
            System.err.println("Error generating Sealed pool: " + e.getMessage());
        }
    }

    /**
     * True if this is a sealed event and the given opponent has no deck yet, i.e. {@link #generateOpponentDeck}
     * still has work to do. Events saved by earlier versions already have all opponent decks and return false.
     */
    public boolean needsOpponentDeck(AdventureEventParticipant participant) {
        return format == AdventureEventController.EventFormat.Sealed
                && participant != null
                && !(participant instanceof AdventureEventHuman)
                && participant.getDeck() == null;
    }

    /**
     * Opens a fresh set of boosters for one sealed opponent and builds their deck from it. This is slow, so callers
     * should run it off the render thread; it is a no-op if the opponent already has a deck.
     */
    public void generateOpponentDeck(AdventureEventParticipant participant) {
        if (!needsOpponentDeck(participant)) return;
        CardBlock block = getCardBlock();
        if (block == null || packConfiguration == null) return;

        try {
            CardPool aiPool = new CardPool();
            for (String setCode : packConfiguration) {
                IUnOpenedProduct booster = openSealedBooster(block, setCode);
                if (booster == null) {
                    continue;
                }
                aiPool.addAllFlat(booster.get());
            }

            if (aiPool.isEmpty()) return;

            SealedDeckBuilder deckBuilder = new SealedDeckBuilder(aiPool.toFlatList());
            String landSet = block.getLandSet() != null ? block.getLandSet().getCode() : null;
            participant.setDeck(deckBuilder.buildDeck(landSet));
        } catch (Exception e) {
            System.err.println("Error generating Sealed opponent deck: " + e.getMessage());
        }
    }

    private IUnOpenedProduct openSealedBooster(CardBlock block, String setCode) {
        for (String metaSetName : block.getMetaSetNames()) {
            if (metaSetName.equals(setCode)) {
                return block.getBooster(setCode);
            }
        }
        SealedTemplate template = AdventureOverrides.instance().getBoosterTemplate(setCode);
        if (template == null) {
            return null;
        }
        return CardUtil.createRestrictedAwareBooster(template);
    }

    private void setupDraftRewards() {
        //Below all to be fully generated in later release
        rewardPacks = getRewardPacks(3);
        if (cardBlock != null) {
            packConfiguration = getBoosterConfiguration(cardBlock);

            rewards = new AdventureEventData.AdventureEventReward[4];
            AdventureEventData.AdventureEventReward r0 = new AdventureEventData.AdventureEventReward();
            AdventureEventData.AdventureEventReward r1 = new AdventureEventData.AdventureEventReward();
            AdventureEventData.AdventureEventReward r2 = new AdventureEventData.AdventureEventReward();
            AdventureEventData.AdventureEventReward r3 = new AdventureEventData.AdventureEventReward();
            r0.minWins = 0;
            r0.maxWins = 0;
            r0.cardRewards = new Deck[]{rewardPacks[0]};
            rewards[0] = r0;
            r1.minWins = 1;
            r1.maxWins = 3;
            r1.cardRewards = new Deck[]{rewardPacks[1], rewardPacks[2]};
            rewards[1] = r1;
            r2.minWins = 2;
            r2.maxWins = 3;
            r2.itemRewards = new String[]{"Challenge Coin"};
            rewards[2] = r2;
        }
    }

    private void setupSealedRewards() {
        packConfiguration = getBoosterConfiguration(cardBlock);

        rewardPacks = getRewardPacks(3);
        rewards = new AdventureEventReward[4];

        AdventureEventReward r0 = new AdventureEventReward();
        AdventureEventReward r1 = new AdventureEventReward();
        AdventureEventReward r2 = new AdventureEventReward();
        AdventureEventReward r3 = new AdventureEventReward();
        r0.minWins = 0;
        r0.maxWins = 0;
        r0.cardRewards = new Deck[]{rewardPacks[0]};
        rewards[0] = r0;
        r1.minWins = 1;
        r1.maxWins = 3;
        r1.cardRewards = new Deck[]{rewardPacks[1], rewardPacks[2]};
        rewards[1] = r1;
        r2.minWins = 2;
        r2.maxWins = 3;
        r2.itemRewards = new String[]{"Silver Challenge Coin"};
        rewards[2] = r2;
        r3.minWins = 3;
        r3.maxWins = 3;
        rewards[3] = r3;
    }

    private void setupJumpstartRewards() {
        rewards = new AdventureEventData.AdventureEventReward[4];
        AdventureEventData.AdventureEventReward r0 = new AdventureEventData.AdventureEventReward();
        AdventureEventData.AdventureEventReward r1 = new AdventureEventData.AdventureEventReward();
        AdventureEventData.AdventureEventReward r2 = new AdventureEventData.AdventureEventReward();
        AdventureEventData.AdventureEventReward r3 = new AdventureEventData.AdventureEventReward();

        RewardData r0gold = new RewardData();
        r0gold.count = 100;
        r0gold.type = "gold";
        r0.rewards = new RewardData[]{r0gold};
        r0.minWins = 1;
        r0.maxWins = 1;
        rewards[0] = r0;
        RewardData r1gold = new RewardData();
        r1gold.count = 200;
        r1gold.type = "gold";
        r1.rewards = new RewardData[]{r1gold};
        r1.minWins = 2;
        r1.maxWins = 2;
        rewards[1] = r1;
        r2.minWins = 3;
        r2.maxWins = 3;
        RewardData r2gold = new RewardData();
        r2gold.count = 500;
        r2gold.type = "gold";
        r2.rewards = new RewardData[]{r2gold};
        rewards[2] = r2;
        r3.minWins = 0;
        r3.maxWins = 3;
        rewards[3] = r3;
        //r3 will be the selected card packs
    }


    public String[] getBoosterConfiguration(CardBlock selectedBlock) {
        Random placeholder = MyRandom.getRandom();
        MyRandom.setRandom(getEventRandom());

        int numBoosters;
        String[] ret;

        if (format == AdventureEventController.EventFormat.Sealed) {
            numBoosters = selectedBlock.getCntBoostersSealed();
            ret = new String[numBoosters];

            for (int i = 0; i < numBoosters; i++) {
                ret[i] = selectedBlock.getSets().get(i % selectedBlock.getNumberSets()).getCode();
            }
        } else {
            numBoosters = selectedBlock.getCntBoostersDraft();
            ret = new String[numBoosters];

            for (int i = 0; i < numBoosters; i++) {
                if (i < selectedBlock.getNumberSets())
                    ret[i] = selectedBlock.getSets().get(i).getCode();
                else
                    ret[i] = Aggregates.random(selectedBlock.getSets()).getCode();
            }
        }

        MyRandom.setRandom(placeholder);
        return ret;
    }

    public void startEvent() {
        if (eventStatus == AdventureEventController.EventStatus.Ready) {
            matches = null;
            running = new Tournament(format.toString(), settings(), entrantNames(), 1);
            eventStatus = AdventureEventController.EventStatus.Started;
        }
    }

    private Tournament.Settings settings() {
        return new Tournament.Settings(structure(), 0, eventRules.gamesPerMatch, Tournament.AiMatches.WEIGHTED,
                Tournament.BetweenRounds.FREE, Tournament.MatchShape.ONE_V_ONE, Tournament.GauntletLoss.ENDS);
    }

    private List<String> entrantNames() {
        return entrants().stream().map(AdventureEventParticipant::getName).collect(Collectors.toList());
    }

    /** Ends the rounds, taking the player's record and whether they won from the tournament. */
    public void finish() {
        final TournamentView view = tournament().view();
        final TournamentView.Standing mine = view.standings().stream().filter(s -> s.entrant() == 0).findFirst().get();
        matchesWon = mine.wins();
        matchesLost = mine.losses();
        playerWon = view.champion() == 0;
        eventStatus = AdventureEventController.EventStatus.Completed;
    }

    private Tournament.Structure structure() {
        return switch (eventRules.pairingStyle) {
            case SingleElimination -> Tournament.Structure.SINGLE_ELIMINATION;
            case Swiss -> Tournament.Structure.SWISS;
            case RoundRobin -> Tournament.Structure.ROUND_ROBIN;
        };
    }

    public int rounds() {
        return tournament() != null ? tournament().settings().rounds() : Tournament.defaultRounds(structure(), participants.length);
    }

    /**
     * The tournament the rounds are played in, from when the event starts. If a saved one no longer replays, because the pairings
     * changed since it was saved, an event in its rounds restarts them. One whose rounds are over keeps its result and has none.
     */
    public Tournament tournament() {
        final boolean started = eventStatus.compareTo(AdventureEventController.EventStatus.Ready) > 0;
        if (running == null && !replayFailed && (tournament != null || matches != null && started)) {
            try {
                running = tournament != null ? Tournament.fromSaved(tournament) : fromMatches();
                matches = null;
            } catch (RuntimeException e) {
                Logger.warn(e, "The event's rounds could not be replayed");
                replayFailed = true;
                if (eventStatus == AdventureEventController.EventStatus.Started) {
                    restart();
                }
            }
        }
        return running;
    }

    /** Sends the event back to Ready, so its rounds are played again with the deck it registered. */
    private void restart() {
        tournament = null;
        eventStatus = AdventureEventController.EventStatus.Ready;
        matchesWon = 0;
        matchesLost = 0;
    }

    /** Rebuilds the tournament of an event from an older save, which kept its rounds as matches, by reporting their results again. */
    private Tournament fromMatches() {
        final List<AdventureEventParticipant> entrants = entrants();
        final List<Integer> seating = oldSeating().stream().map(entrants::indexOf).collect(Collectors.toList());
        final Tournament t = Tournament.fromSaved(new Tournament.Saved(format.toString(), settings(), MyRandom.getRandom().nextLong(),
                entrantNames(), 1, seating, List.of()));
        for (int round = 1; matches.containsKey(round); round++) {
            for (AdventureEventMatch match : matches.get(round)) {
                if (match.winner == null) {
                    continue;
                }
                final int winner = entrants.indexOf(match.winner);
                final TournamentPairing pairing = t.pairingOf(winner);
                final int loser = entrants.indexOf(match.winner == match.p1 ? match.p2 : match.p1);
                if (pairing == null || !Tournament.entrants(pairing).contains(loser)) {
                    throw new IllegalStateException("No match in round " + round + " between " + winner + " and " + loser);
                }
                t.report(pairing, Tournament.entrants(pairing).indexOf(winner), Arrays.asList(0, 0), Tournament.Decided.PLAYED);
            }
        }
        if (eventStatus == AdventureEventController.EventStatus.Completed) {
            // A bracket of four ended after one round in older versions, so it has no champion
            playerWon = matchesLost == 0 || t.view().champion() == 0;
        }
        return t;
    }

    /** The order that pairs an older save's matches. The participants cannot give it, because they were sorted by their records. */
    private List<AdventureEventParticipant> oldSeating() {
        final List<AdventureEventParticipant> seating = new ArrayList<>();
        if (style == AdventureEventController.EventStyle.RoundRobin) {
            // Round 1 paired the first with the last, and so on inwards. The player was last, but their match may hold them first
            for (AdventureEventMatch match : matches.get(1)) {
                final boolean swapped = match.p1 instanceof AdventureEventHuman;
                seating.add(seating.size() / 2, swapped ? match.p2 : match.p1);
                seating.add(seating.size() / 2 + 1, swapped ? match.p1 : match.p2);
            }
            return seating;
        }
        // Each bracket round was drawn at random, so work back from the last one, putting each player's match in their place
        for (AdventureEventMatch match : matches.get(matches.size())) {
            seating.add(match.p1);
            seating.add(match.p2);
        }
        for (int round = matches.size() - 1; round > 0; round--) {
            for (AdventureEventMatch match : matches.get(round)) {
                final int place = seating.indexOf(match.winner);
                seating.set(place, match.p1);
                seating.add(place + 1, match.p2);
            }
        }
        return seating;
    }

    public AdventureEventParticipant participant(int entrant) {
        return entrants().get(entrant);
    }

    /** The participants as the tournament's entrants: the player first, as entrant 0, then the others in order. */
    private List<AdventureEventParticipant> entrants() {
        final List<AdventureEventParticipant> entrants = new ArrayList<>();
        for (AdventureEventParticipant p : participants) {
            if (p instanceof AdventureEventHuman) {
                entrants.add(0, p);
            } else {
                entrants.add(p);
            }
        }
        return entrants;
    }

    @Serial
    private void writeObject(ObjectOutputStream out) throws IOException {
        if (running != null) {
            tournament = running.save();
        }
        out.defaultWriteObject();
    }

    public void generateParticipants() {
        this.generateParticipants(getRecommendedPodSize(this.cardBlock) - 1); //-1 to account for the player
    }

    public void generateParticipants(int numberOfOpponents) {
        participants = new AdventureEventParticipant[numberOfOpponents + 1];

        Iterable<EnemyData> validParticipants = IterableUtil.filter(WorldData.getAllEnemies(), q -> q.nextEnemy == null);
        List<EnemyData> data = Aggregates.random(validParticipants, numberOfOpponents);
        for (int i = 0; i < numberOfOpponents; i++) {
            participants[i] = new AdventureEventParticipant().generate(data.get(i));
        }

        participants[numberOfOpponents] = getHumanPlayer();

        if (format == AdventureEventController.EventFormat.Jumpstart) {
            for (AdventureEventParticipant participant : participants) {
                List<Deck> availableOptions = AdventureEventController.instance().getJumpstartBoosters(cardBlock, JUMPSTART_TO_PICK_FROM);
                List<Deck> chosenPacks = new ArrayList<>();

                Map<String, List<Deck>> themeMap = new HashMap<>();

                //1. Search for matching themes from deck names, fill deck with them if possible
                for (Deck option : availableOptions) {
                    // This matches up theme for all except DMU - with only 2 per color the next part will handle that
                    String theme = option.getName().replaceAll("\\d$", "").trim();
                    if (!themeMap.containsKey(theme)) {
                        themeMap.put(theme, new ArrayList<>());
                    }
                    themeMap.get(theme).add(option);
                }

                String themeAdded = "";
                boolean done = false;
                while (!done) {
                    for (int i = packConfiguration.length - chosenPacks.size(); i > 1; i--) {
                        if (themeAdded.isEmpty()) {
                            for (String theme : themeMap.keySet()) {
                                if (themeMap.get(theme).size() >= i) {
                                    themeAdded = theme;
                                    break;
                                }
                            }
                        }
                    }
                    if (themeAdded.isEmpty()) {
                        done = true;
                    } else {
                        chosenPacks.addAll(themeMap.get(themeAdded).subList(0, Math.min(themeMap.get(themeAdded).size(), packConfiguration.length - chosenPacks.size())));
                        availableOptions.removeAll(themeMap.get(themeAdded));
                        themeMap.remove(themeAdded);
                        themeAdded = "";
                    }
                }

                //2. Fill remaining slots with colors already picked whenever possible
                Map<String, List<Deck>> colorMap = new HashMap<>();
                for (Deck option : availableOptions) {
                    if (option.getTags().contains("black"))
                        colorMap.computeIfAbsent("black", (k) -> new ArrayList<>()).add(option);
                    if (option.getTags().contains("blue"))
                        colorMap.computeIfAbsent("blue", (k) -> new ArrayList<>()).add(option);
                    if (option.getTags().contains("green"))
                        colorMap.computeIfAbsent("green", (k) -> new ArrayList<>()).add(option);
                    if (option.getTags().contains("red"))
                        colorMap.computeIfAbsent("red", (k) -> new ArrayList<>()).add(option);
                    if (option.getTags().contains("white"))
                        colorMap.computeIfAbsent("white", (k) -> new ArrayList<>()).add(option);
                    if (option.getTags().contains("multicolor"))
                        colorMap.computeIfAbsent("multicolor", (k) -> new ArrayList<>()).add(option);
                    if (option.getTags().contains("colorless"))
                        colorMap.computeIfAbsent("colorless", (k) -> new ArrayList<>()).add(option);
                }

                done = false;
                String colorAdded = "";
                while (!done) {
                    List<String> colorsAlreadyPicked = new ArrayList<>();
                    for (Deck picked : chosenPacks) {
                        if (picked.getTags().contains("black")) colorsAlreadyPicked.add("black");
                        if (picked.getTags().contains("blue")) colorsAlreadyPicked.add("blue");
                        if (picked.getTags().contains("green")) colorsAlreadyPicked.add("green");
                        if (picked.getTags().contains("red")) colorsAlreadyPicked.add("red");
                        if (picked.getTags().contains("white")) colorsAlreadyPicked.add("white");
                        if (picked.getTags().contains("multicolor")) colorsAlreadyPicked.add("multicolor");
                        if (picked.getTags().contains("colorless")) colorsAlreadyPicked.add("colorless");
                    }

                    while (colorAdded.isEmpty() && !colorsAlreadyPicked.isEmpty()) {
                        String colorToTry = Aggregates.removeRandom(colorsAlreadyPicked);
                        for (Deck toCheck : availableOptions) {
                            if (toCheck.getTags().contains(colorToTry)) {
                                colorAdded = colorToTry;
                                chosenPacks.add(toCheck);
                                availableOptions.remove(toCheck);
                                break;
                            }
                        }
                    }
                    //3. If no matching color found and need more packs, add any available at random.
                    if (packConfiguration.length > chosenPacks.size() && colorAdded.isEmpty() && !availableOptions.isEmpty()) {
                        chosenPacks.add(Aggregates.removeRandom(availableOptions));
                    } else {
                        done = colorAdded.isEmpty() || packConfiguration.length <= chosenPacks.size();
                    }
                    colorAdded = "";
                }
                participant.registeredDeck = new Deck();
                for (Deck chosen : chosenPacks) {
                    participant.registeredDeck.getMain().addAllFlat(chosen.getMain().toFlatList());
                }
            }
        }
    }

    public static int getRecommendedPodSize(CardBlock cardBlock) {
        // Set can be null when it is only a meta set such as some Jumpstart events.
        CardEdition firstSet = cardBlock.getSets().isEmpty() ? null : cardBlock.getSets().get(0);
        return firstSet == null ? 8 : firstSet.getDraftOptions().getRecommendedPodSize();
    }

    private void assignPlayerNames(BoosterDraft draft) {
        if(participants == null)
            return;
        draft.getHumanPlayer().setName(getHumanPlayer().getName());
        LimitedPlayer[] opponents = draft.getOpposingPlayers();
        for(int i = 0; i < Math.min(participants.length, opponents.length); i++)
            opponents[i].setName(participants[i].getName());
    }

    private transient AdventureEventHuman humanPlayerInstance;

    public AdventureEventHuman getHumanPlayer() {
        if (humanPlayerInstance == null) {
            humanPlayerInstance = new AdventureEventHuman();
        }
        return humanPlayerInstance;
    }

    public AdventureEventParticipant nextOpponent = null;

    /** The tournament as saved. running is the tournament it was rebuilt into, which is saved again with the event. */
    private Tournament.Saved tournament;
    private transient Tournament running;
    private transient boolean replayFailed;
    /** Each round's matches in an event from an older save, until they are rebuilt into the tournament. */
    private Map<Integer, List<AdventureEventMatch>> matches;

    public void giveRewards() {
        int wins = matchesWon;
        Array<Reward> ret = new Array<>();

        //Todo: this should be automatic... "somehow"

        if (format == AdventureEventController.EventFormat.Draft) {

            rewards[3] = new AdventureEventReward();
            rewards[3].minWins = 3;
            rewards[3].maxWins = 3;
            rewardDeck.setName("Drafted Deck");
            rewardDeck.setComment(Forge.getLocalizer().getMessage("advPrizeDraftFirst"));
            rewards[3].cardRewards = new Deck[]{rewardDeck};

        } else if (format == AdventureEventController.EventFormat.Sealed) {

            rewards[3] = new AdventureEventReward();
            rewards[3].minWins = 3;
            rewards[3].maxWins = 3;
            rewardDeck.setName("Sealed Card Pool");
            rewardDeck.setComment(Forge.getLocalizer().getMessage("advPrizeSealedFirst"));
            rewards[3].cardRewards = new Deck[]{rewardDeck};

        } else if (format == AdventureEventController.EventFormat.Jumpstart) {

            rewards[3] = new AdventureEventReward();
            rewards[3].minWins = 0;
            rewards[3].maxWins = 3;
            registeredDeck.setName("Jumpstart Event Packs");
            rewards[3].cardRewards = new Deck[]{registeredDeck};
            rewards[3].isNoSell = true;

        }

        //end todo

        for (AdventureEventReward r : rewards) {
            if (r.minWins > wins || r.maxWins < wins) {
                continue;
            }
            for (Deck pack : r.cardRewards) {
                RewardData data = new RewardData();
                data.type = "cardPack";
                data.count = 1;
                data.cardPack = pack;
                ret.addAll(data.generate(false, true, r.isNoSell));
            }
            for (String item : (r.itemRewards)) {
                RewardData data = new RewardData();
                data.type = "item";
                data.count = 1;
                data.itemName = item;
                ret.addAll(data.generate(false, true));
            }
            for (RewardData data : r.rewards) {
                ret.addAll(data.generate(false, true));
            }
        }
        if (ret.size > 0) {
            RewardScene.instance().loadRewards(ret, RewardScene.Type.EventReward, null);
            Forge.switchScene(RewardScene.instance());
        }

        eventStatus = AdventureEventController.EventStatus.Awarded;
    }

    public String getDescription(PointOfInterestChanges changes) {
        Localizer localizer = Forge.getLocalizer();
        float townPriceModifier = changes == null ? 1f : changes.getTownPriceModifier();
        if (format == AdventureEventController.EventFormat.Draft) {
            description = localizer.getMessage("advEventTypeBoosterDraft");
            description += "Block: " + getCardBlock() + "\n";
            description += "Boosters: " + String.join(", ", packConfiguration) + "\n";
            description += "Competition Style: " + participants.length + " players, matches played as best of " + eventRules.gamesPerMatch + ", " + (eventRules.getPairingDescription()) + "\n\n";

            if (eventStatus == AdventureEventController.EventStatus.Available) {
                description += String.format("Pay 1 Entry Fee\n- Gold %d[][+Gold][BLACK]\n- Mana Shards %d[][+Shards][BLACK]\n", Math.round(eventRules.goldToEnter * townPriceModifier), Math.round(eventRules.shardsToEnter * townPriceModifier));
                if (eventRules.acceptsBronzeChallengeCoin) {
                    description += "- Bronze Challenge Coin [][+BronzeChallengeCoin][BLACK]\n\n";
                } else if (eventRules.acceptsSilverChallengeCoin) {
                    description += "- Silver Challenge Coin [][+SilverChallengeCoin][BLACK]\n\n";
                } else if (eventRules.acceptsChallengeCoin) {
                    description += "- Gold Challenge Coin [][+ChallengeCoin][BLACK]\n\n";
                } else {
                    description += "\n";
                }
            }
            description += String.format("Prizes\nChampion: Keep drafted deck\n2+ round wins: Challenge Coin \n1+ round wins: %s Booster, %s Booster\n0 round wins: %s Booster", rewardPacks[0].getComment(), rewardPacks[1].getComment(), rewardPacks[2].getComment());
        } else if (format == AdventureEventController.EventFormat.Jumpstart) {
            description = "Event Type: Jumpstart\n";
            description += "Block: " + getCardBlock() + "\n";
            description += "Competition Style: " + participants.length + " players, matches played as best of " + eventRules.gamesPerMatch + ", " + (eventRules.getPairingDescription()) + "\n\n";
            description += String.format("Pay 1 Entry Fee\n- Gold %d[][+Gold][BLACK]\n- Mana Shards %d[][+Shards][BLACK]\n", Math.round(eventRules.goldToEnter * townPriceModifier), Math.round(eventRules.shardsToEnter * townPriceModifier));
            if (eventRules.acceptsBronzeChallengeCoin) {
                description += "- Bronze Challenge Coin [][+BronzeChallengeCoin][BLACK]\n\n";
            } else if (eventRules.acceptsSilverChallengeCoin) {
                description += "- Silver Challenge Coin [][+SilverChallengeCoin][BLACK]\n\n";
            } else if (eventRules.acceptsChallengeCoin) {
                description += "- Gold Challenge Coin [][+ChallengeCoin][BLACK]\n\n";
            } else {
                description += "\n";
            }
            description += localizer.getMessage("advDraftPrizesDesc");
            description += localizer.getMessage("advJumpstartParticipationPrize");
        } else if (format == AdventureEventController.EventFormat.Sealed) {
            description = "Event Type: Sealed Deck\n";
            description += "Block: " + getCardBlock() + "\n";
            description += "Boosters: " + packConfiguration.length + " Packs (" +
                    String.join(", ", packConfiguration) + ")\n";
            description += "Competition Style: " + participants.length + " players, matches played as best of " +
                    eventRules.gamesPerMatch + ", " + (eventRules.getPairingDescription()) + "\n\n";

            if (eventStatus == AdventureEventController.EventStatus.Available) {
                description += String.format("Pay 1 Entry Fee\n- Gold %d[][+Gold][BLACK]\n- Mana Shards %d[][+Shards][BLACK]\n",
                        Math.round(eventRules.goldToEnter * townPriceModifier),
                        Math.round(eventRules.shardsToEnter * townPriceModifier));

                if (eventRules.acceptsSilverChallengeCoin) {
                    description += "- Silver Challenge Coin [][+SilverChallengeCoin][BLACK]\n\n";
                } else {
                    description += "\n";
                }
            }

            description += "Prizes\n";
            description += localizer.getMessage("advSealedChampionPrize", packConfiguration.length);
            description += "2+ wins: Silver Challenge Coin\n";
            description += String.format("1+ wins: %s Booster, %s Booster\n", rewardPacks[1].getComment(), rewardPacks[2].getComment());
            description += String.format("0 wins: %s Booster", rewardPacks[0].getComment());
        }
        return description;
    }


    public static class AdventureEventParticipant implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;
        private transient EnemySprite sprite;
        String enemyDataName;
        Deck registeredDeck;

        public AdventureEventParticipant generate(EnemyData data) {
            AdventureEventParticipant ret = new AdventureEventParticipant();
            ret.enemyDataName = data.getName();
            ret.sprite = new EnemySprite(data);
            return ret;
        }

        private AdventureEventParticipant() {
        }

        public Deck getDeck() {
            return registeredDeck;
        }

        public String getName() {
            EnemyData enemyData = WorldData.getEnemy(enemyDataName);
            if (enemyData != null)
                return enemyData.getDisplayName();
            return "";
        }

        public Image getAvatar() {
            if (sprite == null) {
                EnemyData data = WorldData.getEnemy(enemyDataName);
                if (data == null) {
                    //enemyDataName was not found, replace with something valid.
                    enemyDataName = Aggregates.random(WorldData.getAllEnemies()).getName();
                }
                sprite = new EnemySprite(WorldData.getEnemy(enemyDataName));
            }
            return sprite.getAvatar() == null ? new Image() : new Image(sprite.getAvatar());
        }

        public String getAtlasPath() {
            return sprite == null ? "" : sprite.getAtlasPath();
        }

        public EnemySprite getSprite() {
            if (sprite == null) {
                sprite = new EnemySprite(WorldData.getEnemy(enemyDataName));
            }
            return sprite;
        }

        public void setDeck(Deck deck) {
            registeredDeck = deck;
        }
    }

    public static class AdventureEventHuman extends AdventureEventParticipant {
        @Override
        public Deck getDeck() {
            return registeredDeck == null ? Current.player().getSelectedDeck() : registeredDeck;
        }

        @Override
        public String getName() {
            return Current.player().getName();
        }

        @Override
        public Image getAvatar() {
            return new Image(Current.player().avatar());
        }
    }

    public static class AdventureEventRules implements Serializable {
        @Serial
        private static final long serialVersionUID = -2902188278147984885L;
        public int goldToEnter;
        public int shardsToEnter;
        public boolean acceptsChallengeCoin = false;
        public boolean acceptsSilverChallengeCoin = false;
        public boolean acceptsBronzeChallengeCoin = false;
        public GameType gameType = GameType.AdventureEvent;
        public int startingLife = 20;
        public boolean allowsShards = false;
        public boolean allowsItems = false;
        public boolean allowsBlessings = false;
        public boolean allowsAddBasicLands = true;
        public int gamesPerMatch = 3;
        public PairingStyle pairingStyle = PairingStyle.SingleElimination;

        public AdventureEventRules() {
            this(AdventureEventController.EventFormat.Constructed, PairingStyle.SingleElimination, 1.0f);
        }

        public AdventureEventRules(AdventureEventController.EventFormat format, float localPriceModifier) {
            this(format, PairingStyle.SingleElimination, localPriceModifier);
        }

        public AdventureEventRules(AdventureEventController.EventFormat format, PairingStyle pairingStyle, float localPriceModifier) {
            int baseGoldEntry = 99999;
            int baseShardEntry = 9999;
            this.pairingStyle = pairingStyle;

            switch (format) {
                case Constructed:
                    acceptsSilverChallengeCoin = true;
                    acceptsChallengeCoin = false;
                    acceptsBronzeChallengeCoin = false;
                    baseGoldEntry = 1500;
                    baseShardEntry = 25;
                    allowsAddBasicLands = false;
                    break;
                case Draft:
                    acceptsChallengeCoin = true;
                    acceptsSilverChallengeCoin = false;
                    acceptsBronzeChallengeCoin = false;
                    baseGoldEntry = 3000;
                    baseShardEntry = 50;
                    startingLife = 20;
                    allowsAddBasicLands = true;
                    break;
                case Sealed:
                    acceptsChallengeCoin = false;
                    acceptsSilverChallengeCoin = true;
                    acceptsBronzeChallengeCoin = false;
                    baseGoldEntry = 6000;
                    baseShardEntry = 100;
                    startingLife = 20;
                    allowsAddBasicLands = true;
                    break;
                case Jumpstart:
                    acceptsChallengeCoin = false;
                    acceptsSilverChallengeCoin = false;
                    acceptsBronzeChallengeCoin = true;
                    baseGoldEntry = 200;
                    baseShardEntry = 5;
                    startingLife = 15;
                    allowsAddBasicLands = false;
                    break;
            }
            goldToEnter = baseGoldEntry;
            shardsToEnter = baseShardEntry;
        }

        public String getPairingDescription() {
            return switch (pairingStyle) {
                case Swiss -> "swiss";
                case RoundRobin -> "round robin";
                case SingleElimination -> "single elimination";
            };
        }
    }

    /** A match in an older save. */
    private static class AdventureEventMatch implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;
        AdventureEventParticipant p1;
        AdventureEventParticipant p2;
        AdventureEventParticipant winner;
    }

    public static class AdventureEventReward implements Serializable {
        @Serial
        private final static long serialVersionUID = -2605375040895115477L;
        public int minWins = -1;
        public int maxWins = -1;
        public Deck[] cardRewards = new Deck[0];
        public String[] itemRewards = new String[0];
        public RewardData[] rewards = new RewardData[0];
        public boolean isNoSell = false;
    }

    public enum PairingStyle {
        SingleElimination,
        Swiss,
        RoundRobin
    }
}
