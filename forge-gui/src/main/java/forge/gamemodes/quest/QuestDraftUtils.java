package forge.gamemodes.quest;

import forge.deck.Deck;
import forge.deck.DeckGroup;
import forge.deck.DeckSection;
import forge.game.GameRules;
import forge.game.GameType;
import forge.game.player.RegisteredPlayer;
import forge.gamemodes.match.HostedMatch;
import forge.gamemodes.quest.data.QuestPreferences;
import forge.gamemodes.tournament.Tournament;
import forge.gamemodes.tournament.TournamentDecks;
import forge.gamemodes.tournament.system.TournamentPairing;
import forge.gui.GuiBase;
import forge.gui.interfaces.IGuiGame;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.player.GamePlayerUtil;
import forge.util.storage.IStorage;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;

public class QuestDraftUtils {
    public static boolean matchInProgress = false;
    private static boolean waitForUserInput = false;
    /** The round's matches still to be played one after the other. */
    private static final List<TournamentPairing> matchups = new ArrayList<>();

    public enum Mode {
        EMPTY,
        SELECT_TOURNAMENT,
        PREPARE_DECK,
        TOURNAMENT_ACTIVE
    }

    public static void completeDraft(final DeckGroup finishedDraft) {
        final List<Deck> aiDecks = new ArrayList<>(finishedDraft.getAiDecks());
        finishedDraft.getAiDecks().clear();

        for (int i = 0; i < aiDecks.size(); i++) {
            final Deck oldDeck = aiDecks.get(i);
            final Deck namedDeck = new Deck("AI Deck " + i);
            namedDeck.putSection(DeckSection.Main, oldDeck.get(DeckSection.Main));
            namedDeck.putSection(DeckSection.Sideboard, oldDeck.get(DeckSection.Sideboard));
            finishedDraft.getAiDecks().add(namedDeck);
        }

        final IStorage<DeckGroup> draft = FModel.getQuest().getDraftDecks();
        draft.add(finishedDraft);

        FModel.getQuest().save();
    }

    public static String getDeckLegality() {
        if (!FModel.getPreferences().getPrefBoolean(FPref.ENFORCE_DECK_LEGALITY)) {
            return null;
        }

        return GameType.QuestDraft.getDeckFormat().getDeckConformanceProblem(FModel.getQuest().getAssets().getDraftDeckStorage().get(QuestEventDraft.DECK_NAME).getHumanDeck());
    }

    private static Tournament currentTournament() {
        return FModel.getQuest().getAchievements().getCurrentDraft().getTournament();
    }

    /** The current tournament's next match, or null when it is over. */
    private static TournamentPairing nextMatch() {
        return currentTournament().undecided().stream().findFirst().orElse(null);
    }

    public static void startNextMatch(final IGuiGame gui) {
        matchups.clear();
        matchups.addAll(currentTournament().undecided());
        update(gui);
    }

    /** The decks of the current tournament by entrant, the player's first. */
    private static TournamentDecks decks() {
        final DeckGroup group = FModel.getQuest().getDraftDecks().get(QuestEventDraft.DECK_NAME);
        final List<Deck> decks = new ArrayList<>();
        decks.add(group.getHumanDeck());
        decks.addAll(group.getAiDecks());
        return new TournamentDecks(decks);
    }

    /** The players of a match, with the human first if they are in it. */
    private static List<RegisteredPlayer> players(final TournamentPairing pairing) {
        final QuestEventDraft draft = FModel.getQuest().getAchievements().getCurrentDraft();
        final List<Integer> entrants = Tournament.entrants(pairing);
        if (entrants.get(1) == 0) {
            Collections.reverse(entrants);
        }
        return decks().players(draft.getTournament(), entrants, EnumSet.noneOf(GameType.class), entrant -> entrant == 0 ? GamePlayerUtil.getGuiPlayer()
                : GamePlayerUtil.createAiPlayer(draft.getAINames()[entrant - 1], draft.getAIIcons()[entrant - 1]));
    }

    private static GameRules createQuestDraftRuleset() {
        final GameRules rules = new GameRules(GameType.QuestDraft);
        rules.setPlayForAnte(false);
        rules.setMatchAnteRarity(false);
        rules.setGamesPerMatch(3);
        rules.setManaBurn(FModel.getPreferences().getPrefBoolean(FPref.LEGACY_MANABURN));
        rules.setOrderCombatants(FModel.getPreferences().getPrefBoolean(FPref.LEGACY_ORDER_COMBATANTS));
        rules.setUseGrayText(FModel.getPreferences().getPrefBoolean(FPref.UI_GRAY_INACTIVE_TEXT));
        return rules;
    }

    public static void update(final IGuiGame gui) {
        final QuestEventDraft draft = FModel.getQuest().getAchievements().getCurrentDraft();
        // A match may have been decided without a game, or its tournament left
        matchups.retainAll(draft == null ? List.of() : draft.getTournament().undecided());
        if (matchups.isEmpty()) {
            return;
        }

        if (waitForUserInput || matchInProgress) {
            return;
        }

        gui.enableOverlay();

        final TournamentPairing nextMatch = matchups.remove(0);
        final boolean hasHuman = draft.getTournament().hasHuman(nextMatch);

        if (hasHuman) {
            waitForUserInput = true;
        } else {
            if (FModel.getQuestPreferences().getPrefInt(QuestPreferences.QPref.SIMULATE_AI_VS_AI_RESULTS) == 1 || GuiBase.getInterface().isLibgdxPort()) {
                return;
            }
            gui.disableOverlay();
            waitForUserInput = false;
        }

        matchInProgress = true;

        GameRules rules = createQuestDraftRuleset();

        final HostedMatch newMatch = GuiBase.getInterface().hostMatch();
        final List<RegisteredPlayer> players = players(nextMatch);
        newMatch.startMatch(rules, null, players, hasHuman ? players.get(0) : null, GuiBase.getInterface().getNewGuiGame());
    }

    public static void continueMatches(final IGuiGame gui) {
        waitForUserInput = false;
        update(gui);
    }

    public static void cancelFurtherMatches() {
        matchInProgress = false;
        waitForUserInput = false;
        matchups.clear();
    }

    public static boolean isNextMatchAIvsAI() {
        final TournamentPairing next = nextMatch();
        return next != null && !currentTournament().hasHuman(next);
    }

    /** Decides the next match by the players' decks if it is between AIs. Returns false if it is the player's. */
    public static boolean injectRandomMatchOutcome() {
        matchInProgress = true; // prevent the player from trying to start another match before we finish simulating results

        final Tournament tournament = currentTournament();
        final TournamentPairing next = nextMatch();
        if (next == null) {
            // no more matches left to play
            matchInProgress = false;
            return true;
        }

        if (tournament.hasHuman(next)) {
            matchInProgress = false;
            return false;
        }

        tournament.reportWeighted(next, decks().strengths(tournament));

        FModel.getQuest().save();

        matchInProgress = false;

        return true;
    }
}
