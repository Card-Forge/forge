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
package forge.model;

import com.google.common.base.Supplier;
import com.google.common.base.Suppliers;
import com.google.common.collect.Maps;
import forge.*;
import forge.CardStorageReader.ProgressObserver;
import forge.ai.AiProfileUtil;
import forge.ai.simulation.AiCardLists;
import forge.card.CardEdition;
import forge.card.CardRulesPredicates;
import forge.card.SetExclusions;
import forge.card.CardType;
import forge.deck.CardArchetypeLDAGenerator;
import forge.deck.CardRelationMatrixGenerator;
import forge.deck.DeckFormat;
import forge.deck.io.DeckPreferences;
import forge.error.ExceptionHandler;
import forge.game.GameFormat;
import forge.game.GameType;
import forge.game.card.CardUtil;
import forge.game.card.CounterAiCategory;
import forge.game.card.CounterListType;
import forge.game.spellability.Spell;
import forge.gamemodes.gauntlet.GauntletData;
import forge.gui.GuiBase;
import forge.gui.download.CdnUuidCache;
import forge.gamemodes.limited.LimitedMatch;
import forge.gamemodes.limited.ThemedChaosDraft;
import forge.gamemodes.planarconquest.ConquestController;
import forge.gamemodes.planarconquest.ConquestPlane;
import forge.gamemodes.planarconquest.ConquestPreferences;
import forge.gamemodes.planarconquest.ConquestUtil;
import forge.gamemodes.quest.QuestController;
import forge.gamemodes.quest.QuestWorld;
import forge.gamemodes.quest.data.QuestPreferences;
import forge.gui.FThreads;
import forge.gui.card.CardPreferences;
import forge.gui.interfaces.IProgressBar;
import forge.item.PaperCard;
import forge.item.PaperCardPredicates;
import forge.itemmanager.ItemManagerConfig;
import forge.localinstance.achievements.*;
import forge.localinstance.properties.ForgeConstants;
import forge.localinstance.properties.ForgeNetPreferences;
import forge.localinstance.properties.ForgePreferences;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.player.GamePlayerUtil;
import forge.util.*;
import forge.util.storage.IStorage;
import forge.util.storage.StorageBase;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The default Model implementation for Forge.
 *
 * This used to be an interface, but it seems unlikely that we will ever use a
 * different model.
 *
 * In case we need to convert it into an interface in the future, all fields of
 * this class must be either private or public static final.
 */
public final class FModel {
    private FModel() { } //don't allow creating instance

    private static CardStorageReader reader, tokenReader, customReader, customTokenReader;
    private static final Supplier<StaticData> magicDb = Suppliers.memoize(() -> {
        StaticData db = new StaticData(reader, tokenReader, customReader, customTokenReader, ForgeConstants.EDITIONS_DIR,
            ForgeConstants.USER_CUSTOM_EDITIONS_DIR, ForgeConstants.BLOCK_DATA_DIR, ForgeConstants.SETLOOKUP_DIR,
            getPreferences().getPref(FPref.UI_PREFERRED_ART),
            getPreferences().getPrefBoolean(FPref.UI_LOAD_UNKNOWN_CARDS),
            getPreferences().getPrefBoolean(FPref.ALLOW_CUSTOM_CARDS_IN_DECKS_CONFORMANCE),
            getPreferences().getPrefBoolean(FPref.UI_SMART_CARD_ART),
            buildPreferredLanguageAvailability(),
            buildPrintExclusion());
        db.setHiddenPrints(buildHiddenPrints());
        return db;
    });

    private static SetExclusions getSetExclusions() {
        return new SetExclusions(getPreferences().getPrefSet(FPref.UI_EXCLUDED_SETS));
    }

    private static BiPredicate<CardEdition, String> buildHiddenPrints() {
        SetExclusions exclusions = getSetExclusions();
        return exclusions.getTags().contains(CardEdition.FUNNY_TAG) ? exclusions::hides : null;
    }

    private static void applyExclusions() {
        getMagicDb().setPrintExclusion(buildPrintExclusion());
        getMagicDb().setHiddenPrints(buildHiddenPrints());
        cardPools.forEach(CardPoolCache::reset);
        getPlanes().forEach(ConquestPlane::resetAwardPool);
    }

    // must not reach getMagicDb(): it runs while the card database is still being built
    private static BiPredicate<CardEdition, String> buildPrintExclusion() {
        SetExclusions exclusions = getSetExclusions();
        return exclusions.isEmpty() ? null : exclusions::excludes;
    }

    public static Set<String> getExcludedEditionCodes() {
        SetExclusions exclusions = getSetExclusions();
        Set<String> codes = SetExclusions.newCodeSet();
        for (CardEdition edition : getMagicDb().getEditions()) {
            if (exclusions.excludes(edition, null)) {
                codes.add(edition.getCode());
            }
        }
        return codes;
    }

    /** The editions with only some prints excluded, through a tag on those prints. */
    public static Set<String> getPartlyExcludedEditionCodes() {
        SetExclusions exclusions = getSetExclusions();
        Set<String> codes = SetExclusions.newCodeSet();
        for (CardEdition edition : getMagicDb().getEditions()) {
            if (exclusions.excludesSomePrints(edition)) {
                codes.add(edition.getCode());
            }
        }
        return codes;
    }

    public static Set<String> getExcludedTags() {
        return getSetExclusions().getTags();
    }

    /** The tags a set picker offers: every tag on whole editions or on single prints, with Universes Beyond first. */
    public static Set<String> getEditionTags() {
        Set<String> tags = SetExclusions.newCodeSet();
        for (CardEdition edition : getMagicDb().getEditions()) {
            tags.addAll(edition.getTags());
            tags.addAll(edition.getPrintTags());
        }
        tags.remove("ClassicCrop"); // only tells mobile how to crop the art
        Set<String> ordered = new LinkedHashSet<>();
        if (tags.remove("UniversesBeyond"))
            ordered.add("UniversesBeyond");
        ordered.addAll(tags);
        return ordered;
    }

    /** The editions carrying the tag as a whole. */
    public static Set<String> getEditionCodesWithTag(String tag) {
        Set<String> codes = SetExclusions.newCodeSet();
        for (CardEdition edition : getMagicDb().getEditions()) {
            if (edition.hasTag(tag)) {
                codes.add(edition.getCode());
            }
        }
        return codes;
    }

    /** The editions carrying the tag on some prints but not as a whole. */
    public static Set<String> getEditionCodesWithTaggedPrints(String tag) {
        Set<String> codes = SetExclusions.newCodeSet();
        for (CardEdition edition : getMagicDb().getEditions()) {
            if (!edition.hasTag(tag) && edition.getPrintTags().contains(tag)) {
                codes.add(edition.getCode());
            }
        }
        return codes;
    }

    /**
     * The note a set picker shows for an edition the ticked tags cover only in part, or null when no ticked tag tags
     * any of its prints or one covers it whole.
     */
    public static String getPartialExclusionNote(CardEdition edition, Collection<String> tickedTags) {
        if (tickedTags.stream().anyMatch(edition::hasTag)) {
            return null;
        }
        List<String> names = tickedTags.stream().filter(edition.getPrintTags()::contains).map(FModel::getTagName)
                .collect(Collectors.toList());
        return names.isEmpty() ? null : Localizer.getInstance().getMessage("lblOnlyTagPrintsExcluded", String.join(", ", names));
    }

    /** The name a tag is shown by, from {@code lblTag<Tag>} if the language file has it. */
    public static String getTagName(String tag) {
        return Localizer.getInstance().getMessageorUseDefault("lblTag" + tag, tag);
    }

    /**
     * Stores the sets and tags marked in a set picker and applies them to the card database. Returns false when that
     * leaves the preference as it was.
     */
    public static boolean setExcludedEditions(Collection<String> ticked, Collection<String> partlyTicked,
                                              Collection<String> excludedTags) {
        Set<String> entries = SetExclusions.entriesFor(ticked, partlyTicked, excludedTags,
                FModel::getEditionCodesWithTag, FModel::getEditionCodesWithTaggedPrints);
        if (entries.equals(getPreferences().getPrefSet(FPref.UI_EXCLUDED_SETS))) {
            return false;
        }
        getPreferences().setPrefSet(FPref.UI_EXCLUDED_SETS, entries);
        applyExclusions();
        return true;
    }

    /** Adds a tag to the excluded sets, for a setting that became a tag exclusion. */
    public static void excludeTag(String tag) {
        Set<String> entries = getPreferences().getPrefSet(FPref.UI_EXCLUDED_SETS);
        if (entries.add(SetExclusions.tagEntry(tag))) {
            getPreferences().setPrefSet(FPref.UI_EXCLUDED_SETS, entries);
            applyExclusions();
        }
    }

    private static BiPredicate<String, String> buildPreferredLanguageAvailability() {
        if (!getPreferences().getPrefBoolean(FPref.UI_PREFER_LANG_FOR_UNIQUE_CARDS)) {
            return null;
        }
        String preferredLang = getPreferences().getPref(FPref.UI_CARD_DOWNLOAD_LANG);
        if (preferredLang == null || preferredLang.isEmpty() || "en".equalsIgnoreCase(preferredLang)) {
            return null;
        }
        return (setCode, collectorNumber) -> CdnUuidCache.isAvailableInLanguage(setCode, collectorNumber, preferredLang);
    }

    private static final Supplier<QuestPreferences> questPreferences = Suppliers.memoize(QuestPreferences::new);
    private static final Supplier<ConquestPreferences> conquestPreferences = Suppliers.memoize(() -> {
       final ConquestPreferences cp = new ConquestPreferences();
       ConquestUtil.updateRarityFilterOdds(cp);
       return cp;
    });
    private static final Supplier<ForgePreferences> preferences = Suppliers.memoize(ForgePreferences::new);
    private static final Supplier<ForgeNetPreferences> netPreferences = Suppliers.memoize(ForgeNetPreferences::new);
    private static final Supplier<Map<GameType, AchievementCollection>> achievements = Suppliers.memoize(() -> {
        final Map<GameType, AchievementCollection> a = Maps.newHashMap();
        a.put(GameType.Constructed, new ConstructedAchievements());
        a.put(GameType.Draft, new DraftAchievements());
        a.put(GameType.Sealed, new SealedAchievements());
        a.put(GameType.Quest, new QuestAchievements());
        a.put(GameType.PlanarConquest, new PlanarConquestAchievements());
        a.put(GameType.Puzzle, new PuzzleAchievements());
        a.put(GameType.Adventure, new AdventureAchievements());
        a.put(GameType.RogueCommander, new RogueCommanderAchievements());
        return a;
    });

    private static GauntletData gauntletData;
    private static final Supplier<LimitedMatch> limitedMatch = Suppliers.memoize(LimitedMatch::new);

    private static final Supplier<QuestController> quest = Suppliers.memoize(QuestController::new);
    private static final Supplier<ConquestController> conquest = Suppliers.memoize(ConquestController::new);
    private static final Supplier<CardCollections> decks = Suppliers.memoize(CardCollections::new);

    private static final Supplier<IStorage<CardBlock>> blocks = Suppliers.memoize(
            () -> (IStorage<CardBlock>) new StorageBase<CardBlock>("Block definitions", new CardBlock.Reader(
                    ForgeConstants.BLOCK_DATA_DIR + "blocks.txt", getMagicDb().getEditions())));
    private static final Supplier<IStorage<CardBlock>> fantasyBlocks = Suppliers.memoize(() -> loadWithUserFile("Custom blocks", "fantasyblocks.txt",
            path -> new CardBlock.Reader(path, getMagicDb().getEditions())));
    private static final Supplier<IStorage<ThemedChaosDraft>> themedChaosDrafts = Suppliers.memoize(() -> loadWithUserFile("Themed Chaos Drafts", "chaosdraftthemes.txt",
            ThemedChaosDraft.Reader::new));
    private static final Supplier<IStorage<ConquestPlane>> planes = Suppliers.memoize(() -> new StorageBase<>("Conquest planes", new ConquestPlane.Reader(ForgeConstants.CONQUEST_PLANES_DIR + "planes.txt")));
    private static final Supplier<IStorage<QuestWorld>> worlds = Suppliers.memoize(() -> {
        final Map<String, QuestWorld> standardWorlds = new QuestWorld.Reader(ForgeConstants.QUEST_WORLD_DIR + "worlds.txt").readAll();
        final Map<String, QuestWorld> customWorlds = new QuestWorld.Reader(ForgeConstants.USER_QUEST_WORLD_DIR + "customworlds.txt").readAll();
        customWorlds.values().forEach(world -> world.setCustom(true));
        standardWorlds.putAll(customWorlds);
        final IStorage<QuestWorld> w = new StorageBase<>("Quest worlds", null, standardWorlds);
        return w;
    });
    private static final Supplier<GameFormat.Collection> formats = Suppliers.memoize(() -> new GameFormat.Collection(new GameFormat.Reader( new File(ForgeConstants.FORMATS_DATA_DIR), new File(ForgeConstants.USER_FORMATS_DIR), getPreferences().getPrefBoolean(FPref.LOAD_ARCHIVED_FORMATS))));
    // card pools built on first use and rebuilt after the hidden cards change
    private static final List<CardPoolCache> cardPools = new ArrayList<>();
    private static final CardPoolCache allCards = new CardPoolCache(() -> ItemPool.createFrom(getMagicDb().getCommonCards().getAllCards(), PaperCard.class));
    private static final CardPoolCache planechaseCards = new CardPoolCache(() -> ItemPool.createFrom(getMagicDb().getVariantCards().getAllCards(PaperCardPredicates.fromRules(CardRulesPredicates.IS_PLANE_OR_PHENOMENON)), PaperCard.class));
    private static final CardPoolCache archenemyCards = new CardPoolCache(() -> ItemPool.createFrom(getMagicDb().getVariantCards().getAllCards(PaperCardPredicates.fromRules(CardRulesPredicates.IS_SCHEME)), PaperCard.class));
    private static final CardPoolCache brawlCommander = new CardPoolCache(() -> ItemPool.createFrom(getMagicDb().getCommonCards().getAllCards(getFormats().get("Brawl").getFilterPrinted().and(PaperCardPredicates.fromRules(CardRulesPredicates.CAN_BE_BRAWL_COMMANDER))), PaperCard.class));
    private static final CardPoolCache oathbreakerCommander = new CardPoolCache(() -> ItemPool.createFrom(getMagicDb().getCommonCards().getAllCards(PaperCardPredicates.fromRules(CardRulesPredicates.CAN_BE_OATHBREAKER.or(CardRulesPredicates.CAN_BE_SIGNATURE_SPELL))), PaperCard.class));
    private static final CardPoolCache tinyLeadersCommander = new CardPoolCache(() -> ItemPool.createFrom(getMagicDb().getCommonCards().getAllCards(PaperCardPredicates.fromRules(CardRulesPredicates.CAN_BE_TINY_LEADERS_COMMANDER)), PaperCard.class));
    private static final CardPoolCache duelCommanderCommander = new CardPoolCache(() -> ItemPool.createFrom(getMagicDb().getCommonCards().getAllCards(DeckFormat.DuelCommander.isLegalCommanderPredicate()), PaperCard.class));
    private static final CardPoolCache commanderPool = new CardPoolCache(() -> ItemPool.createFrom(getMagicDb().getCommonCards().getAllCards(PaperCardPredicates.CAN_BE_COMMANDER), PaperCard.class));
    private static final CardPoolCache avatarPool = new CardPoolCache(() -> ItemPool.createFrom(getMagicDb().getVariantCards().getAllCards(PaperCardPredicates.fromRules(CardRulesPredicates.IS_VANGUARD)), PaperCard.class));
    private static final CardPoolCache conspiracyPool = new CardPoolCache(() -> ItemPool.createFrom(getMagicDb().getVariantCards().getAllCards(PaperCardPredicates.fromRules(CardRulesPredicates.IS_CONSPIRACY)), PaperCard.class));
    private static final CardPoolCache dungeonPool = new CardPoolCache(() -> ItemPool.createFrom(getMagicDb().getVariantCards().getAllCards(PaperCardPredicates.fromRules(CardRulesPredicates.IS_DUNGEON)), PaperCard.class));
    private static final CardPoolCache attractionPool = new CardPoolCache(() -> ItemPool.createFrom(getMagicDb().getVariantCards().getAllCards(PaperCardPredicates.fromRules(CardRulesPredicates.IS_ATTRACTION)), PaperCard.class));
    private static final CardPoolCache contraptionPool = new CardPoolCache(() -> ItemPool.createFrom(getMagicDb().getVariantCards().getAllCards(PaperCardPredicates.fromRules(CardRulesPredicates.IS_CONTRAPTION)), PaperCard.class));
    private static final CardPoolCache stickerSheetPool = new CardPoolCache(() -> ItemPool.createFrom(getMagicDb().getVariantCards().getAllCards(PaperCardPredicates.fromRules(CardRulesPredicates.IS_STICKER_SHEET)), PaperCard.class));

    public static void initialize(final IProgressBar progressBar, Function<ForgePreferences, Void> adjustPrefs) {
        initialize(progressBar, adjustPrefs, true);
    }

    /**
     * With loadDeckGen false, the data card-based deck generation draws on is left for the caller to load later with
     * {@link #loadDeckGenMatrix()}, so starting up does not wait on it.
     */
    public static void initialize(final IProgressBar progressBar, Function<ForgePreferences, Void> adjustPrefs, final boolean loadDeckGen) {
        ImageKeys.initializeDirs(
            ForgeConstants.CACHE_CARD_PICS_DIR, ForgeConstants.CACHE_CARD_PICS_SUBDIR,
            ForgeConstants.CACHE_TOKEN_PICS_DIR, ForgeConstants.CACHE_ICON_PICS_DIR,
            ForgeConstants.CACHE_BOOSTER_PICS_DIR, ForgeConstants.CACHE_FATPACK_PICS_DIR,
            ForgeConstants.CACHE_BOOSTERBOX_PICS_DIR, ForgeConstants.CACHE_PRECON_PICS_DIR,
            ForgeConstants.CACHE_TOURNAMENTPACK_PICS_DIR);

        // Instantiate preferences: quest and regular
        // Preferences are initialized first so that the splash screen can be translated.
        try {
            if (adjustPrefs != null) {
                adjustPrefs.apply(getPreferences());
            }
            GamePlayerUtil.getGuiPlayer().setName(getPreferences().getPref(FPref.PLAYER_NAME));
        }
        catch (final Exception exn) {
            throw new RuntimeException(exn);
        }

        // Runs here because preferences must be loaded before MAX_LOG_FILES is readable
        ExceptionHandler.pruneForgeLogs(getPreferences().getPrefInt(FPref.MAX_LOG_FILES));

        Lang.createInstance(getPreferences().getPref(FPref.UI_LANGUAGE));
        Localizer.getInstance().initialize(getPreferences().getPref(FPref.UI_LANGUAGE), ForgeConstants.LANG_DIR);

        //the card, token and custom readers each report 0..total on their own, which made the bar fill up and start over.
        //Every restart is treated as the next stage of one overall run, weighted by its usual share of the work, and the bar only moves forward.
        final ProgressObserver progressBarBridge = (progressBar == null) ?
                ProgressObserver.emptyObserver : new ProgressObserver() {
            private final float[] stageWeights = {0.8f, 0.1f, 0.05f, 0.05f}; //cards, tokens, custom cards, custom tokens
            private int stage = 0;
            private float lastFraction = 0f, shown = 0f;
            private int lastPosted = -1; //the bar has few steps, so most reports change nothing and are not posted to the UI thread

            @Override
            public void setOperationName(final String name, final boolean usePercents) {
                FThreads.invokeInEdtLater(() -> {
                    progressBar.setDescription(name);
                    progressBar.setPercentMode(true);
                });
            }

            @Override
            public synchronized void report(final int current, final int total) {
                final float fraction = total <= 0 ? 0f : Math.min(1f, (float) current / total);
                if (fraction < lastFraction - 0.5f && stage < stageWeights.length - 1) {
                    stage++; //a new reader started counting again from the beginning
                }
                lastFraction = fraction;
                float base = 0f;
                for (int i = 0; i < stage; i++) {
                    base += stageWeights[i];
                }
                shown = Math.max(shown, base + stageWeights[stage] * fraction);
                final int value = Math.round(shown * progressCeiling);
                if (value != lastPosted) { //tens of thousands of cards report, only a few hundred bar steps are worth a UI post
                    lastPosted = value;
                    updateProgressBar(progressBar, value);
                }
            }
        };

        // if (new AutoUpdater(true).attemptToUpdate()) {}
        // Load types before loading cards
        loadDynamicGamedata();

        // Load card database
        // Custom cards and tokens always load eagerly: StaticData.attemptToLoadCard only
        // consults the main card reader, so a lazy custom reader would never be read.
        // NOTE: UNLESS PROVEN to work on mobile version with no hitches or bugs, don't remove this check.
        final boolean loadCardsLazily = GuiBase.isMobile() ? false : getPreferences().getPrefBoolean(FPref.LOAD_CARD_SCRIPTS_LAZILY);
        reader = new CardStorageReader(ForgeConstants.CARD_DATA_DIR, progressBarBridge,
                loadCardsLazily);
        tokenReader = new CardStorageReader(ForgeConstants.TOKEN_DATA_DIR, progressBarBridge,
                false);

        try {
           customReader  = new CardStorageReader(ForgeConstants.USER_CUSTOM_CARDS_DIR, progressBarBridge, false);
        } catch (Exception e) {
            customReader = null;
        }

        try {
            customTokenReader  = new CardStorageReader(ForgeConstants.USER_CUSTOM_TOKENS_DIR, progressBarBridge, false);
        } catch (Exception e) {
            customTokenReader = null;
        }

        // Do this first so PaperCards see the real preference
        CardTranslation.preloadTranslation(getPreferences().getPref(FPref.UI_LANGUAGE), ForgeConstants.LANG_DIR);

        // Create profile dirs if they don't already exist
        for (final String dname : ForgeConstants.PROFILE_DIRS) {
            final File path = new File(dname);
            if (path.isDirectory()) {
                // Already exists
                continue;
            }
            if (!path.mkdirs()) {
                throw new RuntimeException("cannot create profile directory: " + dname);
            }
        }

        ForgePreferences.DEV_MODE = getPreferences().getPrefBoolean(FPref.DEV_MODE_ENABLED);

        getMagicDb().setStandardPredicate(getFormats().getStandard().getFilterRules());
        getMagicDb().setPioneerPredicate(getFormats().getPioneer().getFilterRules());
        getMagicDb().setModernPredicate(getFormats().getModern().getFilterRules());
        getMagicDb().setCommanderPredicate(getFormats().get("Commander").getFilterRules());
        getMagicDb().setOathbreakerPredicate(getFormats().get("Oathbreaker").getFilterRules());
        getMagicDb().setBrawlPredicate(getFormats().get("Brawl").getFilterRules());
        GameFormat duelCommander = getFormats().get("Duel Commander");
        getMagicDb().setDuelCommanderPredicate(duelCommander.getFilterRules());
        // isLegalCommander never sees the paper-card filter, so a commander is checked against both lists here
        getMagicDb().setDuelCommanderCommanderPredicate(rules -> !duelCommander.getBannedCardNames().contains(rules.getName())
                && !duelCommander.getBannedAsCommanderCardNames().contains(rules.getName()));
        getMagicDb().setDuelCommanderCompanionPredicate(rules -> !duelCommander.getBannedAsCompanionCardNames().contains(rules.getName()));

        getMagicDb().setFilteredHandsEnabled(getPreferences().getPrefBoolean(FPref.FILTERED_HANDS));
        try {
            getMagicDb().setMulliganRule(MulliganDefs.MulliganRule.valueOf(getPreferences().getPref(FPref.MULLIGAN_RULE)));
        } catch(Exception e) {
            getMagicDb().setMulliganRule(MulliganDefs.MulliganRule.London);
        }

        Spell.setPerformanceMode(getPreferences().getPrefBoolean(FPref.PERFORMANCE_MODE));

        if (progressBar != null) {
            FThreads.invokeInEdtLater(() -> progressBar.setDescription(Localizer.getInstance().getMessage("splash.loading.decks")));
        }

        CardPreferences.load();
        DeckPreferences.load();
        ItemManagerConfig.load();

        // Preload AI profiles
        AiProfileUtil.loadAllProfiles(ForgeConstants.AI_PROFILE_DIR);

        // Card lists of the AI's combo logic: roles of cards, and the two card combos of Commander (the bracket list first)
        AiCardLists.configure(
                () -> forge.util.FileUtil.readFile(ForgeConstants.AI_CARD_ROLES_FILE),
                () -> forge.util.FileUtil.readFile(ForgeConstants.COMMANDER_BRACKET_COMBOS_FILE),
                () -> forge.util.FileUtil.readFile(ForgeConstants.AI_COMMANDER_COMBOS_FILE));
        // the combos of the Vintage, Legacy and Modern metagame, as data (ai-combos.txt)
        forge.ai.simulation.ComboCatalog.configure(() -> forge.util.FileUtil.readFile(ForgeConstants.AI_COMBOS_FILE));
        // decks built for the AI keep the AI:RemoveDeck:All cards that Flat MC plays, while it is on
        forge.card.CardAiHints.setKeptForFlatMc(name -> getPreferences().getPrefBoolean(FPref.MATCH_AI_FLAT_MONTE_CARLO)
                && AiCardLists.isFlatMcPlayable(name));
        AiProfileUtil.setAiSideboardingMode(AiProfileUtil.AISideboardingMode.normalizedValueOf(getPreferences().getPref(FPref.MATCH_AI_SIDEBOARDING_MODE)));

        // Generate Deck Gen matrix
        if (loadDeckGen && !loadCardsLazily) {
            loadDeckGenMatrix();
        }
    }

    //mobile lowers this to leave room on the bar for its own startup steps after the card databases are loaded
    public static volatile int progressCeiling = 1000;

    private static void updateProgressBar(IProgressBar progressBar, int value) {
        FThreads.invokeInEdtLater(() -> {
            progressBar.setMaximum(1000);
            progressBar.setValue(value);
        });
    }

    /** Loads the data card-based deck generation draws on, when the preference asks for it. Needs every card read. */
    public static synchronized void loadDeckGenMatrix() {
        if (deckGenMatrixLoaded || !getPreferences().getPrefBoolean(FPref.DECKGEN_CARDBASED)) {
            return;
        }
        final boolean commanderLoaded = CardRelationMatrixGenerator.initialize();
        final boolean archetypesLoaded = CardArchetypeLDAGenerator.initialize();
        // Set last, so a thread that sees it also sees the data
        deckGenMatrixLoaded = commanderLoaded && archetypesLoaded;
    }

    private static volatile boolean deckGenMatrixLoaded = false;

    public static boolean isdeckGenMatrixLoaded(){
        return deckGenMatrixLoaded;
    }

    public static QuestController getQuest() {
        return quest.get();
    }

    public static ConquestController getConquest() {
        return conquest.get();
    }

    public static ItemPool<PaperCard> getAllCards() {
        return allCards.get();
    }

    public static ItemPool<PaperCard> getArchenemyCards() {
        return archenemyCards.get();
    }

    public static ItemPool<PaperCard> getPlanechaseCards() {
        return planechaseCards.get();
    }

    public static ItemPool<PaperCard> getBrawlCommander() {
        return brawlCommander.get();
    }

    public static ItemPool<PaperCard> getOathbreakerCommander() {
        return oathbreakerCommander.get();
    }

    public static ItemPool<PaperCard> getTinyLeadersCommander() {
        return tinyLeadersCommander.get();
    }

    public static ItemPool<PaperCard> getDuelCommanderCommander() {
        return duelCommanderCommander.get();
    }

    public static ItemPool<PaperCard> getCommanderPool() {
        return commanderPool.get();
    }

    public static ItemPool<PaperCard> getAvatarPool() {
        return avatarPool.get();
    }

    public static ItemPool<PaperCard> getConspiracyPool() {
        return conspiracyPool.get();
    }

    public static ItemPool<PaperCard> getDungeonPool() {
        return dungeonPool.get();
    }

    public static ItemPool<PaperCard> getAttractionPool() {
        return attractionPool.get();
    }

    public static ItemPool<PaperCard> getContraptionPool() {
        return contraptionPool.get();
    }

    public static ItemPool<PaperCard> getStickerSheetPool() {
        return stickerSheetPool.get();
    }

    private static boolean keywordsLoaded = false;
    private static boolean countersLoaded = false;

    /**
     * Load dynamic gamedata.
     */
    public static void loadDynamicGamedata() {
        if (!CardType.Constant.LOADED.isSet()) {

            final Map<String, List<String>> contents = FileSection.parseSections(FileUtil.readFile(ForgeConstants.TYPE_LIST_FILE));

            for (String sectionName: contents.keySet()) {
                CardType.Helper.parseTypes(sectionName, contents.get(sectionName));
            }

            CardType.Constant.LOADED.set();
        }
        if (!countersLoaded) {
            final Map<String, List<String>> contents = FileSection.parseSections(FileUtil.readFile(ForgeConstants.COUNTER_LIST_FILE));
            for (String sectionName: contents.keySet()) {
                CounterListType.parseTypes(CounterAiCategory.valueOf(sectionName), contents.get(sectionName));
            }
            countersLoaded = true;
        }

        if (!keywordsLoaded) {
            final List<String> nskwListFile = FileUtil.readFile(ForgeConstants.KEYWORD_LIST_FILE);

            if (nskwListFile.size() > 1) {
                for (final String s : nskwListFile) {
                    if (s.length() > 1) {
                        CardUtil.NON_STACKING_LIST.add(s);
                    }
                }
            }
            keywordsLoaded = true;
        }
    }

    public static StaticData getMagicDb() {
        return magicDb.get();
    }

    public static ForgePreferences getPreferences() {
        return preferences.get();
    }
    public static ForgeNetPreferences getNetPreferences() {
        return netPreferences.get();
    }
    public static QuestPreferences getQuestPreferences() {
        return questPreferences.get();
    }
    public static ConquestPreferences getConquestPreferences() {
        return conquestPreferences.get();
    }

    public static AchievementCollection getAchievements(GameType gameType) {
        // Translate gameType to appropriate type if needed
        return switch (gameType) {
            case Constructed, Draft, Sealed, Quest, PlanarConquest, Puzzle, Adventure, RogueCommander ->
                    achievements.get().get(gameType);
            case AdventureEvent -> achievements.get().get(GameType.Adventure);
            case QuestDraft -> achievements.get().get(GameType.Quest);
            default -> achievements.get().get(GameType.Constructed);
        };
    }

    public static IStorage<CardBlock> getBlocks() {
        return blocks.get();
    }

    public static GauntletData getGauntletData() {
        return gauntletData;
    }

    public static void setGauntletData(final GauntletData data0) {
        gauntletData = data0;
    }

    public static LimitedMatch getLimitedMatch() {
        return limitedMatch.get();
    }

    public static CardCollections getDecks() {
        return decks.get();
    }

    public static IStorage<ConquestPlane> getPlanes() {
        return planes.get();
    }

    public static IStorage<QuestWorld> getWorlds() {
        return worlds.get();
    }

    public static GameFormat.Collection getFormats() {
        return formats.get();
    }

    /** Entries in the user's copy of a block data file are added to the stock ones and replace those with the same key. */
    private static <T> IStorage<T> loadWithUserFile(final String name, final String fileName, final Function<String, IItemReader<T>> reader) {
        final Map<String, T> items = reader.apply(ForgeConstants.BLOCK_DATA_DIR + fileName).readAll();
        final String userFile = ForgeConstants.USER_CUSTOM_BLOCK_DATA_DIR + fileName;
        try {
            items.putAll(reader.apply(userFile).readAll());
        } catch (final RuntimeException ex) {
            System.err.println("Could not load " + userFile);
            ex.printStackTrace();
        }
        return new StorageBase<>(name, ForgeConstants.BLOCK_DATA_DIR + fileName, items);
    }

    public static IStorage<CardBlock> getFantasyBlocks() {
        return fantasyBlocks.get();
    }

    public static IStorage<ThemedChaosDraft> getThemedChaosDrafts() {
        return themedChaosDrafts.get();
    }

    private static final class CardPoolCache implements Supplier<ItemPool<PaperCard>> {
        private final Supplier<ItemPool<PaperCard>> source;
        private volatile ItemPool<PaperCard> pool;

        CardPoolCache(Supplier<ItemPool<PaperCard>> source) {
            this.source = source;
            cardPools.add(this);
        }

        @Override
        public ItemPool<PaperCard> get() {
            ItemPool<PaperCard> result = pool;
            if (result == null) {
                synchronized (this) {
                    if (pool == null)
                        pool = source.get();
                    result = pool;
                }
            }
            return result;
        }

        void reset() {
            pool = null;
        }
    }
}
