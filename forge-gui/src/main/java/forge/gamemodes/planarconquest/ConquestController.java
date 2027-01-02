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
package forge.gamemodes.planarconquest;

import forge.LobbyPlayer;
import forge.card.CardType;
import forge.deck.CardPool;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.deck.io.DeckStorage;
import forge.game.GameRules;
import forge.game.GameType;
import forge.game.GameView;
import forge.game.player.RegisteredPlayer;
import forge.gamemodes.match.HostedMatch;
import forge.gamemodes.match.PreparedMatch;
import forge.gamemodes.planarconquest.ConquestEvent.ChaosWheelOutcome;
import forge.gamemodes.planarconquest.ConquestEvent.ConquestEventRecord;
import forge.gamemodes.planarconquest.ConquestPreferences.CQPref;
import forge.gamemodes.planarconquest.ConquestRewardStep.Kind;
import forge.gamemodes.quest.BoosterUtils;
import forge.gui.FThreads;
import forge.gui.GuiBase;
import forge.gui.interfaces.IButton;
import forge.gui.interfaces.IGuiGame;
import forge.gui.interfaces.IWinLoseView;
import forge.item.PaperCard;
import forge.localinstance.properties.ForgeConstants;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.player.GamePlayerUtil;
import forge.player.LobbyPlayerHuman;
import forge.util.Aggregates;
import forge.util.FileUtil;
import forge.util.storage.IStorage;
import forge.util.storage.StorageImmediatelySerialized;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

public class ConquestController {
    private ConquestData model;
    private IStorage<Deck> decks;
    private ConquestBattle activeBattle;
    private LobbyPlayerHuman humanPlayer;

    public ConquestController() {
    }

    public ConquestData getModel() {
        return model;
    }
    public void setModel(final ConquestData model0) {
        model = model0;
        if (model == null) {
            decks = null;
            return;
        }

        File decksDir = new File(model.getDirectory(), "decks");
        FileUtil.ensureDirectoryExists(decksDir);
        DeckStorage storage = new DeckStorage(decksDir, ForgeConstants.CONQUEST_SAVE_DIR);
        decks = new StorageImmediatelySerialized<>(model.getName() + " decks", storage);
    }

    public IStorage<Deck> getDecks() {
        return decks;
    }

    public static List<ConquestData> listSaves() {
        final List<ConquestData> saves = new ArrayList<>();
        final File[] files = new File(ForgeConstants.CONQUEST_SAVE_DIR).listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isDirectory()) {
                    saves.add(new ConquestData(f));
                }
            }
        }
        return saves;
    }

    public void create(String name, ConquestPlane plane, PaperCard planeswalker, PaperCard commander) {
        setModel(new ConquestData(name, plane, planeswalker, commander));
        decks.add(model.getSelectedCommander().getDeck()); //ensure starting deck is saved
        model.saveData();
        setCurrent(name);
    }

    public void load(ConquestData data) {
        setCurrent(data.getName());
        setModel(data);
    }

    private static void setCurrent(String name) {
        ConquestPreferences prefs = FModel.getConquestPreferences();
        prefs.setPref(CQPref.CURRENT_CONQUEST, name);
        prefs.save();
    }

    /** Builds the match for a battle and marks it active; null while another is. gui may be null. */
    public PreparedMatch prepareBattle(ConquestBattle battle, IGuiGame gui) {
        if (activeBattle != null) { return null; }

        final Set<GameType> variants = battle.getVariants();
        final ConquestCommander commander = model.getSelectedCommander(); 
        final RegisteredPlayer humanStart = new RegisteredPlayer(commander.getDeck());
        final RegisteredPlayer aiStart = new RegisteredPlayer(battle.getOpponentDeck());

        if (variants.contains(GameType.Commander)) { //add 10 starting life for both players if playing a Commander game
            humanStart.setStartingLife(humanStart.getStartingLife() + 10);
            aiStart.setStartingLife(aiStart.getStartingLife() + 10);
            humanStart.assignCommander();
            aiStart.assignCommander();
        } else { // Add commander as just a normal card in the deck
            CardPool main = humanStart.getDeck().getOrCreate(DeckSection.Main);
            main.add(humanStart.getDeck().getOrCreate(DeckSection.Commander).toFlatList());}
        if (variants.contains(GameType.Vanguard)) { //add opponent vanguard to player deck
            CardPool avatarPool = humanStart.getDeck().getOrCreate(DeckSection.Avatar);
            avatarPool.clear();
            avatarPool.add(aiStart.getDeck().getOrCreate(DeckSection.Avatar).get(0));
            humanStart.assignVanguardAvatar();
            aiStart.assignVanguardAvatar();
        }
        if (variants.contains(GameType.Planeswalker)) { //account for Planeswalker format
            humanStart.setPlaneswalker(model.getPlaneswalker());
            aiStart.setPlaneswalker(battle.getPlaneswalker());
        }
        if (variants.contains(GameType.Planechase)) { //generate planar decks if planechase variant being applied
            List<PaperCard> planes = generatePlanarPool();
            humanStart.setPlanes(planes);
            aiStart.setPlanes(planes);
        }

        //String humanPlayerName = commander.getPlayerName(); // TODO: this currently makes it impossible to manually pay mana from pool (see VManaPool#tap)
        String humanPlayerName = GamePlayerUtil.getGuiPlayer().getName();

        String aiPlayerName = battle.getOpponentName();
        if (humanPlayerName.equals(aiPlayerName)) {
            aiPlayerName += " (AI)"; //ensure player names are distinct
        }

        final List<RegisteredPlayer> starter = new ArrayList<>();
        humanPlayer = new LobbyPlayerHuman(humanPlayerName);
        humanPlayer.setAvatarCardImageKey(commander.getCard().getImageKey(false));
        starter.add(humanStart.setPlayer(humanPlayer));

        final LobbyPlayer aiPlayer = GamePlayerUtil.createAiPlayer(aiPlayerName, -1, -1);
        battle.setOpponentAvatar(aiPlayer, gui);
        starter.add(aiStart.setPlayer(aiPlayer));

        final boolean useRandomFoil = FModel.getPreferences().getPrefBoolean(FPref.UI_RANDOM_FOIL);
        for (final RegisteredPlayer rp : starter) {
            rp.setRandomFoil(useRandomFoil);
        }
        final GameRules rules = new GameRules(GameType.PlanarConquest);
        rules.setGamesPerMatch(battle.gamesPerMatch());
        rules.setManaBurn(FModel.getPreferences().getPrefBoolean(FPref.LEGACY_MANABURN));
        rules.setCombatDamageOnStack(FModel.getPreferences().getPrefBoolean(FPref.LEGACY_COMBAT_DAMAGE_ON_STACK));
        rules.setOrderCombatants(FModel.getPreferences().getPrefBoolean(FPref.LEGACY_ORDER_COMBATANTS));
        activeBattle = battle;
        return new PreparedMatch(rules, variants, starter, humanStart);
    }

    public void startBattle(ConquestBattle battle) {
        if (activeBattle != null) { return; }

        final IGuiGame gui = GuiBase.getInterface().getNewGuiGame();
        final PreparedMatch prepared = prepareBattle(battle, gui);
        final HostedMatch hostedMatch = GuiBase.getInterface().hostMatch();
        FThreads.invokeInEdtNowOrLater(() -> hostedMatch.startMatch(prepared.rules(), prepared.variants(), prepared.players(), prepared.human(), gui));
    }

    private List<PaperCard> generatePlanarPool() {
        String planeName = model.getCurrentPlane().getName();
        List<PaperCard> pool = new ArrayList<>();
        List<PaperCard> otherPlanes = new ArrayList<>();
        List<PaperCard> phenomenons = new ArrayList<>();

        for (PaperCard c : FModel.getMagicDb().getVariantCards().getAllCards()) {
            CardType type = c.getRules().getType();
            if (type.isPlane()) {
                if (type.hasSubtype(planeName)) {
                    pool.add(c); //always include card in pool if it matches the current plane
                }
                else {
                    otherPlanes.add(c);
                }
            }
            else if (type.isPhenomenon()) {
                phenomenons.add(c);
            }
        }

        //add between 0 and 2 phenomenons (where 2 is the most supported)
        int numPhenomenons = Aggregates.randomInt(0, 2);
        for (int i = 0; i < numPhenomenons; i++) {
            pool.add(Aggregates.removeRandom(phenomenons));
        }

        //add enough additional plane cards to reach a minimum 10 card deck
        while (pool.size() < 10) {
            pool.add(Aggregates.removeRandom(otherPlanes));
        }
        return pool;
    }

    public void showGameOutcome(final GameView game, final IWinLoseView<? extends IButton> view) {
        activeBattle.showGameOutcome(model, game, humanPlayer, view);
    }

    public ConquestBattle.Outcome recordOutcome(final GameView game) {
        return activeBattle.recordOutcome(model, game, humanPlayer);
    }

    public ConquestBattle getActiveBattle() {
        return activeBattle;
    }

    public void finishBattle() {
        if (activeBattle == null) { return; }

        activeBattle.finish(model);
        activeBattle = null;
    }

    public void cancelBattle() {
        activeBattle = null;
    }

    /** Applies and saves what a won battle gives, and returns it in the order it is shown. */
    public List<ConquestRewardStep> claimRewards(ConquestBattle battle, ChaosWheelOutcome outcome) {
        final List<ConquestRewardStep> steps = new ArrayList<>();
        if (!battle.wasConquered()) { return steps; }

        final ConquestPreferences prefs = FModel.getConquestPreferences();
        if (battle instanceof ConquestChaosBattle chaosBattle) {
            addBoosters(steps, chaosBattle.getAwardPool(), 3);
            model.saveData();
            return steps;
        }

        ConquestEventRecord record = model.getCurrentPlaneData().getEventRecord(battle.getLocation());
        if (record.getWins(battle.getTier()) == 1 && record.getHighestConqueredTier() == battle.getTier()) {
            int emblems = prefs.getPrefInt(CQPref.PLANESWALK_CONQUER_EMBLEMS);
            model.rewardPlaneswalkEmblems(emblems);
            steps.add(ConquestRewardStep.of(Kind.CONQUER_EMBLEMS, emblems));

            ConquestReward commander = awardRegionCommander(battle.getLocation());
            if (commander != null) {
                steps.add(ConquestRewardStep.commander(commander));
            }
        }

        steps.add(ConquestRewardStep.wheel(outcome));
        switch (outcome) {
        case BOOSTER:
            addBoosters(steps, model.getCurrentPlane().getAwardPool(), 1);
            break;
        case DOUBLE_BOOSTER:
            addBoosters(steps, model.getCurrentPlane().getAwardPool(), 2);
            break;
        case SHARDS:
            addShards(steps, prefs.getPrefInt(CQPref.AETHER_WHEEL_SHARDS));
            break;
        case DOUBLE_SHARDS:
            addShards(steps, 2 * prefs.getPrefInt(CQPref.AETHER_WHEEL_SHARDS));
            break;
        case PLANESWALK:
            if (model.getUnlockedPlaneCount() == model.getAccessiblePlaneCount()) {
                steps.add(ConquestRewardStep.of(Kind.ALL_PLANES_UNLOCKED, 0));
                steps.add(ConquestRewardStep.of(Kind.CHAOS_BATTLE, 0));
            }
            else {
                int emblems = prefs.getPrefInt(CQPref.PLANESWALK_WHEEL_EMBLEMS);
                model.rewardPlaneswalkEmblems(emblems);
                steps.add(ConquestRewardStep.of(Kind.EMBLEMS, emblems));
            }
            break;
        case CHAOS:
            steps.add(ConquestRewardStep.of(Kind.CHAOS_BATTLE, 0));
            break;
        }
        model.saveData();
        return steps;
    }

    private void addShards(List<ConquestRewardStep> steps, int shards) {
        model.rewardAEtherShards(shards);
        steps.add(ConquestRewardStep.of(Kind.SHARDS, shards));
    }

    private void addBoosters(List<ConquestRewardStep> steps, ConquestAwardPool pool, int count) {
        final List<List<ConquestReward>> boosters = new ArrayList<>();
        int duplicateShards = 0;
        for (int i = 0; i < count; i++) {
            List<ConquestReward> cards = awardBooster(pool);
            if (cards.isEmpty()) { continue; }

            boosters.add(cards);
            for (ConquestReward reward : cards) {
                duplicateShards += reward.getReplacementShards();
            }
        }
        for (int i = 0; i < boosters.size(); i++) {
            steps.add(ConquestRewardStep.booster(boosters.get(i), i + 1, boosters.size()));
        }
        if (duplicateShards > 0) {
            steps.add(ConquestRewardStep.of(Kind.DUPLICATE_SHARDS, duplicateShards));
        }
    }

    /** Returns null unless this is the event's first win and it completes the region. */
    public ConquestReward awardRegionCommander(ConquestLocation loc) {
        ConquestPlaneData planeData = model.getCurrentPlaneData();
        if (planeData.getEventRecord(loc).getTotalWins() != 1 || !planeData.hasConqueredRegion(loc.getRegionIndex())) {
            return null;
        }

        // The plane keeps one printing of each commander, but boosters can unlock any printing
        Set<String> owned = new HashSet<>();
        model.getUnlockedCards().forEach(c -> owned.add(c.getName()));
        List<PaperCard> pool = loc.getRegion().getCommanders().stream().map(loc.getPlane()::awardablePrint).filter(Objects::nonNull).collect(Collectors.toList());
        List<PaperCard> locked = pool.stream().filter(c -> !owned.contains(c.getName())).collect(Collectors.toList());
        PaperCard commander = Aggregates.random(locked.isEmpty() ? pool : locked);
        if (commander == null) { return null; }

        if (locked.isEmpty()) {
            int shards = ConquestUtil.getShardValue(commander, CQPref.AETHER_BASE_DUPLICATE_VALUE);
            model.rewardAEtherShards(shards);
            return new ConquestReward(commander, shards);
        }
        model.unlockCard(commander);
        return new ConquestReward(commander, 0);
    }

    public List<ConquestReward> awardBooster(ConquestAwardPool pool) {
        ConquestPreferences prefs = FModel.getConquestPreferences();
        List<PaperCard> rewards = new ArrayList<>();
        int boostersPerMythic = prefs.getPrefInt(CQPref.BOOSTERS_PER_MYTHIC);
        int raresPerBooster = prefs.getPrefInt(CQPref.BOOSTER_RARES);
        for (int i = 0; i < raresPerBooster; i++) {
            if (!pool.mythics.isEmpty() && Aggregates.randomInt(1, boostersPerMythic) == 1) 
                rewards.add(Aggregates.removeRandom(pool.mythics));
            else if(!pool.rares.isEmpty()) 
                rewards.add(Aggregates.removeRandom(pool.rares));
        }

        int uncommonsPerBooster = prefs.getPrefInt(CQPref.BOOSTER_UNCOMMONS);
        for (int i = 0; i < uncommonsPerBooster && !pool.uncommons.isEmpty(); i++)
            rewards.add(Aggregates.removeRandom(pool.uncommons));

        int commonsPerBooster = prefs.getPrefInt(CQPref.BOOSTER_COMMONS);
        for (int i = 0; i < commonsPerBooster && !pool.commons.isEmpty(); i++)
            rewards.add(Aggregates.removeRandom(pool.commons));

        BoosterUtils.sort(rewards);

        //remove any already unlocked cards from booster, calculating credit to reward instead
        //also build list of all rewards including replacement shards for each duplicate card
        //build this list in reverse order so commons appear first
        int shards = 0;
        final List<ConquestReward> allRewards = new ArrayList<>();
        for (int i = rewards.size() - 1; i >= 0; i--) {
            int replacementShards = 0;
            PaperCard card = rewards.get(i);
            if (pool.isOwned(card, model)) {
                rewards.remove(i);
                replacementShards = ConquestUtil.getShardValue(card, CQPref.AETHER_BASE_DUPLICATE_VALUE);
                shards += replacementShards;
            }
            allRewards.add(new ConquestReward(card, replacementShards));
        }

        model.unlockCards(rewards);
        model.rewardAEtherShards(shards);
        return allRewards;
    }
}
