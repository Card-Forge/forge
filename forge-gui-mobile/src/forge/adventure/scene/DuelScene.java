package forge.adventure.scene;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.utils.Array;
import com.google.common.collect.ImmutableList;
import forge.Adventure;
import forge.Forge;
import forge.Graphics;
import forge.LobbyPlayer;
import forge.card.CardRenderer;
import forge.card.CardRenderer.CardStackPosition;
import forge.card.CardZoom;
import forge.adventure.character.EnemySprite;
import forge.adventure.character.PlayerSprite;
import forge.adventure.data.*;
import forge.adventure.player.AdventurePlayer;
import forge.adventure.stage.GameHUD;
import forge.adventure.stage.IAfterMatch;
import forge.adventure.util.AdventureEventController;
import forge.adventure.util.CardUtil;
import forge.adventure.util.Config;
import forge.adventure.util.Current;
import forge.adventure.util.Reward;
import forge.assets.FBufferedImage;
import forge.assets.FSkin;
import forge.card.CardDb;
import forge.card.ColorSet;
import forge.deck.*;
import forge.game.card.CardView;
import forge.game.GameRules;
import forge.game.GameType;
import forge.game.player.Player;
import forge.game.player.RegisteredPlayer;
import forge.game.GameOutcome;
import forge.game.Match;
import forge.gamemodes.match.HostedMatch;
import forge.gamemodes.quest.QuestUtil;
import forge.localinstance.properties.ForgePreferences;
import forge.model.FModel;
import forge.gui.FThreads;
import forge.gui.interfaces.IGuiGame;
import forge.item.IPaperCard;
import forge.item.PaperCard;
import forge.player.GamePlayerUtil;
import forge.player.PlayerControllerHuman;
import forge.screens.FScreen;
import forge.screens.LoadingOverlay;
import forge.screens.TransitionScreen;
import forge.screens.match.MatchController;
import forge.sound.MusicPlaylist;
import forge.sound.SoundSystem;
import forge.toolbox.FButton;
import forge.toolbox.FCardPanel;
import forge.toolbox.FDisplayObject;
import forge.toolbox.FOptionPane;
import forge.trackable.TrackableCollection;
import forge.util.Aggregates;
import forge.util.Localizer;
import forge.util.ScreenUtil;
import org.apache.commons.lang3.tuple.Pair;

import java.util.*;

/**
 * DuelScene
 * Forge screen scene that contains the duel screen
 */
public class DuelScene extends ForgeScene {
    private static DuelScene object;

    public static DuelScene instance() {
        if (object == null)
            object = new DuelScene();
        return object;
    }

    //GameLobby lobby;
    HostedMatch hostedMatch;
    EnemySprite enemy;
    PlayerSprite player;
    RegisteredPlayer humanPlayer;
    private EffectData biomeEffect;
    private EffectData dungeonEffect;
    private boolean ignoreGlobalEffect;
    Deck playerDeck;
    boolean chaosBattle = false;
    boolean callbackExit = false;
    boolean arenaBattleChallenge = false;
    boolean isArena = false;
    AdventureEventData eventData;
    final int enemyAvatarKey = 90001;
    final int playerAvatarKey = 90000;
    FOptionPane bossDialogue;
    List<IPaperCard> playerExtras = new ArrayList<>();
    List<IPaperCard> AIExtras = new ArrayList<>();
    // Enemy decks generated off the GL thread; consumed (and cleared) by enter()
    private List<Deck> pregenDecks = null;
    private int pregenToken = 0;
    private volatile boolean pregenInFlight = false;
    private static final HashMap<Integer, String> introKeysMap = new HashMap<>(64);
    private static final HashMap<Integer, String> insultKeysMap = new HashMap<>(64);
    private static final cardFDisplayObject cardDisplay = new cardFDisplayObject();
    private static final enemyAvatarBufferedImage enemyAvatar = new enemyAvatarBufferedImage();

    static {
        for (int i = 1; i <= 44; i++) {
            insultKeysMap.put(i, "AdvBossInsult" + i);
        }
        for (int i = 1; i <= 35; i++) {
            introKeysMap.put(i, "AdvBossIntro" + i);
        }
    }

    private static class cardFDisplayObject extends FDisplayObject {
        private CardView cardView;
        public void setCard(CardView card) { this.cardView = card; }
        @Override public boolean tap(float x, float y, int count) { if (cardView != null) CardZoom.show(cardView); return true; }
        @Override public boolean longPress(float x, float y) { if (cardView != null) CardZoom.show(cardView); return true; }
        @Override
        public void draw(Graphics g) {
            if (cardView == null) return;
            float h = getHeight();
            float w = h / FCardPanel.ASPECT_RATIO;
            float xPos = (getWidth() - w) / 2;
            CardRenderer.drawCard(g, cardView, xPos, 0, w, h, CardStackPosition.Top);
        }
    }

    private static class enemyAvatarBufferedImage extends FBufferedImage {
        public enemyAvatarBufferedImage() { super(120, 120); }
        @Override
        protected void draw(Graphics g, float w, float h) {
            TextureRegion region = FSkin.getAvatars().get(90001); // Read direct key pointer address
            if (region != null) {
                g.drawImage(region, 0, 0, w, h);
            }
        }
    }

    private DuelScene() {
    }


    @Override
    public void dispose() {
    }

    public boolean hasCallbackExit() {
        return callbackExit;
    }

    public EnemySprite getEnemy() {
        return enemy;
    }

    /** The games each side won in the match just played: the player's, then the opponent's. */
    int[] score() {
        Match match = hostedMatch.getGame().getMatch();
        int won = match.getGamesWonBy(humanPlayer.getPlayer());
        return new int[] {won, (int) match.getOutcomes().stream().filter(o -> !o.isDraw()).count() - won};
    }

    public void GameEnd() {
        //TODO: Progress towards applicable Adventure quests also needs to be reported here.
        if (eventData != null)
            eventData.nextOpponent = null;
        boolean winner = false;
        List<PaperCard> anteWonCards = Collections.emptyList();
        boolean anteChangedByExclusions = false;
        List<PaperCard> anteLostCards = Collections.emptyList();
        try {
            winner = humanPlayer == hostedMatch.getGame().getMatch().getWinner();

            //Persists expended (or potentially gained) shards back to Adventure
            if (eventData == null || eventData.eventRules.allowsShards) {
                Player adventurePlayer = null;
                for (Player gamePlayer : hostedMatch.getGame().getPlayers()) {
                    if (gamePlayer.getRegisteredPlayer() == humanPlayer) {
                        adventurePlayer = gamePlayer;
                        break;
                    }
                }
                if (adventurePlayer == null) {
                    throw new IllegalStateException("Adventure player was not found in the completed game");
                }
                Current.player().setShards(adventurePlayer.getNumManaShards());
            }

            // Mostly for ante handling, but also blacker lotus
            GameOutcome.AnteResult anteResult = hostedMatch.getAnteResult(humanPlayer);
            if (anteResult != null) {
                if (eventData != null) {
                    anteWonCards = new ArrayList<>(anteResult.wonCards);
                    //In an event. Apply the ante result to the current event deck.
                    eventData.registeredDeck.getOrCreate(DeckSection.Sideboard).add(anteResult.wonCards);
                    if(eventData.rewardDeck != null)
                        eventData.rewardDeck.getOrCreate(DeckSection.Sideboard).add(anteResult.wonCards);
                    for(PaperCard card : anteResult.lostCards) {
                        eventData.registeredDeck.removeAnteCard(card);
                        if(eventData.rewardDeck != null)
                            eventData.rewardDeck.removeAnteCard(card);
                    }
                    //Could also add the cards to the opponent's pool, but their games aren't simulated and they never edit their decks.
                }
                else {
                    List<PaperCard> won = anteResult.wonCards;
                    anteWonCards = enemy != null && enemy.ignoreExcludedSets
                            ? CardDb.withExclusionsLifted(() -> CardUtil.withAllowedPrints(won))
                            : CardUtil.withAllowedPrints(won);
                    anteChangedByExclusions = CardUtil.droppedOrMoved(won, anteWonCards);
                    for (PaperCard card : anteWonCards) {
                        Current.player().addCard(card);
                    }
                    for (PaperCard card : anteResult.lostCards) {
                        // We could clean this up by trying to combine all the lostCards into a mapping, but good enough for now
                        Current.player().removeLostCardFromPools(card);
                    }
                }
                anteLostCards = new ArrayList<>(anteResult.lostCards);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        List<PaperCard> modifierLosses = winner || eventData != null ? Collections.emptyList() : loseModifierCards();
        if (!winner && eventData == null)
            Current.player().loseModifierMaxLife();
        String enemyName = enemy.getName();
        String insult = enemy.getBossInsult();
        boolean showMessages = enemy.getData().boss || (enemy.getData().copyPlayerDeck && Current.player().isUsingCustomDeck());
        Current.player().clearBlessing();

        boolean finalWinner = winner;
        boolean isBossLoss = (chaosBattle || showMessages) && !finalWinner;
        boolean hasAnteResults = !anteWonCards.isEmpty() || !anteLostCards.isEmpty() || anteChangedByExclusions;

        // No popups needed, preserve original behavior
        if (!hasAnteResults && !isBossLoss) {
            afterGameEnd(enemyName, finalWinner, modifierLosses);
            return;
        }

        // Build popup chain: ante results -> boss dialogue -> exit
        callbackExit = true;
        Runnable exitChain = () -> {
            afterGameEnd(enemyName, finalWinner, modifierLosses);
            exitDuelScene();
        };

        Runnable afterAnte;
        if (isBossLoss) {
            afterAnte = () -> {
                final FBufferedImage fb = getFBEnemyAvatar();
                int randomKey = Aggregates.randomInt(1, 44);
                String lookupKey = insultKeysMap.get(randomKey);

                String bossInsultMsg = insult != null ? insult : Forge.getLocalizer().getMessage(lookupKey);
                bossDialogue = createFOption(bossInsultMsg, enemy.getDisplayName(), fb, () -> {
                    exitChain.run();
                });
                FThreads.invokeInEdtNowOrLater(() -> bossDialogue.show());
            };
        } else {
            afterAnte = exitChain;
        }

        if (anteChangedByExclusions) {
            Runnable next = afterAnte;
            afterAnte = () -> FThreads.invokeInEdtNowOrLater(() -> FOptionPane.showMessageDialog(
                    Forge.getLocalizer().getMessage("lblRewardsChangedByExclusions"),
                    Forge.getLocalizer().getMessage("lblExcludedSets"), null, result -> next.run()));
        }
        if (hasAnteResults) {
            showAnteResults(anteWonCards, anteLostCards, afterAnte);
        } else {
            afterAnte.run();
        }
    }

    /** Takes the cards the run's modifiers cost for losing this fight out of the collection. */
    private static List<PaperCard> loseModifierCards() {
        List<PaperCard> lost = new ArrayList<>();
        for (ModifierData modifier : Current.player().getActiveModifiers())
            lost.addAll(modifier.lostCards(Current.player().getSelectedDeck()));
        for (PaperCard card : lost)
            Current.player().removeLostCardFromPools(card);
        return lost;
    }

    Runnable endRunnable = null;

    void afterGameEnd(String enemyName, boolean winner, List<PaperCard> lost) {
        Forge.advFreezePlayerControls = winner;
        endRunnable = () -> Gdx.app.postRunnable(() -> {
            GameHUD.getInstance().updateBGM();
            callbackExit = false;
            Forge.clearTransitionScreen();
            Forge.clearScreenStack();
            Forge.advFreezePlayerControls = false;
            Scene last = Forge.switchToLast();
            Current.player().getStatistic().setResult(enemyName, winner);

            if (last instanceof IAfterMatch) {
                ((IAfterMatch) last).setWinner(winner, isArena);
            }
            if (!lost.isEmpty()) {
                Array<Reward> rewards = new Array<>();
                for (PaperCard card : lost)
                    rewards.add(new Reward(card));
                RewardScene.instance().loadRewards(rewards, RewardScene.Type.Lost, null);
                Forge.switchScene(RewardScene.instance());
            }
        });
    }

    public void exitDuelScene() {
        TransitionScreen transitionScreen = new TransitionScreen(endRunnable, ScreenUtil.getInstance().getLastScreenTexture(), false, false);
        transitionScreen.afterMatch = !isArena;
        transitionScreen.afterEvent = eventData != null;
        Forge.setTransitionScreen(transitionScreen);
    }

    private FOptionPane createFOption(String message, String title, FBufferedImage icon, Runnable runnable) {
        return new FOptionPane(message, null, title, icon, null, ImmutableList.of(Forge.getLocalizer().getMessage("lblOK")), -1, result -> {
            if (runnable != null)
                runnable.run();
        }){
            // Override FOptionPane keydown so it will not soft lock..
            @Override
            public boolean keyDown(final int keyCode) {
                switch (keyCode) {
                    case Input.Keys.ESCAPE:
                    case Input.Keys.BACK:
                        FButton button = this.getButton(0);
                        if (button != null)
                            button.trigger();
                        return true;
                }
                return super.keyDown(keyCode);
            }
        };
    }

    private void showAnteResults(List<PaperCard> wonCards, List<PaperCard> lostCards, Runnable onDone) {
        // Show won cards one at a time, then lost cards, then continue
        showAnteCardsSequentially(wonCards, 0, true, () ->
            showAnteCardsSequentially(lostCards, 0, false, onDone));
    }

    private void showAnteCardsSequentially(List<PaperCard> cards, int index, boolean won, Runnable onDone) {
        if (index >= cards.size()) {
            onDone.run();
            return;
        }
        PaperCard card = cards.get(index);
        Runnable next = () -> showAnteCardsSequentially(cards, index + 1, won, onDone);
        showAnteCardPopup(won ? "Card Gained" : "Card Lost", card, won, next);
    }

    private void showAnteCardPopup(String title, PaperCard card, boolean won, Runnable onDone) {
        Localizer localizer = Forge.getLocalizer();
        CardView cardView = CardView.getCardForUi(card);

        cardDisplay.setCard(cardView);
        cardDisplay.setHeight(Forge.getScreenHeight() / 3f);

        int ownedCount = Current.player().getCollectionCards(true).count(card);
        String ownedInfo = won
                ? (ownedCount == 0 ? " (New!)" : " (Owned: " + ownedCount + ")")
                : (ownedCount > 0 ? " (Remaining: " + ownedCount + ")" : "");
        String message = card.getName() + ownedInfo;
        List<String> buttons;

        if (won && eventData == null) {
            int sellPrice = Current.player().cardSellPrice(card);
            buttons = sellPrice > 0
                    ? ImmutableList.of(localizer.getMessage("lblOK"), "Auto-Sell (" + sellPrice + " gold)")
                    : ImmutableList.of(localizer.getMessage("lblOK"));
        } else {
            buttons = ImmutableList.of(localizer.getMessage("lblOK"));
        }

        FOptionPane popup = new FOptionPane(message, null, title, null, cardDisplay, buttons, 0, result -> {
            if (won && result == 1) {
                Current.player().autoSellCards.add(card);
            }
            if (onDone != null) onDone.run();
        });
        FThreads.invokeInEdtNowOrLater(popup::show);
    }

    void addEffects(RegisteredPlayer player, Array<EffectData> effects) {
        if (effects == null) return;
        //Apply various combat effects.
        int lifeMod = 0;
        int changeStartCards = 0;
        int extraManaShards = 0;
        Array<IPaperCard> startCards = new Array<>();
        Array<IPaperCard> startCardsInCommandZone = new Array<>();

        for (EffectData data : effects) {
            lifeMod += data.lifeModifier;
            changeStartCards += data.changeStartCards;
            startCards.addAll(data.startBattleWithCards());
            startCardsInCommandZone.addAll(data.startBattleWithCardsInCommandZone());
            if (data.startBattleScript != null)
                player.addStartGameScript(Arrays.asList(data.startBattleScript));
            extraManaShards += data.extraManaShards;
        }
        player.addExtraCardsOnBattlefield(startCards);
        player.addExtraCardsInCommandZone(startCardsInCommandZone);
        if (lifeMod != 0)
            player.setStartingLife(Math.max(1, lifeMod + player.getStartingLife()));
        player.setStartingHand(Math.max(0, player.getStartingHand() + changeStartCards));
        player.setManaShards((player.getManaShards() + extraManaShards));
        player.setEnableETBCountersEffect(true); //enable etbcounters on starting cards like Ring of Three Wishes, etc...
    }

    /** The enemy's own opt-outs are applied when the duel starts, so callers pass only the place's layers and opt-out. */
    public void setEffectLayers(EffectData biomeEffect, EffectData dungeonEffect, boolean ignoreGlobalEffect) {
        this.biomeEffect = biomeEffect;
        this.dungeonEffect = dungeonEffect;
        this.ignoreGlobalEffect = ignoreGlobalEffect;
    }

    private static void addEffect(Array<EffectData> ownSide, Array<EffectData> otherSide, EffectData effect) {
        if (effect == null)
            return;
        ownSide.add(effect);
        if (effect.opponent != null)
            otherSide.add(effect.opponent);
    }

    /** True while enemy decks are being generated in the background (Forge.switchScene must keep the VS screen up). */
    public boolean isGeneratingDecks() {
        return pregenInFlight;
    }

    private boolean needsEnemyDeckGeneration() {
        if (chaosBattle) return false;
        //Sealed events build every opponent's deck before the first match, because their matches with each other are decided by deck strength.
        if (eventData != null && !arenaBattleChallenge) return Arrays.stream(eventData.participants).anyMatch(eventData::needsOpponentDeck);
        return arenaBattleChallenge || (eventData == null && !enemy.getData().copyPlayerDeck);
    }

    private Deck generateEnemyDeck(EnemyData e) {
        if (arenaBattleChallenge) {
            if (Config.instance().getConfigData().enableGeneticAI)
                return Aggregates.random(DeckProxy.getAllGeneticAIDecks()).getDeck();
            return e.generateDeck(Current.player().isFantasyMode(), false);
        }
        boolean useGeneticAI = Config.instance().getConfigData().enableGeneticAI
                && (Current.player().isUsingCustomDeck() || Current.player().isHardorInsaneDifficulty());
        return e.generateDeck(Current.player().isFantasyMode(), useGeneticAI);
    }

    private void startDeckPregeneration() {
        final int token = ++pregenToken;
        pregenInFlight = true;
        new Thread(() -> {
            List<Deck> decks = new ArrayList<>();
            try {
                if (eventData != null && !arenaBattleChallenge) {
                    //The opponents' decks are stored on the event participants, there is nothing to hand back in the list.
                    for (AdventureEventData.AdventureEventParticipant participant : eventData.participants)
                        eventData.generateOpponentDeck(participant);
                } else {
                    EnemyData e = enemy.getData();
                    for (int i = 0; i < 9 && e != null; i++) {
                        decks.add(!arenaBattleChallenge && e.copyPlayerDeck ? null : generateEnemyDeck(e));
                        e = e.nextEnemy;
                    }
                }
            } catch (Throwable t) {
                t.printStackTrace();
                decks = new ArrayList<>(); // empty: enter() falls back to inline generation
            }
            final List<Deck> result = decks;
            Gdx.app.postRunnable(() -> {
                if (token != pregenToken) return; // scene was left while generating
                pregenDecks = result;
                enter();
            });
        }, "AdventureDeckGen").start();
    }

    private Deck pregenDeck(List<Deck> list, int i) {
        return list != null && i < list.size() ? list.get(i) : null;
    }

    @Override
    public void enter() {
        Adventure.getInstance().renderTransitionScreen = false;
        Localizer localizer = Forge.getLocalizer();
        SoundSystem.instance.stopBackgroundMusic();

        if (pregenDecks == null && needsEnemyDeckGeneration()) {
            startDeckPregeneration();
            return; // VS screen stays up; we re-enter when decks are ready
        }
        final boolean resumedAfterPregen = pregenDecks != null;
        final List<Deck> pregen = pregenDecks;
        pregenDecks = null;
        pregenInFlight = false;
        GameType mainGameType;
        boolean isDeckMissing = false;
        String isDeckMissingMsg = "";
        if (eventData != null && eventData.eventRules != null) {
            mainGameType = eventData.eventRules.gameType;
        } else if (AdventurePlayer.current().isCommanderMode()){
            mainGameType = GameType.Commander;
        } else {
            mainGameType = GameType.Adventure;
        }
        Set<GameType> appliedVariants = EnumSet.of(mainGameType);

        AdventurePlayer advPlayer = Current.player();

        List<RegisteredPlayer> players = new ArrayList<>();

        int playerCount = 1;
        EnemyData currentEnemy = enemy.getData();
        for (int i = 0; i < 8 && currentEnemy != null; i++) {
            playerCount++;
            currentEnemy = currentEnemy.nextEnemy;
        }

        Array<EffectData> playerEffects = new Array<>();
        Array<EffectData> oppEffects = new Array<>();

        if (eventData == null || eventData.eventRules.allowsItems) {
            //Collect and add items effects first.
            for (Long id : advPlayer.getEquippedItems()) {
                ItemData item = Current.player().getEquippedItem(id);
                if (item != null && item.effect != null) {
                    playerEffects.add(item.effect);
                    if (item.effect.opponent != null) oppEffects.add(item.effect.opponent);
                } else {
                    System.err.printf("Item %s not found.%n", id);
                }
            }
        }
        if (eventData == null || eventData.eventRules.allowsBlessings) {
            //Collect and add player blessings.
            if (advPlayer.getBlessing() != null) {
                playerEffects.add(advPlayer.getBlessing());
                if (advPlayer.getBlessing().opponent != null) oppEffects.add(advPlayer.getBlessing().opponent);
            }
        }
        //Every layer is written for the enemies, as dungeon effects always were, so its opponent block goes to the player.
        if (!ignoreGlobalEffect && !enemy.ignoreGlobalEffect)
            addEffect(oppEffects, playerEffects, Config.instance().getConfigData().globalEffect);
        if (eventData == null) {
            for (ModifierData modifier : advPlayer.getActiveModifiers())
                addEffect(oppEffects, playerEffects, modifier.effect);
        }
        if (!enemy.ignoreBiomeEffect)
            addEffect(oppEffects, playerEffects, biomeEffect);
        if (!enemy.ignoreDungeonEffect)
            addEffect(oppEffects, playerEffects, dungeonEffect);
        if (eventData == null || eventData.eventRules.allowsBlessings)
            addEffect(oppEffects, playerEffects, enemy.effect);

        applyAdventureDeckRules(mainGameType.getDeckFormat(), allowsIllegalCommander(playerEffects));
        humanPlayer = RegisteredPlayer.forVariants(playerCount, appliedVariants, playerDeck, null, false, null, null);
        FSkin.getAvatars().put(playerAvatarKey, advPlayer.avatar());
        LobbyPlayer guiPlayer = GamePlayerUtil.getGuiPlayer();
        LobbyPlayer playerObject = FModel.getPreferences().getPrefBoolean(ForgePreferences.FPref.ADV_AUTO_PLAY)
                ? GamePlayerUtil.createAiPlayer(guiPlayer.getName(), playerAvatarKey, guiPlayer.getSleeveIndex())
                : guiPlayer;
        playerObject.setAvatarIndex(playerAvatarKey);
        humanPlayer.setPlayer(playerObject);
        humanPlayer.setTeamNumber(0);
        humanPlayer.setStartingLife(eventData != null ? eventData.eventRules.startingLife : advPlayer.getLife());
        if (eventData == null || eventData.eventRules.allowsShards)
            humanPlayer.setManaShards(advPlayer.getShards());

        Map<DeckProxy, Pair<List<String>, List<String>>> deckProxyMapMap = null;
        DeckProxy deckProxy = null;
        if (chaosBattle) {
            deckProxyMapMap = DeckProxy.getAllQuestChallenges();
            deckProxy = Aggregates.random(deckProxyMapMap.keySet());
            //playerextras
            List<IPaperCard> playerCards = new ArrayList<>();
            for (String s : deckProxyMapMap.get(deckProxy).getLeft()) {
                playerCards.add(QuestUtil.readExtraCard(s));
            }
            humanPlayer.addExtraCardsOnBattlefield(playerCards);
        }

        addEffects(humanPlayer, playerEffects);

        currentEnemy = enemy.getData();
        boolean bossBattle = currentEnemy.boss;
        for (int i = 0; i < playerCount && currentEnemy != null; i++) {
            Deck deck;

            if (this.chaosBattle) { //random challenge for chaos mode
                if (deckProxyMapMap == null)
                    continue;
                //aiextras
                List<IPaperCard> aiCards = new ArrayList<>();
                for (String s : deckProxyMapMap.get(deckProxy).getRight()) {
                    aiCards.add(QuestUtil.readExtraCard(s));
                }
                this.AIExtras = aiCards;
                deck = deckProxy.getDeck();
            } else if (this.arenaBattleChallenge) {
                deck = pregenDeck(pregen, i);
                if (deck == null) deck = generateEnemyDeck(currentEnemy);
            } else if (this.eventData != null) {
                deck = eventData.nextOpponent.getDeck();
            } else {
                if (currentEnemy.copyPlayerDeck) {
                    deck = this.playerDeck;
                } else {
                    deck = pregenDeck(pregen, i);
                    if (deck == null) deck = generateEnemyDeck(currentEnemy);
                }
            }
            if (deck == null) {
                isDeckMissing = true;
                boolean canUseGeneticAI = Config.instance().getConfigData().enableGeneticAI;
                isDeckMissingMsg = localizer.getMessage("advDeckMissingForEnemy", currentEnemy.getDisplayName())
                        + (this.eventData == null ? (canUseGeneticAI ? localizer.getMessage("advGeneticAiDeckWillBeUsed") : localizer.getMessage("advPlayerDeckWillBeUsed")) : localizer.getMessage("advPlayerDeckWillBeUsed"));
                System.err.println(isDeckMissingMsg);
                deck = this.eventData == null && canUseGeneticAI ? Aggregates.random(DeckProxy.getAllGeneticAIDecks()).getDeck() : this.playerDeck;
            }
            //A copy of the player's deck keeps the player's commander, already checked by applyAdventureDeckRules.
            if (deck != this.playerDeck && mainGameType.getDeckFormat().hasCommander() && !allowsIllegalCommander(oppEffects))
                deck = withoutIllegalCommanders(deck, mainGameType.getDeckFormat());
            RegisteredPlayer aiPlayer = RegisteredPlayer.forVariants(playerCount, appliedVariants, deck, null, false, null, null);

            LobbyPlayer enemyPlayer = GamePlayerUtil.createAiPlayer(currentEnemy.getName(), selectAI(currentEnemy.ai, bossBattle && eventData == null));
            enemyPlayer.setName(enemy.getDisplayName()); //Override name if defined in the map.(only supported for 1 enemy atm)
            TextureRegion enemyAvatar = enemy.getAvatar(i);
            enemyAvatar.flip(true, false); //flip facing left
            FSkin.getAvatars().put(enemyAvatarKey + i, enemyAvatar);
            enemyPlayer.setAvatarIndex(enemyAvatarKey + i);
            aiPlayer.setPlayer(enemyPlayer);
            aiPlayer.setTeamNumber(currentEnemy.teamNumber);
            aiPlayer.setStartingLife(eventData != null ? eventData.eventRules.startingLife : Math.round((float) currentEnemy.life * advPlayer.getDifficulty().enemyLifeFactor));

            Array<EffectData> equipmentEffects = new Array<>();
            if (eventData != null && eventData.eventRules.allowsItems) {
                if (currentEnemy.equipment != null) {
                    for (String oppItem : currentEnemy.equipment) {
                        ItemData item = ItemListData.getItem(oppItem);
                        if (item == null)
                            continue;
                        equipmentEffects.add(item.effect);
                        if (item.effect.opponent != null)
                            playerEffects.add(item.effect.opponent);
                    }
                }
            }
            addEffects(aiPlayer, oppEffects);
            addEffects(aiPlayer, equipmentEffects);

            //add extra cards for challenger mode
            if (chaosBattle) {
                aiPlayer.addExtraCardsOnBattlefield(AIExtras);
            }

            players.add(aiPlayer);

            if (eventData == null) {
                Current.setLatestDeck(deck);
            }

            currentEnemy = currentEnemy.nextEnemy;
        }

        players.add(humanPlayer);

        if(eventData != null && eventData.draft != null) {
            for(RegisteredPlayer p : players)
                p.assignConspiracies();
        }

        final Map<RegisteredPlayer, IGuiGame> guiMap = new HashMap<>();
        guiMap.put(humanPlayer, MatchController.instance);

        hostedMatch = MatchController.hostMatch();

        GameRules rules;

        if (eventData != null) {
            rules = new GameRules(eventData.eventRules.gameType);
            rules.setGamesPerMatch(eventData.eventRules.gamesPerMatch);
            bossBattle = false;
        } else {
            rules = new GameRules(GameType.Adventure);
            rules.setGamesPerMatch(enemy.getData().gamesPerMatch);
        }
        rules.setPlayForAnte(FModel.getPreferences().getPrefBoolean(ForgePreferences.FPref.UI_ANTE));
        rules.setMatchAnteRarity(FModel.getPreferences().getPrefBoolean(ForgePreferences.FPref.UI_ANTE_MATCH_RARITY));
        rules.setAnteIncludeBasicLands(FModel.getPreferences().getPrefBoolean(ForgePreferences.FPref.UI_ANTE_INCLUDE_BASIC_LANDS));
        rules.setManaBurn(false);
        rules.setWarnAboutAICards(false);

        //hostedMatch.setEndGameHook(() -> DuelScene.this.GameEnd());
        final boolean showIntro = chaosBattle || isDeckMissing || enemy.getData().boss
            || (enemy.getData().copyPlayerDeck && Current.player().isUsingCustomDeck());
        MatchController.setIntroShowing(showIntro);
        hostedMatch.startMatch(rules, appliedVariants, players, guiMap, bossBattle ? MusicPlaylist.BOSS : MusicPlaylist.MATCH);
        MatchController.instance.setGameView(hostedMatch.getGameView());
        boolean showMessages = enemy.getData().boss || (enemy.getData().copyPlayerDeck && Current.player().isUsingCustomDeck());
        // the dungeon or plane already said so when it lifts the exclusions itself
        boolean enemyNotice = enemy.ignoreExcludedSets && !CardDb.areExclusionsLifted()
                && FModel.getMagicDb().getCommonCards().hasPrintExclusion();
        Runnable showEnemyNotice = () -> FOptionPane.showMessageDialog(localizer.getMessage("lblEnemyIgnoresExcludedSets"),
                localizer.getMessage("lblExcludedSets"));
        LoadingOverlay matchOverlay;
        if (chaosBattle || showMessages || isDeckMissing) {
            final FBufferedImage fb = getFBEnemyAvatar();
            final Runnable introDone = () -> {
                MatchController.setIntroShowing(false);
                if (enemyNotice)
                    showEnemyNotice.run();
            };
            String Intro = enemy.getBossIntro();
            if (Intro != null) {
                bossDialogue = createFOption((Intro), enemy.getDisplayName(), fb, introDone);
            } else {
                int randomKey = Aggregates.randomInt(1, 35);
                String lookupKey = introKeysMap.get(randomKey);

                bossDialogue = createFOption(isDeckMissing ? isDeckMissingMsg : localizer.getMessage(lookupKey),
                        enemy.getDisplayName(), fb, introDone);
            }
            matchOverlay = new LoadingOverlay(() -> FThreads.delayInEDT(300, () -> FThreads.invokeInEdtNowOrLater(() ->
                    bossDialogue.show())), false, true);
        } else if (enemyNotice) {
            matchOverlay = new LoadingOverlay(() -> FThreads.delayInEDT(300, showEnemyNotice), false, true);
        } else {
            matchOverlay = new LoadingOverlay(null);
        }
        for (final Player p : hostedMatch.getGame().getPlayers()) {
            if (p.getController() instanceof PlayerControllerHuman) {
                final PlayerControllerHuman humanController = (PlayerControllerHuman) p.getController();
                humanController.setGui(MatchController.instance);
                MatchController.instance.setOriginalGameController(p.getView(), humanController);
                MatchController.instance.openView(new TrackableCollection<>(p.getView()));
            }
        }
        super.enter();
        matchOverlay.show();
        if (resumedAfterPregen)
            Forge.clearTransitionScreen(true); // Forge.switchScene skipped this while we were generating
    }

    private static final String PLACEHOLDER_MAIN = "Wastes";
    private static final String PLACEHOLDER_COMMANDER = "Atogatog";
    private static final String PLACEHOLDER_ATTRACTION = "Coin-Operated Pony";
    private static final String PLACEHOLDER_CONTRAPTION = "Automatic Fidget Spinner";

    private static boolean allowsIllegalCommander(Array<EffectData> effects) {
        for (EffectData effect : effects) {
            if (effect.allowIllegalCommander)
                return true;
        }
        return false;
    }

    private static Deck withoutIllegalCommanders(Deck deck, DeckFormat format) {
        List<PaperCard> illegal = new ArrayList<>();
        for (PaperCard commander : deck.getCommanders()) {
            if (!format.isLegalCommander(commander.getRules()))
                illegal.add(commander);
        }
        if (illegal.isEmpty())
            return deck;
        //Edit a copy, because the deck can be one that is reused.
        Deck copy = new Deck(deck);
        copy.get(DeckSection.Commander).removeAllFlat(illegal);
        copy.getMain().add(illegal);
        return copy;
    }

    private void applyAdventureDeckRules(DeckFormat format, boolean allowIllegalCommander) {
        if(FModel.getPreferences().getPrefBoolean(ForgePreferences.FPref.DEV_MODE_ENABLED)
                && !FModel.getPreferences().getPrefBoolean(ForgePreferences.FPref.ENFORCE_DECK_LEGALITY))
            return;

        //Can't just keep the player from entering a battle if their deck is invalid. So instead we'll just edit their deck.
        CardPool mainSection = playerDeck.getMain(), attractions = playerDeck.get(DeckSection.Attractions), contraptions = playerDeck.get(DeckSection.Contraptions);

        if (eventData == null)
            removeCardsModifiersDisallow();

        if(format.hasCommander()) {
            applyAdventureCommandZoneRules(playerDeck, format, allowIllegalCommander);
        }

        removeExcessCopies(mainSection, format);
        removeExcessCopies(attractions, format);
        removeExcessCopies(contraptions, format);

        int mainSize = mainSection.countAll();

        int maxDeckSize = format == DeckFormat.Adventure ? Integer.MAX_VALUE : format.getMainRange().getMaximum();
        int minDeckSize = format == DeckFormat.Adventure ? Config.instance().getConfigData().minDeckSize : format.getMainRange().getMinimum();

        if(format.hasCommander() && playerDeck.has(DeckSection.Commander)) {
            //If they have a partner commander, it counts toward the 99.
            int commandExtras = Math.max(0, playerDeck.get(DeckSection.Commander).countAll() - 1);
            mainSize += commandExtras;
            maxDeckSize = applyCommanderSizeRule(playerDeck.getCommanders(), maxDeckSize);
        }
        if (eventData == null && Current.player().hasModifierRule(modifier -> modifier.noMaxDeckSize))
            maxDeckSize = Integer.MAX_VALUE;

        int excessCards = mainSize - maxDeckSize;
        if (excessCards > 0) {
            List<PaperCard> removals = Aggregates.random(mainSection.toFlatList(), excessCards);
            mainSection.removeAllFlat(removals);
        }

        int missingCards = minDeckSize - mainSize;
        if (missingCards > 0) //Replace unknown cards for a Wastes.
            mainSection.add(PLACEHOLDER_MAIN, missingCards);

        if(attractions != null && !attractions.isEmpty()) {
            int missingAttractions = 10 - attractions.countAll(); //TODO: These shouldn't be hard coded but DeckFormat's gonna need some reorganizing to fetch this dynamically
            if(missingAttractions > 0)
                attractions.add(PLACEHOLDER_ATTRACTION, missingAttractions);
        }
        if(contraptions != null && !contraptions.isEmpty()) {
            int missingContraptions = 15 - contraptions.countAll();
            if(missingContraptions > 0)
                contraptions.add(PLACEHOLDER_CONTRAPTION, missingContraptions);
        }
    }

    /** The rules after this replace a removed commander and fill the deck up to its minimum size. */
    private void removeCardsModifiersDisallow() {
        for (DeckSection section : List.of(DeckSection.Main, DeckSection.Commander)) {
            CardPool pool = playerDeck.get(section);
            if (pool != null)
                pool.retainIf(Current.player()::modifiersAllowCard);
        }
    }

    private static void removeExcessCopies(CardPool section, DeckFormat format) {
        if(section == null)
            return;
        Map<String, List<PaperCard>> removals = new HashMap<>();
        for(Map.Entry<PaperCard, Integer> e : section) {
            PaperCard card = e.getKey();
            String cardName = card.getCardName();
            if(removals.containsKey(cardName))
                continue; //Already processed.
            int amount = section.countByName(cardName);
            int limit = format.getMaxCardCopies(card);
            if(amount > limit) {
                removals.put(cardName, getItemsToRemove(section, cardName, amount - limit));
            }
        }
        for(List<PaperCard> list : removals.values())
            section.removeAllFlat(list);
    }

    private static List<PaperCard> getItemsToRemove(CardPool section, String cardName, int copies) {
        List<PaperCard> matchedList = new ArrayList<>();
        List<PaperCard> flatList = section.toFlatList();

        for (int i = 0; i < flatList.size(); i++) {
            PaperCard card = flatList.get(i);
            if (card != null && card.getCardName().equals(cardName)) {
                matchedList.add(card);
            }
        }

        Collections.shuffle(matchedList);
        if (matchedList.size() > copies) {
            return matchedList.subList(0, copies);
        }
        return matchedList;
    }

    //Applies DeckRule:Size:AdjustMax$ from any commander that has one (e.g. Whtz, the Bibliophile).
    private static int applyCommanderSizeRule(List<PaperCard> commanders, int maxDeckSize) {
        for(PaperCard commander : commanders) {
            for(DeckRule rule : DeckRule.parseAll(commander)) {
                if(!(rule instanceof DeckRuleSize) || !rule.isActiveFor(DeckSection.Commander))
                    continue;
                DeckRuleSize sizeRule = (DeckRuleSize) rule;
                if(sizeRule.removesMaxDeckSize())
                    maxDeckSize = Integer.MAX_VALUE;
                else if(maxDeckSize != Integer.MAX_VALUE)
                    maxDeckSize += sizeRule.getMaxDelta();
            }
        }
        return maxDeckSize;
    }

    private static void applyAdventureCommandZoneRules(Deck playerDeck, DeckFormat format, boolean allowIllegalCommander) {
        CardPool commandPool = playerDeck.getOrCreate(DeckSection.Commander);

        //1. Validate command section.
        List<PaperCard> removals = new ArrayList<>();
        List<PaperCard> commanders = playerDeck.getCommanders(); //ordered flat list
        boolean enforceLegality = !allowIllegalCommander && FModel.getPreferences().getPrefBoolean(ForgePreferences.FPref.ENFORCE_DECK_LEGALITY);
        if (enforceLegality && commanders.size() > 2) {
            removals.addAll(commanders.subList(2, commanders.size()));
            commanders = commanders.subList(0, 2);
        }
        if (!commanders.isEmpty()) {
            PaperCard mainCommander = commanders.get(0);
            if (!format.isAllowedCommander(mainCommander.getRules(), enforceLegality))
                removals.add(mainCommander);
            if (commanders.size() > 1) {
                PaperCard partnerCommander = commanders.get(1);
                if (removals.contains(mainCommander)) {
                    if (!format.isAllowedCommander(partnerCommander.getRules(), enforceLegality))
                        removals.add(partnerCommander); //Main is invalid but partner is valid.
                } else if (!format.isAllowedPartnership(playerDeck, mainCommander.getRules(), partnerCommander.getRules(), enforceLegality))
                    removals.add(partnerCommander); //Invalid partnership.
            }
        }
        commandPool.removeAllFlat(removals);
        CardPool mainPool = playerDeck.getMain();
        mainPool.add(removals); //Dump all the removed cards into the main pool.

        //2. If you're missing a commander, install a terrible one.
        if(commandPool.isEmpty()) {
            commandPool.add(PLACEHOLDER_COMMANDER, 1);
        }

        //3. Validate quantities across command zone and main section
        //In other words if it's your commander, make sure there isn't a copy in your main deck.
        for(Map.Entry<PaperCard, Integer> e : commandPool) {
            PaperCard card = e.getKey();
            int limit = format.getMaxCardCopies(card);
            int amountMain = mainPool.countByName(card);
            if(amountMain > 0) {
                int amountCommand = commandPool.countByName(card);
                int toRemove = Math.max(0, (amountMain + amountCommand) - limit);
                if(toRemove > 0) {
                    mainPool.removeAllFlat(getItemsToRemove(mainPool, card.getCardName(), toRemove));
                }
            }
        }

        //4. Filter for color identity.
        byte cmdCI = 0;
        int wildColors = 0; //For Prismatic Piper and friends.
        List<DeckRuleColorIdentity> ciRules = new ArrayList<>();
        for(PaperCard commander : playerDeck.getCommanders()) {
            cmdCI |= commander.getRules().getColorIdentity().getColor();
            wildColors += commander.getRules().getAddsWildCardColor() ? 1 : 0;
            for(DeckRule rule : DeckRule.parseAll(commander)) {
                if(rule instanceof DeckRuleColorIdentity && rule.isActiveFor(DeckSection.Commander))
                    ciRules.add((DeckRuleColorIdentity) rule);
            }
        }
        for(Map.Entry<PaperCard, Integer> e : mainPool) {
            PaperCard card = e.getKey();
            if(DeckFormat.allowsOffColorIdentity(ciRules, card.getRules())
                    || DeckFormat.approvesAdditionalColor(ciRules, card.getRules(), cmdCI))
                continue; //Exempted or covered by the commander's DeckRule:ColorIdentity.
            ColorSet missingColors = card.getRules().getColorIdentity().getMissingColors(cmdCI);
            if (missingColors.countColors() > 0) {
                if (missingColors.countColors() <= wildColors) {
                    wildColors -= missingColors.countColors();
                    cmdCI |= missingColors.getColor();
                } else {
                    mainPool.removeAll(card);
                }
            }
        }
    }

    @Override
    public FScreen getScreen() {
        return MatchController.getView();
    }

    @Override
    public boolean leave() {
        pregenToken++;
        pregenInFlight = false;
        pregenDecks = null;
        Adventure.getInstance().renderTransitionScreen = true;
        return super.leave();
    }

    public void initDuels(PlayerSprite playerSprite, EnemySprite enemySprite) {
        initDuels(playerSprite, enemySprite, false, null);
    }

    public void initDuels(PlayerSprite playerSprite, EnemySprite enemySprite, boolean isArena, AdventureEventData eventData) {
        this.player = playerSprite;
        this.enemy = enemySprite;
        //Discard the previous opponent's cached portrait before the next duel.
        enemyAvatar.clear();
        this.isArena = isArena;
        this.eventData = eventData;
        //Each caller sets the layers of its own place after this call.
        setEffectLayers(null, null, false);
        if (eventData != null && eventData.eventRules == null)
            eventData.eventRules = new AdventureEventData.AdventureEventRules(AdventureEventController.EventFormat.Constructed, 1.0f);
        this.arenaBattleChallenge = isArena && Current.player().isHardorInsaneDifficulty();
        if (eventData != null && eventData.registeredDeck != null)
            this.playerDeck = (Deck) eventData.registeredDeck.copyTo("EventDeckCopy");
        else
            this.playerDeck = (Deck) Current.player().getSelectedDeck().copyTo("PlayerDeckCopy");
        this.chaosBattle = this.enemy.getData().copyPlayerDeck && Current.player().isFantasyMode();
        this.AIExtras.clear();
        this.playerExtras.clear();
    }

    /**
     * Decide the opponent's AI profile. An enemy that names a profile in its data gets that one. Otherwise bosses
     * (and the minions that fight next to them) always use the hardest profile, whatever the player has chosen for
     * regular games, and everybody else follows the user's AI setting.
     */
    private String selectAI(String ai, boolean boss) {
        String AI = ""; //Use user settings if it's null.
        if (ai != null) {
            AI = switch (ai.toLowerCase()) { //We use this way to ensure capitalization is exact.
                //We don't want misspellings here.
                case "default" -> "Default";
                case "reckless" -> "Reckless";
                case "cautious" -> "Cautious";
                case "experimental" -> "Experimental";
                case "hard" -> "Hard";
                case "hardest" -> "Hardest";
                default -> ""; //User settings.
            };
        }
        if (AI.isEmpty() && boss) {
            AI = "Hardest";
        }
        return AI;
    }

    private FBufferedImage getFBEnemyAvatar() {
        enemyAvatar.clear(); // Force a redraw of cached profile image
        return enemyAvatar;
    }
}
