/*
 * Forge: Play Magic: the Gathering.
 * Copyright (C) 2011  Nate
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
package forge.gamemodes.quest;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.google.common.collect.Iterables;
import com.google.common.eventbus.Subscribe;

import forge.card.CardEdition;
import forge.card.CardRulesPredicates;
import forge.deck.Deck;
import forge.deck.DeckGroup;
import forge.deck.io.DeckSerializer;
import forge.game.Game;
import forge.game.GameFormat;
import forge.game.event.GameEvent;
import forge.game.event.GameEventMulligan;
import forge.game.player.Player;
import forge.gamemodes.quest.bazaar.QuestBazaarManager;
import forge.gamemodes.quest.bazaar.QuestItemType;
import forge.gamemodes.quest.bazaar.QuestPetStorage;
import forge.gamemodes.quest.data.DeckConstructionRules;
import forge.gamemodes.quest.data.GameFormatQuest;
import forge.gamemodes.quest.data.QuestAchievements;
import forge.gamemodes.quest.data.QuestAssets;
import forge.gamemodes.quest.data.QuestData;
import forge.gamemodes.quest.data.QuestPreferences.DifficultyPrefs;
import forge.gamemodes.quest.data.QuestPreferences.QPref;
import forge.gamemodes.quest.data.StarRating;
import forge.gamemodes.quest.io.QuestChallengeReader;
import forge.gamemodes.quest.io.QuestDataIO;
import forge.item.PaperCard;
import forge.item.PaperCardPredicates;
import forge.item.PreconDeck;
import forge.localinstance.properties.ForgeConstants;
import forge.model.FModel;
import forge.player.GamePlayerUtil;
import forge.util.Localizer;
import forge.util.storage.IStorage;
import forge.util.storage.StorageBase;

/**
 * TODO: Write javadoc for this type.
 *
 */
public class QuestController {
    /** Sets too powerful to choose for a new quest. They can be unlocked later for a high price. */
    public static final List<String> UNSELECTABLE_SETS = List.of("LEA", "LEB", "MBP", "VAN", "PMOA", "ARC", "PC2");

    private Game activeGame;
    private QuestData model;

    private QuestUtilCards myCards;

    private GameFormatQuest questFormat;

    private QuestEvent currentEvent;

    private transient IStorage<Deck> decks;

    private IQuestEventDuelManager duelManager = null;
    private IStorage<QuestEventChallenge> allChallenges = null;

    private QuestBazaarManager bazaar = null;
    private QuestPetStorage pets = null;

    private static IStorage<PreconDeck> preconManager = null;
    private static IStorage<PreconDeck> commanderPrecons = null;
    private static final Map<PreconDeck, Deck> selectorDecks = new IdentityHashMap<>();
    private static IStorage<PreconDeck> commanderShopPrecons = null;

    private transient IStorage<DeckGroup> draftDecks;

    public static final String[] RANK_TITLES = new String[] { "Level 0 - Confused Wizard", "Level 1 - Mana Mage",
            "Level 2 - Death by Megrim", "Level 3 - Shattered the Competition", "Level 4 - Black Knighted",
            "Level 5 - Shockingly Good", "Level 6 - Regressed into Timmy", "Level 7 - Loves Blue Control",
            "Level 8 - Immobilized by Fear", "Level 9 - Lands = Friends", "Level 10 - Forging new paths",
            "Level 11 - Infect-o-tron", "Level 12 - Great Balls of Fire", "Level 13 - Artifact Schmartifact",
            "Level 14 - Mike Mulligan's The Name", "Level 15 - Fresh Air: Good For The Health",
            "Level 16 - In It For The Love", "Level 17 - Sticks, Stones, Bones", "Level 18 - Credits For Breakfast",
            "Level 19 - Millasaurus", "Level 20 - One-turn Wonder", "Teaching Gandalf a Lesson",
            "What Do You Do With The Other Hand?", "Freelance Sorcerer, Works Weekends",
            "Should We Hire Commentators?", "Saltblasted For Your Talent", "Serra Angel Is Your Girlfriend", };

    public static final int MAX_PET_SLOTS = 2;

    public QuestController() {}

    public Predicate<PaperCard> isVariantAllowed = PaperCardPredicates.fromRules(CardRulesPredicates.IS_ATTRACTION
            .or(CardRulesPredicates.IS_STICKER_SHEET).or(CardRulesPredicates.IS_CONTRAPTION));

    public Stream<PaperCard> getAllAllowedCards() {
        Stream<PaperCard> common = FModel.getMagicDb().getCommonCards().streamAllCards();
        Stream<PaperCard> variantCards = FModel.getMagicDb().getVariantCards().streamAllCards().filter(isVariantAllowed);;
        return Stream.concat(common, variantCards);
    }

    /**
     *
     * TODO: Write javadoc for this method.
     * @param slot &emsp; int
     * @param name &emsp; String
     */
    public void selectPet(Integer slot, String name) {
        if (this.model != null) {
            this.model.getPetSlots().put(slot, name);
        }
    }

    public void setMatchLength(String len) {
        if (this.model != null) {
            this.model.setMatchLength(Integer.parseInt(len));
        }
    }
    public int getMatchLength() {
        return this.model == null ? 3 : this.model.getMatchLength();
    }

    /**
     *
     * @param slot &emsp; int
     * @return String
     */
    public String getSelectedPet(Integer slot) {
        return this.model == null ? null : this.model.getPetSlots().get(slot);
    }

    // Cards - class uses data from here
    /**
     * Gets the cards.
     *
     * @return the cards
     */
    public QuestUtilCards getCards() {
        return this.myCards;
    }

    // Set the card's custom rating to N stars
    public void setRating(String name, String edition, int n) {
        StarRating r = new StarRating();
        r.Name = name;
        r.Edition = edition;
        for (int i = 0; i < 6; i++) {
            r.rating = i;
            model.Ratings.remove(r);
        }

        r.rating = n;
        if (n != 0) {
            model.Ratings.add(r);
        }
    }

    /**
     * Gets the my decks.
     *
     * @return the myDecks
     */
    public IStorage<Deck> getMyDecks() {
        return this.decks;
    }

    public IStorage<DeckGroup> getDraftDecks() {
        if (draftDecks == null) {
            draftDecks = new QuestDeckGroupMap(new HashMap<>());
        }
        final QuestAchievements achievements = this.getAchievements();
        if (achievements != null && (achievements.getCurrentDraftIndex() == -1 || achievements.getCurrentDraft() == null)) {
            draftDecks.delete(QuestEventDraft.DECK_NAME);
        }
        return draftDecks;
    }

    /**
     * Gets the current format if any.
     *
     * @return GameFormatQuest, the game format (if persistent).
     */
    public GameFormatQuest getFormat() {
        return getWorldFormat() == null ? this.questFormat : getWorldFormat();
    }

    /**
     * Gets the custom format for the main world, if any.
     */
    public GameFormatQuest getMainFormat() {
        return this.questFormat;
    }

    /**
     * Gets the current event.
     *
     * @return the current event
     */
    public QuestEvent getCurrentEvent() {
        return this.currentEvent;
    }

    /**
     * Sets the current event.
     *
     * @param currentEvent the new current event
     */
    public void setCurrentEvent(final QuestEvent currentEvent) {
        this.currentEvent = currentEvent;
    }

    public static IStorage<PreconDeck> getPrecons() {
        if (null == preconManager) {
            // read with a special class, that will fill sell rules as it processes each PreconDeck
            preconManager = new StorageBase<>("Quest shop decks", new PreconDeck.Reader(new File(ForgeConstants.QUEST_PRECON_DIR)) {
                @Override
                protected PreconDeck getPreconDeckFromSections(Map<String, List<String>> sections) {
                    PreconDeck result = super.getPreconDeckFromSections(sections);
                    preconDeals.put(result, new SellRules(sections.get("shop")));
                    return result;
                }
            });
        }
        return preconManager;
    }

    /** All commander precons. The same read builds the normal deck selectors' decks, so the folder is read once. */
    public static IStorage<PreconDeck> getCommanderPrecons() {
        if (null == commanderPrecons) {
            commanderPrecons = new StorageBase<>("Commander Precon decks", new PreconDeck.Reader(new File(ForgeConstants.COMMANDER_PRECON_DIR)) {
                @Override
                protected PreconDeck read(final File file) {
                    final PreconDeck result = super.read(file);
                    // deck lists fall back to this date when the file names no release
                    selectorDecks.get(result).setLastModified(file.lastModified());
                    return result;
                }

                @Override
                protected PreconDeck getPreconDeckFromSections(Map<String, List<String>> sections) {
                    PreconDeck result = super.getPreconDeckFromSections(sections);
                    // the lobby writes sleeves and variant sections into the deck it is given,
                    // so the deck selectors get their own deck, built from the same text
                    selectorDecks.put(result, DeckSerializer.fromSections(sections));
                    if (sections.containsKey("shop")) {
                        preconDeals.put(result, new SellRules(sections.get("shop")));
                    }
                    return result;
                }
            });
        }
        return commanderPrecons;
    }

    /** The deck the normal deck selectors show for a commander precon. */
    public static Deck getCommanderPreconSelectorDeck(final PreconDeck precon) {
        return selectorDecks.get(precon);
    }

    public static IStorage<PreconDeck> getCommanderShopPrecons() {
        if (null == commanderShopPrecons) {
            // the folder also holds commander precons the quest shop does not sell
            final Map<String, PreconDeck> shopDecks = new TreeMap<>();
            final IStorage<PreconDeck> precons = getCommanderPrecons();
            for (final String key : precons.getItemNames()) {
                final PreconDeck precon = precons.get(key);
                if (preconDeals.containsKey(precon)) {
                    shopDecks.put(key, precon);
                }
            }
            commanderShopPrecons = new StorageBase<>("Quest shop commander decks", ForgeConstants.COMMANDER_PRECON_DIR, shopDecks);
        }
        return commanderShopPrecons;
    }

    public static Iterable<PreconDeck> getAllShopPrecons() {
        return Iterables.concat(getPrecons(), getCommanderShopPrecons());
    }

    /** The precons a new quest can start with. */
    public static Iterable<PreconDeck> getStartingPrecons() {
        return Iterables.filter(getAllShopPrecons(), deck -> getPreconDeals(deck).getMinWins() <= 0);
    }

    public static PreconDeck getShopPrecon(final String name) {
        final PreconDeck precon = getPrecons().get(name);
        if (precon != null) {
            return precon;
        }
        final PreconDeck commanderPrecon = getCommanderShopPrecons().get(name);
        if (commanderPrecon != null) {
            return commanderPrecon;
        }
        // older saves name commander precons without the " [SET] [YEAR]" suffix
        final String prefix = name + " [";
        return getCommanderShopPrecons().find(d -> d.getName().startsWith(prefix));
    }
    // keyed by the deck itself, so a quest precon and a commander precon that share a name keep their own rules
    private final static Map<PreconDeck, SellRules> preconDeals = new IdentityHashMap<>();
    public static SellRules getPreconDeals(PreconDeck deck) {
        return preconDeals.get(deck);
    }

    /** The quest that is loaded, or null. */
    public QuestData getLoadedQuest() {
        return model;
    }

    /**
     * TODO: Write javadoc for this method.
     *
     * @param selectedQuest the selected quest
     */
    public void load(final QuestData selectedQuest) {
        this.model = selectedQuest;
        // These are helper classes that hold no data.
        this.decks = this.model == null ? null : this.model.getAssets().getDeckStorage();
        this.myCards = this.model == null ? null : new QuestUtilCards(this);
        this.questFormat = this.model == null ? null : this.model.getFormat();
        this.currentEvent = null;

        this.draftDecks = this.model == null ? null : this.model.getAssets().getDraftDeckStorage();

        this.resetDuelsManager();
        this.resetChallengesManager();
        this.getDuelsManager().randomizeOpponents();
    }

    /** Reads every saved quest that can be read, by file name. */
    public Map<String, QuestData> readSaves() {
        final Map<String, QuestData> saves = new HashMap<>();
        for (final File file : new File(ForgeConstants.QUEST_SAVE_DIR).listFiles((dir, name) -> name.endsWith(".dat"))) {
            // A match being played reports to the loaded quest, so a fresh copy from its file must not replace it
            if (this.model != null && file.getName().equals(this.model.getName() + ".dat")) {
                saves.put(file.getName(), this.model);
                continue;
            }
            try {
                saves.put(file.getName(), QuestDataIO.loadData(file));
            } catch (final IOException ex) {
                ex.printStackTrace();
                System.err.printf("Error loading quest data (%s).. skipping for now..%n", file.getName());
            }
        }
        return saves;
    }

    /**
     * TODO: Write javadoc for this method.
     */
    public void save() {
        if (this.model != null) {
            this.model.saveData();
        }
    }

    /**
     * Starts a quest, saves it and makes it the current one. A world with a format of its own starts from that format, not the chosen pool.
     *
     * @param name the name
     * @param difficulty
     *      the difficulty
     * @param mode the mode
     * @param prizesFromPool
     *      whether the starting pool's sets are the prizes; formatPrizes is then ignored
     * @param formatPrizes
     *          prize boosters format
     * @param allowSetUnlocks
     *      allow unlocking of sets
     * @param startingCards
     *      the starting deck
     * @param formatStartingPool
     *      format used for the starting pool
     * @param startingWorld
     *      starting world
     * @param userPrefs
     *      user preferences
     * @return whether the player's exclusions left cards out of the starting deck, for the caller to say so
     */
    public boolean newGame(final String name, final int difficulty, final QuestMode mode,
            final boolean prizesFromPool, final GameFormat formatPrizes, final boolean allowSetUnlocks,
            final Deck startingCards, final GameFormat formatStartingPool,
            final String startingWorld, final StartingPoolPreferences userPrefs,
            DeckConstructionRules dcr) {
        final QuestWorld world = FModel.getWorlds().get(startingWorld);
        final GameFormat worldFormat = world == null ? null : world.getFormat();
        final Deck startingDeck = worldFormat == null ? startingCards : null;
        final GameFormat startingFormat = worldFormat == null ? formatStartingPool : worldFormat;
        final GameFormat poolFormat = startingDeck == null ? startingFormat : getFormatOf(startingDeck);
        this.load(new QuestData(name, difficulty, mode, prizesFromPool ? poolFormat : formatPrizes, allowSetUnlocks, startingWorld, dcr)); // pass awards and unlocks here

        boolean startingDeckChanged = false;
        if (startingDeck != null) {
            startingDeckChanged = QuestUtilCards.hasHiddenCards(startingDeck);
            this.myCards.addDeck(startingDeck);
        } else {
            this.myCards.setupNewGameCardPool(startingFormat, difficulty, userPrefs);
        }

        this.getAssets().setCredits(FModel.getQuestPreferences().getPrefInt(DifficultyPrefs.STARTING_CREDITS, difficulty));

        // Reset starting cards here.
        this.myCards.resetNewList();
        save();
        this.model.setAsCurrent();
        return startingDeckChanged;
    }

    private static GameFormat getFormatOf(final Deck deck) {
        final Set<String> sets = new HashSet<>();
        for (final Map.Entry<PaperCard, Integer> entry : deck.getAllCardsInASinglePool()) {
            sets.add(entry.getKey().getEdition());
        }
        return new GameFormat(Localizer.getInstance().getMessage("lblFromDeck"), sets, null);
    }

    /**
     * Gets the rank.
     *
     * @return the rank
     */
    public String getRank() {
        return getRank(getLevel());
    }
    public String getRank(int level) {
        if (level >= RANK_TITLES.length) {
            level = RANK_TITLES.length - 1;
        }
        return RANK_TITLES[level];
    }

    public int getLevel() {
        return this.model.getAchievements().getLevel();
    }

    /**
     * TODO: Write javadoc for this method.
     *
     * @return the assets
     */
    public QuestAssets getAssets() {
        return this.model == null ? null : this.model.getAssets();
    }

    /**
     * Gets the QuestWorld, if any.
     *
     * @return QuestWorld or null, if using regular duels and challenges.
     */
    public QuestWorld getWorld() {
        return this.model == null || this.model.getWorldId() == null ? null : FModel.getWorlds().get(this.model.getWorldId());
    }

    /**
     * Sets a new QuestWorld.
     *
     * @param newWorld
     *      string, the new world id
     */
    public void setWorld(final QuestWorld newWorld) {
        if (this.model == null) {
            return;
        }

        this.model.setWorldId(newWorld == null ? null : newWorld.getName());
    }

    /**
     * Gets the QuestWorld Format, if any.
     *
     * @return GameFormatQuest or null.
     */
    public GameFormatQuest getWorldFormat() {
        if (this.model == null || this.model.getWorldId() == null) {
            return null;
        }

        final QuestWorld curQw = FModel.getWorlds().get(this.model.getWorldId());

        if (curQw == null) {
            return null;
        }

        return curQw.getFormat();
    }

    /**
     * TODO: Write javadoc for this method.
     *
     * @return the name
     */
    public String getName() {
        return this.model == null ? null : this.model.getName();
    }

    /**
     * TODO: Write javadoc for this method.
     *
     * @return the achievements
     */
    public QuestAchievements getAchievements() {
        return this.model == null ? null : this.model.getAchievements();
    }

    /**
     * TODO: Write javadoc for this method.
     *
     * @return the mode
     */
    public QuestMode getMode() {
        return this.model.getMode();
    }

    /**
     * Gets the bazaar.
     *
     * @return the bazaar
     */
    public final QuestBazaarManager getBazaar() {
        if (null == this.bazaar) {
            this.bazaar = new QuestBazaarManager(new File(ForgeConstants.BAZAAR_INDEX_FILE));
        }
        return this.bazaar;
    }

    /**
     * Gets the event manager.
     *
     * @return the event manager
     */
    public IQuestEventDuelManager getDuelsManager() {
        if (this.duelManager == null) {
            resetDuelsManager();
        }
        return this.duelManager;
    }

    /**
     *
     * TODO: Write javadoc for this method.
     * @return QuestEventManager
     */
    public IStorage<QuestEventChallenge> getChallenges() {
        if (this.allChallenges == null) {
            resetChallengesManager();
        }
        return this.allChallenges;
    }

    /**
     *
     * Reset the duels manager.
     */
    public void resetDuelsManager() {
        QuestWorld world = getWorld();
        String path = ForgeConstants.DEFAULT_CHALLENGES_DIR;

        //Use a variant specialized duel manager if this is a variant quest
        if (FModel.getQuest() != null && FModel.getQuest().getDeckConstructionRules() != null) {
            switch (FModel.getQuest().getDeckConstructionRules()) {
                case Default: break;
                case Commander: this.duelManager = new QuestEventCommanderDuelManager(); return;
            }
        }

        if (world != null) {
            if (world.getName().equals(QuestWorld.STANDARDWORLDNAME)) {
                this.duelManager = new QuestEventLDADuelManager(FModel.getFormats().getStandard());
            } else if (world.getName().equals(QuestWorld.PIONEERWORLDNAME)) {
                this.duelManager = new QuestEventLDADuelManager(FModel.getFormats().getPioneer());
            }else if (world.getName().equals(QuestWorld.MODERNWORLDNAME)) {
                this.duelManager = new QuestEventLDADuelManager(FModel.getFormats().getModern());
            }else if (world.isCustom()) {
                path = world.getDuelsDir() == null ? ForgeConstants.DEFAULT_DUELS_DIR : ForgeConstants.USER_QUEST_WORLD_DIR + world.getDuelsDir();
                this.duelManager = new QuestEventDuelManager(new File(path));
            } else {
                path = world.getDuelsDir() == null ? ForgeConstants.DEFAULT_DUELS_DIR : ForgeConstants.QUEST_WORLD_DIR + world.getDuelsDir();
                if(QuestWorld.MAINWORLDNAME.equals(world.getName())) {
                    this.duelManager = new MainWorldEventDuelManager(new File(path));                    
                } else {
                    this.duelManager = new QuestEventDuelManager(new File(path));                                
                }
            }
        } else {
            this.duelManager = new QuestEventDuelManager(new File(path));            
        }
    }

    public HashSet<StarRating> GetRating() {
        if (model == null) return null;
        return model.Ratings;
    }

    /**
     *
     * Reset the challenges manager.
     */
    public void resetChallengesManager() {
        QuestWorld world = getWorld();
        String path = ForgeConstants.DEFAULT_CHALLENGES_DIR;

        if (world != null) {
            if (world.getName().equals(QuestWorld.STANDARDWORLDNAME)) {
                QuestChallengeGenerator gen = new QuestChallengeGenerator(FModel.getFormats().getStandard());
                allChallenges = gen.generateChallenges();
                return;
            }else if (world.getName().equals(QuestWorld.STANDARDWORLDNAME)) {
                QuestChallengeGenerator gen = new QuestChallengeGenerator(FModel.getFormats().getModern());
                allChallenges = gen.generateChallenges();
                return;
            } else if (world.isCustom()) {
                path = world.getChallengesDir() == null ? ForgeConstants.DEFAULT_CHALLENGES_DIR : ForgeConstants.USER_QUEST_WORLD_DIR + world.getChallengesDir();
            } else {
                path = world.getChallengesDir() == null ? ForgeConstants.DEFAULT_CHALLENGES_DIR : ForgeConstants.QUEST_WORLD_DIR + world.getChallengesDir();
            }
        }

        this.allChallenges = new StorageBase<>("Quest Challenges", new QuestChallengeReader(new File(path)));
    }

    /**
     *
     * TODO: Write javadoc for this method.
     * @return QuestPetStorage
     */
    public QuestPetStorage getPetsStorage() {
        if (this.pets == null) {
            this.pets = new QuestPetStorage(new File(ForgeConstants.BAZAAR_INDEX_FILE));
        }

        return this.pets;
    }

    /**
     * Quest format has unlockable sets available at the moment.
     * @return int number of unlockable sets.
     */
    public int getUnlocksTokens() {
        if (this.questFormat == null || !this.questFormat.canUnlockSets()) {
            return 0;
        }

        final int wins = this.model.getAchievements().getWin();

        int cntLocked = this.questFormat.getLockedSets().size();
        int unlocksAvaliable = wins / FModel.getQuestPreferences().getPrefInt(QPref.WINS_UNLOCK_SET);
        int unlocksSpent = this.questFormat.getUnlocksUsed();

        return unlocksAvaliable > unlocksSpent ? Math.min(unlocksAvaliable - unlocksSpent, cntLocked) : 0;
    }

    /** Whether the player may unlock a set now. A world with a format of its own has none to unlock. */
    public boolean canUnlockSets() {
        return getUnlocksTokens() > 0 && getWorldFormat() == null;
    }

    /** The match lengths the player may choose: best of 3, and those that charms add. */
    public List<Integer> getMatchLengths() {
        final List<Integer> lengths = new ArrayList<>();
        if (getAssets().hasItem(QuestItemType.CHARM_VIM)) {
            lengths.add(1);
        }
        lengths.add(3);
        if (getAssets().hasItem(QuestItemType.CHARM)) {
            lengths.add(5);
        }
        return lengths;
    }

    public void setActiveGame(Game game) {
        this.activeGame = game;
    }

    @Subscribe
    public void receiveGameEvent(GameEvent ev) { // Receives events only during quest games
        if (ev instanceof GameEventMulligan mev && activeGame != null) {
            // First mulligan is free
            Player player = activeGame.getPlayer(mev.player());
            if (player != null && player.getLobbyPlayer().equals(GamePlayerUtil.getGuiPlayer())
                    && getAssets().hasItem(QuestItemType.SLEIGHT) && player.getStats().getMulliganCount() < 7) {
                player.drawCard();
            }
        }
    }

    public int getTurnsToUnlockChallenge() {
    	int turns = FModel.getQuestPreferences().getPrefInt(QPref.WINS_NEW_CHALLENGE);

        if (FModel.getQuest().getAssets().hasItem(QuestItemType.ZEPPELIN)) {
        	turns -= 2;
        }
        // User may have MAP and ZEPPELIN, so MAP must be tested second.
        else if (FModel.getQuest().getAssets().hasItem(QuestItemType.MAP)) {
        	turns -= 1;
        }

        return Math.max(turns, 1);
    }

    /** How many challenges may be on offer at once. */
    public int getMaxChallenges() {
        return Math.min(5, getAchievements().getWin() / getTurnsToUnlockChallenge() - getAchievements().getChallengesPlayed());
    }

    /** Whether the zeppelin was launched since the last match. The end of a match resets it. */
    public boolean isZeppelinLaunched() {
        return getAssets().getItemLevel(QuestItemType.ZEPPELIN) == 2;
    }

    /** Clears the challenges on offer, so that new ones are drawn. It works once between two matches. */
    public void launchZeppelin() {
        if (getAssets().hasItem(QuestItemType.ZEPPELIN) && !isZeppelinLaunched()) {
            getAchievements().setCurrentChallenges(null);
            getAssets().setItemLevel(QuestItemType.ZEPPELIN, 2);
        }
    }

    public final void regenerateChallenges() {
        final QuestAchievements achievements = model.getAchievements();
        final List<String> unlockedChallengeIds = new ArrayList<>();
        final List<String> availableChallengeIds = achievements.getCurrentChallenges();

        // clean up challenges potentially coming over from a different quest world
        List<String> nonExistentIds = new ArrayList<>();
        for (String cid : availableChallengeIds) {
            if (this.getChallenges().get(cid) == null) {
                System.out.println("Warning: removing a challenge that does not exist in the current quest world: " + cid);
                nonExistentIds.add(cid);
            }
        }
        availableChallengeIds.removeAll(nonExistentIds);

        int maxChallenges = getMaxChallenges();

        // Generate IDs as needed.
        if (achievements.getCurrentChallenges().size() < maxChallenges) {
            for (final QuestEventChallenge qc : allChallenges) {
                if (qc.getWinsReqd() > achievements.getWin()) {
                    continue;
                }
                if (!qc.isRepeatable() && achievements.getLockedChallenges().contains(qc.getId())) {
                    continue;
                }
                if (!availableChallengeIds.contains(qc.getId())) {
                    unlockedChallengeIds.add(qc.getId());
                }
            }

            Collections.shuffle(unlockedChallengeIds);

            maxChallenges = Math.min(maxChallenges, unlockedChallengeIds.size());

            for (int i = availableChallengeIds.size(); i < maxChallenges; i++) {
                availableChallengeIds.add(unlockedChallengeIds.get(i));
            }
        }

        achievements.setCurrentChallenges(availableChallengeIds);
        save();
    }

    public CardEdition getDefaultLandSet() {
        List<CardEdition> availableEditions = getAvailableLandSets();

        CardEdition randomLandSet = CardEdition.Predicates.getRandomSetWithAllBasicLands(availableEditions);
        return randomLandSet == null ? FModel.getMagicDb().getEditions().get("ZEN") : randomLandSet;
    }

    public List<CardEdition> getAvailableLandSets() {
        Collection<String> availableEditionCodes = questFormat != null ? questFormat.getAllowedSetCodes() : FModel.getMagicDb().getEditions().getItemNames();
        CardEdition.Collection editions = FModel.getMagicDb().getEditions();
        return availableEditionCodes.stream()
                .map(editions::get)
                .filter(CardEdition::hasBasicLands)
                .collect(Collectors.toList());
    }

    public String getCurrentDeck() {
        return model.currentDeck;
    }

    public void setCurrentDeck(String s) {
        model.currentDeck = s;
    }

    public DeckConstructionRules getDeckConstructionRules() {
        if (model == null) {
            return null;
        }
        return model.deckConstructionRules;
    }
}
