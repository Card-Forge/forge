package forge.gamemodes.match;

import com.google.common.collect.ImmutableMap;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.google.common.collect.Multimap;
import com.google.common.collect.MultimapBuilder;
import com.google.common.eventbus.Subscribe;
import forge.StaticData;
import forge.card.CardDb;
import forge.deck.Deck;
import forge.item.PaperCard;
import forge.ai.AiProfileUtil;
import forge.ai.LobbyPlayerAi;
import forge.game.*;
import forge.game.event.GameEvent;
import forge.game.event.GameEventSubgameEnd;
import forge.game.event.GameEventSubgameStart;
import forge.game.event.GameEventTurnPhase;
import forge.game.event.IGameEventVisitor;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.game.player.RegisteredPlayer;
import forge.gamemodes.net.NetworkGameEventListener;
import forge.gamemodes.net.ProtocolGuiGame;
import forge.gamemodes.net.server.HostingServer;
import forge.gamemodes.replay.ReplaySession;
import forge.gamemodes.quest.QuestController;
import forge.gui.FThreads;
import forge.gui.GuiBase;
import forge.gui.control.*;
import forge.gui.events.*;
import forge.gui.interfaces.IGuiGame;
import forge.localinstance.properties.ForgePreferences;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.player.GamePlayerUtil;
import forge.player.LobbyPlayerHuman;
import forge.player.PlayerControllerHuman;
import forge.haptic.HapticEngine;
import forge.sound.MusicPlaylist;
import forge.sound.SoundSystem;
import forge.trackable.TrackableCollection;
import forge.util.Localizer;
import forge.util.TextUtil;
import forge.util.collect.FCollectionView;
import org.apache.commons.lang3.StringUtils;

import java.util.*;
import java.util.Map.Entry;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

public class HostedMatch {
    private Match match;
    private Game game;
    private String title;
    private MusicPlaylist matchPlaylist = null;
    private volatile Map<RegisteredPlayer, LobbySlot> seats = Map.of();
    private Runnable startGameHook = null;
    private Runnable endGameHook = null;
    private volatile Runnable onMatchOver = null;
    private final List<PlayerControllerHuman> humanControllers = new CopyOnWriteArrayList<>();
    private Map<RegisteredPlayer, IGuiGame> guis;
    private int humanCount;
    private FControlGamePlayback playbackControl = null;
    private final MatchUiEventVisitor visitor = new MatchUiEventVisitor();
    private final Map<PlayerControllerHuman, NextGameDecision> nextGameDecisions = Maps.newHashMap();
    private volatile boolean isMatchOver = false;
    private volatile boolean hasQuit = false;
    public int subGameCount = 0;

    public HostedMatch() {}

    public void setStartGameHook(Runnable hook) {
        startGameHook = hook;
    }
    public void setEndGameHook(Runnable hook) { endGameHook = hook; }
    public void setOnMatchOver(Runnable callback) { onMatchOver = callback; }

    /** The lobby seats of the players in this match. A player the lobby has no seat for is left out. */
    void setSeats(final Map<RegisteredPlayer, LobbySlot> seats) {
        this.seats = new HashMap<>(seats);
    }
    public Collection<LobbySlot> getSeats() {
        return seats.values();
    }
    public PlayerControllerHuman getController(final LobbySlot seat) {
        for (final PlayerControllerHuman controller : humanControllers) {
            if (controller.getPlayer() != null && seats.get(controller.getPlayer().getRegisteredPlayer()) == seat) {
                return controller;
            }
        }
        return null;
    }

    public static GameRules getDefaultRules(final GameType gameType) {
        final GameRules gameRules = new GameRules(gameType);
        gameRules.setPlayForAnte(FModel.getPreferences().getPrefBoolean(FPref.UI_ANTE));
        gameRules.setMatchAnteRarity(FModel.getPreferences().getPrefBoolean(FPref.UI_ANTE_MATCH_RARITY));
        gameRules.setAnteIncludeBasicLands(FModel.getPreferences().getPrefBoolean(FPref.UI_ANTE_INCLUDE_BASIC_LANDS));
        gameRules.setManaBurn(FModel.getPreferences().getPrefBoolean(FPref.LEGACY_MANABURN));
        gameRules.setOrderCombatants(FModel.getPreferences().getPrefBoolean(FPref.LEGACY_ORDER_COMBATANTS));
        gameRules.setUseGrayText(FModel.getPreferences().getPrefBoolean(FPref.UI_GRAY_INACTIVE_TEXT));
        gameRules.setGamesPerMatch(FModel.getPreferences().getPrefInt(FPref.UI_MATCHES_PER_GAME));
        gameRules.setAllowCheatShuffle(FModel.getPreferences().getPrefBoolean(FPref.UI_ENABLE_AI_CHEATS));
        switch (AiProfileUtil.getAISideboardingMode()) {
            case Off:
                gameRules.setAISideboardingEnabled(false);
                gameRules.setSideboardForAI(false);
                break;
            case AI:
                gameRules.setAISideboardingEnabled(true);
                gameRules.setSideboardForAI(false);
                break;
            case HumanForAI:
                gameRules.setAISideboardingEnabled(true);
                gameRules.setSideboardForAI(true);
                break;
        }
        return gameRules;
    }

    public void startMatch(final GameType gameType, final Set<GameType> appliedVariants, final List<RegisteredPlayer> players, final RegisteredPlayer human, final IGuiGame gui) {
        startMatch(getDefaultRules(gameType), appliedVariants, players, human, gui);
    }
    public void startMatch(final GameType gameType, final Set<GameType> appliedVariants, final List<RegisteredPlayer> players, final Map<RegisteredPlayer, IGuiGame> guis) {
        startMatch(getDefaultRules(gameType), appliedVariants, players, guis, null);
    }
    public void startMatch(final GameRules gameRules, final Set<GameType> appliedVariants, final List<RegisteredPlayer> players, final RegisteredPlayer human, final IGuiGame gui) {
        startMatch(gameRules, appliedVariants, players, human == null || gui == null ? null : ImmutableMap.of(human, gui), null);
    }
    public void startMatch(final GameRules gameRules, final Set<GameType> appliedVariants, final List<RegisteredPlayer> players, final Map<RegisteredPlayer, IGuiGame> guis, final MusicPlaylist playlist) {
        if (gameRules == null || gameRules.getGameType() == null || players == null || players.isEmpty()) {
            throw new IllegalArgumentException();
        }

        isMatchOver = false;
        this.guis = guis == null ? ImmutableMap.of() : guis;
        final boolean useRandomFoil = FModel.getPreferences().getPrefBoolean(FPref.UI_RANDOM_FOIL);
        for (final RegisteredPlayer rp : players) {
            rp.setRandomFoil(useRandomFoil);
        }

        if (appliedVariants != null && !appliedVariants.isEmpty()) {
            gameRules.setAppliedVariants(appliedVariants);
        }

        final List<RegisteredPlayer> sortedPlayers = Lists.newArrayList(players);
        // teammates must keep their adjacent seats (CR 805.1)
        if (!gameRules.hasSharedTeamTurns()) {
            sortedPlayers.sort((p1, p2) -> {
                final int v1 = p1.getPlayer() instanceof LobbyPlayerHuman ? 0 : 1;
                final int v2 = p2.getPlayer() instanceof LobbyPlayerHuman ? 0 : 1;
                return Integer.compare(v1, v2);
            });
        }

        if (sortedPlayers.size() == 2) {
            title = TextUtil.concatNoSpace(sortedPlayers.get(0).getPlayer().getName(), " vs ", sortedPlayers.get(1).getPlayer().getName());
        } else {
            title = TextUtil.concatNoSpace("Multiplayer Game (", String.valueOf(sortedPlayers.size()), " players)");
        }
        this.match = new Match(gameRules, sortedPlayers, title);
        if (isPlayedHere()) {
            this.match.subscribeToEvents(SoundSystem.instance);
        }
        this.match.subscribeToEvents(HapticEngine.instance);
        this.match.subscribeToEvents(visitor);
        this.matchPlaylist = playlist;
        startGame();
    }

    // authored opponent decks keep cards the player excluded, so this says so once per deck each session
    private static final Set<String> warnedDecks = Collections.synchronizedSet(new HashSet<>());

    private List<IGuiGame> localGuis() {
        return guis.values().stream().filter(gui -> !(gui instanceof ProtocolGuiGame)).collect(Collectors.toList());
    }

    /** Whether someone plays this match on this machine, or watches one that only the AI plays. */
    private boolean isPlayedHere() {
        return guis.isEmpty() || !localGuis().isEmpty();
    }

    private void warnOfExcludedCards() {
        List<IGuiGame> localGuis = localGuis();
        if (localGuis.isEmpty() || CardDb.areExclusionsLifted()) {
            return;
        }
        for (RegisteredPlayer rp : match.getPlayers()) {
            Deck deck = rp.getDeck();
            if (!(rp.getPlayer() instanceof LobbyPlayerAi) || deck == null || StringUtils.isBlank(deck.getName())
                    || warnedDecks.contains(deck.getName())) {
                continue;
            }
            boolean excluded = deck.getAllCardsInASinglePool().toFlatList().stream().anyMatch(HostedMatch::isExcludedCard);
            if (excluded && warnedDecks.add(deck.getName())) {
                String message = Localizer.getInstance().getMessage("lblDeckHasExcludedCards", rp.getPlayer().getName());
                String title = Localizer.getInstance().getMessage("lblExcludedSets");
                localGuis.forEach(gui -> gui.message(message, title));
            }
        }
    }

    // hidden, or with every print excluded so no allowed art can stand in
    private static boolean isExcludedCard(PaperCard card) {
        StaticData db = FModel.getMagicDb();
        CardDb cards = card.getRules().isVariant() ? db.getVariantCards() : db.getCommonCards();
        return cards.isHidden(card) || cards.hasPrintExclusion() && !cards.canExcludePrints(cards.getAllCards(card.getRules()));
    }

    public void continueMatch() {
        if (hasQuit) { return; }
        endCurrentGame();
        startGame();
    }

    public void restartMatch() {
        if (hasQuit) { return; }
        endCurrentGame();
        startMatch(match.getRules(), null, match.getPlayers(), this.guis, this.matchPlaylist);
    }

    public void startGame() {
        nextGameDecisions.clear();
        if (isPlayedHere()) {
            SoundSystem.instance.setBackgroundMusic(this.matchPlaylist == null ? MusicPlaylist.MATCH : this.matchPlaylist);
        }

        game = match.createGame();
        //game.EXPERIMENTAL_RESTORE_SNAPSHOT = FModel.getPreferences().getPrefBoolean(FPref.MATCH_EXPERIMENTAL_RESTORE);
        game.AI_TIMEOUT = FModel.getPreferences().getPrefInt(FPref.MATCH_AI_TIMEOUT);
        game.AI_FLAT_MONTE_CARLO = FModel.getPreferences().getPrefBoolean(FPref.MATCH_AI_FLAT_MONTE_CARLO);
        // Desktop auto-detection: phones and tablets keep the light settings, a PC gets the maximum strength.
        game.AI_FLAT_MONTE_CARLO_MAX = !forge.gui.GuiBase.isMobile();
        // ...and a phone gets the lite settings (attack search, cheap lookahead) instead of the bare profile values.
        game.AI_FLAT_MONTE_CARLO_LITE = forge.gui.GuiBase.isMobile();

        StaticData.instance().setSourceImageForClone(FModel.getPreferences().getPrefBoolean(FPref.UI_CLONE_MODE_SOURCE));

        if (game.getRules().getGameType() == GameType.Quest) {
            final QuestController qc = FModel.getQuest();
            // Reset new list when the Match round starts, not when each game starts
            if (game.getMatch().getOutcomes().isEmpty()) {
                qc.getCards().resetNewList();
            }
            qc.setActiveGame(game);
            game.subscribeToEvents(qc); // this one listens to player's mulligans ATM
        }

        // SoundSystem receives GameEvents via handleGameEvent() on each GUI,
        // so it doesn't need a direct event bus subscription here.
        // (It still subscribes to the Match bus for UiEvent sounds like blocker assignment.)

        // This logs game actions to NetworkLogConfig for debugging network games
        if (HostingServer.isHosting()) {
            game.subscribeToEvents(new NetworkGameEventListener());
        }

        final FCollectionView<Player> players = game.getPlayers();
        final String[] avatarIndices = FModel.getPreferences().getPref(FPref.UI_AVATARS).split(",");
        final String[] sleeveIndices = FModel.getPreferences().getPref(FPref.UI_SLEEVES).split(",");
        final GameView gameView = getGameView();

        humanCount = 0;
        final Multimap<IGuiGame, PlayerView> playersPerGui = MultimapBuilder.hashKeys().arrayListValues().build();
        for (int iPlayer = 0; iPlayer < players.size(); iPlayer++) {
            final RegisteredPlayer rp = match.getPlayers().get(iPlayer);
            final Player p = players.get(iPlayer);

            p.getLobbyPlayer().setAvatarIndex(rp.getPlayer().getAvatarIndex());
            if (p.getLobbyPlayer().getAvatarIndex() == -1) {
                if (iPlayer < avatarIndices.length) {
                    p.getLobbyPlayer().setAvatarIndex(Integer.parseInt(avatarIndices[iPlayer]));
                } else {
                    p.getLobbyPlayer().setAvatarIndex(0);
                }
            }
            p.updateAvatar();
            p.getLobbyPlayer().setSleeveIndex(rp.getPlayer().getSleeveIndex());
            if (p.getLobbyPlayer().getSleeveIndex() == -1) {
                if (iPlayer < sleeveIndices.length) {
                    p.getLobbyPlayer().setSleeveIndex(Integer.parseInt(sleeveIndices[iPlayer]));
                } else {
                    p.getLobbyPlayer().setSleeveIndex(0);
                }
            }
            p.updateSleeve();

            if (p.getController() instanceof PlayerControllerHuman humanController) {
                final IGuiGame gui = guis.get(p.getRegisteredPlayer());
                humanController.setGui(gui);
                gui.setGameView(gameView);
                gui.setOriginalGameController(p.getView(), humanController);

                if (gui instanceof forge.gamemodes.net.ProtocolGuiGame ngg) {
                    GameEventForwarder forwarder = new GameEventForwarder(gui);
                    ngg.setForwarder(forwarder);
                    game.subscribeToEvents(forwarder);
                } else {
                    game.subscribeToEvents(new FControlGameEventHandler(humanController));
                }
                game.subscribeToEvents(humanController.getYieldController());
                playersPerGui.put(gui, p.getView());

                humanControllers.add(humanController);
                humanCount++;
            }
        }

        // Register each remote client's event forwarder as an observer on ALL human
        // players' InputQueues. This ensures events are flushed on the game thread
        // before it blocks for input (e.g. host plays a land and retains priority).
        for (PlayerControllerHuman hc : humanControllers) {
            if (hc.getGui() instanceof forge.gamemodes.net.ProtocolGuiGame ngg) {
                GameEventForwarder fwd = ngg.getForwarder();
                if (fwd != null) {
                    for (PlayerControllerHuman allHc : humanControllers) {
                        allHc.getInputQueue().addObserver(fwd);
                    }
                }
            }
        }

        final ReplaySession replay = ReplaySession.begin(game, humanControllers);

        for (final Entry<IGuiGame, Collection<PlayerView>> e : playersPerGui.asMap().entrySet()) {
            e.getKey().openView(new TrackableCollection<>(e.getValue()));
        }

        if (humanCount == 0) { //watch game but do not participate
            final IGuiGame gui = GuiBase.getInterface().getNewGuiGame();
            gui.setGameView(gameView);
            registerSpectator(gui, new WatchLocalGame(game, new LobbyPlayerHuman("Spectator"), gui));
        }

        //prompt user for player one name if needed
        if (StringUtils.isBlank(FModel.getPreferences().getPref(FPref.PLAYER_NAME)) && humanCount == 1) {
            GamePlayerUtil.setPlayerName();
        }

        //ensure opponents set properly
        for (final Player p : players) {
            p.updateOpponentsForView();
        }

        // It's important to run match in a different thread to allow GUI inputs to be invoked from inside game. 
        // Game is set on pause while gui player takes decisions
        game.getAction().invoke(() -> {
            // Capture the current game in a local so this lambda keeps operating on the
            // game it started even if another thread (e.g. the EDT handling a player's
            // "quit"/"continue" decision via addNextGameDecision -> endCurrentGame())
            // concurrently clears the `game` field while match.startGame() is wrapping up.
            final Game currentGame = game;

            if (humanCount == 0) {
                // Create FControlGamePlayback in game thread to allow pausing
                playbackControl = new FControlGamePlayback(humanControllers.get(0));
                playbackControl.setGame(currentGame);
                currentGame.subscribeToEvents(playbackControl);
            }
            warnOfExcludedCards();
            // Actually start the game!
            try {
                match.startGame(currentGame, startGameHook);
            } catch (final RuntimeException | Error ex) {
                if (replay != null) {
                    replay.abort();
                }
                throw ex;
            }
            // Set before the clients hear that the game is over, because their answer can quit or restart the match
            isMatchOver = match.isMatchOver();
            // this function waits?
            if (endGameHook != null) {
                endGameHook.run();
            }

            // Flush any buffered game events to remote clients so they receive
            // GameEventGameOutcome and GameEventGameFinished before we proceed.
            for (PlayerControllerHuman hc : humanControllers) {
                if (hc.getGui() instanceof forge.gamemodes.net.ProtocolGuiGame ngg) {
                    GameEventForwarder fwd = ngg.getForwarder();
                    if (fwd != null) {
                        fwd.flush();
                    }
                }
            }

            if (replay != null) {
                replay.finish();
            }

            // After game is over...
            quitIfAbandoned();
            if (humanCount == 0) {
                // ... if no human players, let AI decide next game
                if (currentGame.getRules().getGameType() == GameType.Constructed) {
                    // Dramatic interlude to signal end of game.
                    FThreads.delayInEDT(3000, () -> {
                        if (isMatchOver) {
                            // Leave match-end overview open for spectator.
                        } else {
                            addNextGameDecision(null, NextGameDecision.CONTINUE);
                        }
                    });
                } else if (isMatchOver) {
                    addNextGameDecision(null, NextGameDecision.QUIT);
                } else {
                    addNextGameDecision(null, NextGameDecision.CONTINUE);
                }
            }
        });
    }

    public void registerSpectator(final IGuiGame gui) {
        final PlayerControllerHuman humanController = new WatchLocalGame(game, null, gui);
        registerSpectator(gui, humanController);
    }
    public void registerSpectator(final IGuiGame gui, final PlayerControllerHuman humanController) {
        gui.setSpectator(humanController);
        gui.openView(null);
        game.subscribeToEvents(new FControlGameEventHandler(humanController));
        humanControllers.add(humanController);
    }

    public Game getGame() {
        return game;
    }
    public Match getMatch() {
        return match;
    }
    public GameView getGameView() {
        return game == null ? null : game.getView();
    }

    // Recomputes the "X vs Y" match title from the players' current in-game names
    // and re-pushes it to any open guis. Needed after a puzzle renames a player
    // (e.g. via AIName) since the title is normally captured once at match start,
    // before the puzzle's GameState has been applied.
    public void refreshTitle() {
        if (game == null || match == null) {
            return;
        }
        final FCollectionView<Player> players = game.getPlayers();
        if (players.size() != 2) {
            return;
        }
        match.setTitle(TextUtil.concatNoSpace(players.get(0).getName(), " vs ", players.get(1).getName()));

        final GameView gameView = getGameView();
        if (gameView == null) {
            return;
        }
        gameView.updateTitle();

        FThreads.invokeInEdtNowOrLater(() -> {
            for (final IGuiGame gui : guis.values()) {
                gui.setGameView(gameView);
            }
        });
    }

    public void endCurrentGame() {
        if (game == null) { return; }
        boolean isMatchOver = game.getView().isMatchOver();

        game = null;

        for (final PlayerControllerHuman humanController : humanControllers) {
            if (humanController.getGui() instanceof forge.gamemodes.net.ProtocolGuiGame ngg) {
                GameEventForwarder fwd = ngg.getForwarder();
                if (fwd != null) {
                    for (PlayerControllerHuman allHc : humanControllers) {
                        allHc.getInputQueue().deleteObserver(fwd);
                    }
                }
                ngg.shutdownForwarder();
            }
            humanController.getGui().setGameSpeed(PlaybackSpeed.NORMAL);
            humanController.getYieldController().clearAutoYields();

            //conceded
            if (humanCount > 0 || !GuiBase.getInterface().isLibgdxPort() || !isMatchOver) {
                humanController.getGui().afterGameEnd();
            }
            humanController.getGui().updateDayTime(null);
        }
        humanControllers.clear();

        // Force GC here rather than in Match.startGame so it runs ONLY for
        // GUI-hosted matches — headless AI sims (DeckBattler, SimulateMatch,
        // quest-draft bracket) build Match directly and bypass HostedMatch.
        // Runs after game=null + afterGameEnd above, so the finished game's
        // whole object graph is collectible (more than a gc while it's still
        // referenced). iOS only: it keeps the iPad under its jetsam ceiling
        // across the games of a multi-game Commander match; other platforms
        // don't need it and shouldn't pay the GC stall.
        if (GuiBase.isIOS()) {
            System.gc();
        }
    }

    public void pause() {
        final ForgePreferences prefs = FModel.getPreferences();
        if (prefs == null) { return; } //do nothing if prefs haven't been initialized yet

        //pause playback if needed
        if (prefs.getPrefBoolean(FPref.UI_PAUSE_WHILE_MINIMIZED) && playbackControl != null) {
            playbackControl.getInput().pause();
        }
    }

    public void resume() {
        // Doesn't need to do anything right now
    }

    public boolean isMatchOver() {
        return isMatchOver;
    }

    public GameOutcome.AnteResult getAnteResult(RegisteredPlayer player) {
        return match.getAnteResult(player);
    }

    private final class MatchUiEventVisitor extends IGameEventVisitor.Base<Void> implements IUiEventVisitor<Void> {
        @Override
        public Void visit(final UiEventBlockerAssigned event) {
            for (final PlayerControllerHuman humanController : humanControllers) {
                humanController.getGui().updateCard(event.blocker());
            }
            return null;
        }

        @Override
        public Void visit(final UiEventAttackerDeclared event) {
            for (final PlayerControllerHuman humanController : humanControllers) {
                humanController.getGui().updateCard(event.attacker());
            }
            return null;
        }

        @Override
        public Void visit(final UiEventNextGameDecision event) {
            addNextGameDecision(event.controller(), event.decision());
            return null;
        }

        @Override
        public Void visit(final GameEventSubgameStart event) {
            subGameCount++;

            final GameView gameView = event.subgame().getView();

            Runnable switchGameView = () -> {
                for (final Player p : event.subgame().getPlayers()) {
                    if (p.getController() instanceof PlayerControllerHuman humanController) {
                        final IGuiGame gui = guis.get(p.getRegisteredPlayer());
                        humanController.setGui(gui);
                        gui.setGameView(gameView);
                        gui.setOriginalGameController(p.getView(), humanController);
                        gui.openView(new TrackableCollection<>(p.getView()));
                        gui.setGameView(gameView);
                        event.subgame().subscribeToEvents(new FControlGameEventHandler(humanController));
                        event.subgame().subscribeToEvents(humanController.getYieldController());
                        gui.message(event.message());
                    }
                }
            };
            if (GuiBase.getInterface().isLibgdxPort())
                GuiBase.getInterface().invokeInEdtNow(switchGameView);
            else
                GuiBase.getInterface().invokeInEdtAndWait(switchGameView);

            //ensure opponents set properly
            for (final Player p : event.subgame().getPlayers()) {
                p.updateOpponentsForView();
            }

            return null;
        }

        @Override
        public Void visit(final GameEventSubgameEnd event) {
            final GameView gameView = event.maingame().getView();
            Runnable switchGameView = () -> {
                for (final Player p : event.maingame().getPlayers()) {
                    if (p.getController() instanceof PlayerControllerHuman humanController) {
                        final IGuiGame gui = guis.get(p.getRegisteredPlayer());
                        gui.setGameView(gameView);
                        gui.setOriginalGameController(p.getView(), humanController);
                        gui.openView(new TrackableCollection<>(p.getView()));
                        gui.setGameView(gameView);
                        gui.handleGameEvent(new GameEventTurnPhase(
                                gameView.getPlayerTurn(), gameView.getPhase(), ""));
                        gui.message(event.message());
                    }
                }
            };
            if (GuiBase.getInterface().isLibgdxPort())
                GuiBase.getInterface().invokeInEdtNow(switchGameView);
            else
                GuiBase.getInterface().invokeInEdtAndWait(switchGameView);

            return null;
        }

        @Subscribe
        public void receiveEvent(final UiEvent evt) {
            try {
                evt.visit(this);
            } catch (Exception e) {
                System.out.println(e.getMessage());
                e.printStackTrace();
            }
        }

        @Subscribe
        public void receiveGameEvent(final GameEvent evt) {
            try {
                evt.visit(this);
            } catch (Exception e) {
                System.out.println(e.getMessage());
                e.printStackTrace();
            }
        }
    }

    private static boolean stillPlaying(final PlayerControllerHuman controller) {
        // A spectator's controller has no player
        return controller.getPlayer() == null || controller.getPlayer().getOriginalLobbyPlayer() == controller.getLobbyPlayer();
    }

    private synchronized void addNextGameDecision(final PlayerControllerHuman controller, final NextGameDecision decision) {
        if (decision == NextGameDecision.QUIT) {
            quit();
            return; // if any player chooses quit, quit the match
        }

        nextGameDecisions.put(controller, decision);
        tallyNextGameDecisions();
    }

    public void quit() {
        FThreads.invokeInEdtNowOrLater(() -> {
            if (hasQuit) { return; }
            hasQuit = true;
            try {
                endCurrentGame();
            } finally {
                // The lobby frees the match's seats here, and nothing quits a match twice
                isMatchOver = true;
                if (onMatchOver != null) {
                    onMatchOver.run();
                }
            }
        });
    }

    /**
     * Quits between games once the AI has every seat for good, because nobody is left to start the next game.
     * A player who only lent the AI their seat still holds its slot, and can still continue the match.
     */
    public void quitIfAbandoned() {
        final Game lastGame = game;
        if (lastGame != null && lastGame.isGameOver() && !seats.isEmpty()
                && humanControllers.stream().noneMatch(HostedMatch::stillPlaying)
                && seats.values().stream().allMatch(seat -> seat.getType() == LobbySlotType.AI || seat.getType() == LobbySlotType.OPEN)) {
            quit();
        }
    }

    /** Starts the next game once every human still playing has chosen. A seat the AI took over is not waited for. */
    public synchronized void tallyNextGameDecisions() {
        nextGameDecisions.keySet().removeIf(c -> c != null && !stillPlaying(c));
        if (nextGameDecisions.isEmpty() || nextGameDecisions.size() < humanControllers.stream().filter(HostedMatch::stillPlaying).count()) {
            return;
        }

        int newMatch = 0, continueMatch = 0;
        for (final NextGameDecision dec : nextGameDecisions.values()) {
            switch (dec) {
            case CONTINUE:
                continueMatch++;
                break;
            case NEW:
                newMatch++;
                break;
            default:
            }
        }

        if (continueMatch >= newMatch) {
            FThreads.invokeInEdtNowOrLater(this::continueMatch);
        } else {
            FThreads.invokeInEdtNowOrLater(this::restartMatch);
        }
    }

    public List<PlayerControllerHuman> getHumanControllers(){
        return humanControllers;
    }
}
