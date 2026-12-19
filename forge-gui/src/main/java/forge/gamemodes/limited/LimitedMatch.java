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
package forge.gamemodes.limited;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import forge.LobbyPlayer;
import forge.deck.Deck;
import forge.deck.DeckGroup;
import forge.game.GameOutcome;
import forge.game.GameType;
import forge.game.GameView;
import forge.game.player.RegisteredPlayer;
import forge.gamemodes.match.HostedMatch;
import forge.gui.GuiBase;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.player.GamePlayerUtil;
import forge.gui.util.SOptionPane;
import forge.util.Aggregates;
import forge.util.Localizer;

/**
 * Starts matches between a saved limited deck and the AI decks drafted or built alongside it,
 * either as a single match, as a gauntlet of rounds or as a round robin against the whole pod.
 */
public class LimitedMatch {
    private HostedMatch hostedMatch = null;
    private int rounds;
    private Deck humanDeck;
    private int currentRound;
    private int wins;
    private int losses;
    private boolean gauntlet;
    private LimitedRoundRobin roundRobin;
    private LimitedRoundRobin.Pairing roundRobinPairing;
    /** Set while round robin AI matches are being simulated, so a second run cannot start alongside. */
    private final AtomicBoolean roundRobinBusy = new AtomicBoolean();
    private GameType gameType;
    private final List<Deck> aiOpponents = new ArrayList<>();

    public LimitedMatch() {
        currentRound = 1;
        wins = 0;
        losses = 0;
    }

    /**
     * Resets the tournament.
     */
    public void resetCurrentRound() {
        wins = 0;
        losses = 0;
        currentRound = 1;
    }

    /**
     * Advances the tournament to the next round.
     */
    public void nextRound() {
        System.out.println("Moving from round " + currentRound + " to round " +  (currentRound + 1) + " of " + rounds);
        if (hostedMatch == null) {
            throw new IllegalStateException("Cannot advance round when no match has been hosted.");
        }

        if (currentRound >= rounds) {
            currentRound = rounds - 1;
            return;
        }

        currentRound++;
        hostedMatch.endCurrentGame();
        startRound();
    }

    /**
     * @param mode Draft (or CommanderDraft, whose decks are saved with the drafts), Sealed or Winston
     * @return the AI decks saved with {@code humanDeck0}, or an empty list for an event deck that has none
     */
    public List<Deck> getAiDecks(final GameType mode, final Deck humanDeck0) {
        final DeckGroup group = switch (mode) {
            case Draft, CommanderDraft -> FModel.getDecks().getDraft().get(humanDeck0.getName());
            case Sealed -> FModel.getDecks().getSealed().get(humanDeck0.getName());
            case Winston -> FModel.getDecks().getWinston().get(humanDeck0.getName());
            default -> throw new IllegalArgumentException("No saved AI decks for " + mode);
        };
        return group == null ? Collections.emptyList() : group.getAiDecks();
    }

    /**
     * @return the reason {@code deck} cannot be played in {@code mode}, or null when it can or legality is not enforced
     */
    public String getDeckProblem(final GameType mode, final Deck deck) {
        if (!FModel.getPreferences().getPrefBoolean(FPref.ENFORCE_DECK_LEGALITY)) {
            return null;
        }
        return resolveGameType(mode, deck).getDeckFormat().getDeckConformanceProblem(deck);
    }

    public void startMatch(final GameType mode, final Deck humanDeck0, final List<Deck> opponents) {
        humanDeck = humanDeck0;
        gameType = resolveGameType(mode, humanDeck0);
        gauntlet = false;
        roundRobin = null;
        host(opponents);
    }

    /**
     * Plays the AI decks saved with {@code humanDeck0} in order, one per round.
     * A single round is played against a random AI deck.
     */
    public void launchGauntlet(final GameType mode, final Deck humanDeck0, final int rounds0) {
        final List<Deck> aiDecks = getAiDecks(mode, humanDeck0);
        humanDeck = humanDeck0;
        gameType = resolveGameType(mode, humanDeck0);
        gauntlet = true;
        roundRobin = null;
        aiOpponents.clear();

        if (rounds0 == 1) {
            rounds = 1;
            aiOpponents.add(aiDecks.get(Aggregates.randomInt(0, aiDecks.size() - 1)));
        } else {
            rounds = Math.min(rounds0, aiDecks.size());
            aiOpponents.addAll(aiDecks.subList(0, rounds));
        }

        resetCurrentRound();
        startRound();
    }

    private void startRound() {
        host(Collections.singletonList(aiOpponents.get(currentRound - 1)));
    }

    private void host(final List<Deck> opponents) {
        host(opponents, null);
    }

    private void host(final List<Deck> opponents, final String opponentName) {
        final List<RegisteredPlayer> players = new ArrayList<>();
        final RegisteredPlayer human = register(humanDeck).setPlayer(GamePlayerUtil.getGuiPlayer());
        players.add(human);
        for (final Deck aiDeck : opponents) {
            players.add(register(aiDeck).setPlayer(opponentName == null
                    ? GamePlayerUtil.createAiPlayer() : GamePlayerUtil.createAiPlayer(opponentName)));
        }

        hostedMatch = GuiBase.getInterface().hostMatch();
        hostedMatch.startMatch(gameType, gameType == GameType.CommanderDraft ? EnumSet.of(GameType.Commander) : null,
                players, human, GuiBase.getInterface().getNewGuiGame());
    }

    private RegisteredPlayer register(final Deck deck) {
        final RegisteredPlayer player = gameType == GameType.CommanderDraft
                ? RegisteredPlayer.forCommander(deck) : new RegisteredPlayer(deck);
        player.assignConspiracies();
        return player;
    }

    private static GameType resolveGameType(final GameType mode, final Deck deck) {
        return mode == GameType.Draft && CommanderDraftUtil.isCommanderDraftDeck(deck) ? GameType.CommanderDraft : mode;
    }

    /**
     * Returns the total number of rounds in the tournament.
     * @return int, number of rounds in the tournament
     */
    public final int getRounds() {
        return rounds;
    }

    /**
     * Returns the number of the current round in the tournament.
     * @return int, number of rounds in the tournament
     */
    public final int getCurrentRound() {
        return currentRound;
    }

    /**
     * Adds a game win to the tournament statistics.
     */
    public void addWin() {
        wins++;
    }

    /**
     * Adds a game loss to the tournament statistics.
     */
    public void addLoss() {
        losses++;
    }

    /**
     * The total number of won games in this tournament.
     * @return int, number of wins
     */
    public final int getWins() {
        return wins;
    }

    /**
     * The total number of lost games in this tournament.
     * @return int, numer of losses
     */
    public final int getLosses() {
        return losses;
    }

    /**
     * @return true when {@code game} is a round of the gauntlet this class is running
     */
    public final boolean isGauntletRound(final GameView game) {
        return (gauntlet || roundRobin != null) && hostedMatch != null && hostedMatch.getGameView() == game;
    }

    //========== round robin

    /** @return the saved round robin of {@code humanDeck0}, or null if it has none */
    public LimitedRoundRobin loadRoundRobin(final GameType mode, final Deck humanDeck0) {
        return LimitedRoundRobin.load(resolveGameType(mode, humanDeck0), humanDeck0.getName());
    }

    /**
     * Makes the round robin of {@code humanDeck0} the current event: the saved one when {@code resume} is true and
     * there is one, otherwise a new one against every AI deck of its pod (replacing any saved one).
     *
     * @return the event, or null when the deck has no AI decks to play
     */
    public LimitedRoundRobin beginRoundRobin(final GameType mode, final Deck humanDeck0, final boolean resume) {
        final List<Deck> aiDecks = getAiDecks(mode, humanDeck0);
        if (aiDecks.isEmpty()) {
            return null;
        }
        humanDeck = humanDeck0;
        gameType = resolveGameType(mode, humanDeck0);
        gauntlet = false;
        LimitedRoundRobin rr = resume ? LimitedRoundRobin.load(gameType, humanDeck0.getName()) : null;
        if (rr != null && rr.getAiCount() != aiDecks.size()) {
            rr = null; // the pod changed since it was saved: its schedule no longer fits
        }
        if (rr == null) {
            rr = LimitedRoundRobin.create(gameType, humanDeck0.getName(), GamePlayerUtil.getGuiPlayer().getName(), aiDecks.size());
        }
        roundRobin = rr;
        roundRobinPairing = null;
        resetCurrentRound();
        rounds = rr.getRounds();
        currentRound = rr.getCurrentRound();
        return rr;
    }

    /**
     * Asks how to start the round robin of {@code humanDeck0} when it has a saved one: resume it, check its standings
     * or start a new one. Shows dialogs that wait for an answer: on mobile, call it from a background thread.
     *
     * @return true to resume the saved event, false to start a new one, null when cancelled
     */
    public Boolean askRoundRobinStart(final GameType mode, final Deck humanDeck0) {
        final LimitedRoundRobin saved = loadRoundRobin(mode, humanDeck0);
        if (saved == null || saved.getAiCount() != getAiDecks(mode, humanDeck0).size()) {
            return Boolean.FALSE; // nothing saved, or the pod changed since and its schedule no longer fits
        }
        final Localizer localizer = Localizer.getInstance();
        final String resume = localizer.getMessage("lblRoundRobinResume");
        final String standings = localizer.getMessage("lblRoundRobinViewStandings");
        final String startNew = localizer.getMessage("lblRoundRobinStartNew");
        final String cancel = localizer.getMessage("lblCancel");
        final List<String> options = new ArrayList<>();
        if (!saved.isOver()) {
            options.add(resume);
        }
        options.add(standings);
        options.add(startNew);
        options.add(cancel);
        final String message = saved.isOver()
                ? localizer.getMessage("lblRoundRobinSavedOver", String.valueOf(saved.getHumanRank()), String.valueOf(saved.getAiCount() + 1))
                : localizer.getMessage("lblRoundRobinSavedInProgress", String.valueOf(saved.getCurrentRound()), String.valueOf(saved.getRounds()));
        while (true) {
            final int choice = SOptionPane.showOptionDialog(message, localizer.getMessage("lblRoundRobin"),
                    SOptionPane.QUESTION_ICON, options, 0);
            if (choice < 0 || choice >= options.size()) {
                return null;
            }
            final String picked = options.get(choice);
            if (picked.equals(resume)) {
                return Boolean.TRUE;
            }
            if (picked.equals(startNew)) {
                return Boolean.FALSE;
            }
            if (!picked.equals(standings)) {
                return null;
            }
            showRoundRobinStandings(saved);
        }
    }

    /** Shows the standings of {@code rr} and the results of the human's matches in a dialog. */
    public static void showRoundRobinStandings(final LimitedRoundRobin rr) {
        final Localizer localizer = Localizer.getInstance();
        final String results = rr.getHumanResultsText();
        SOptionPane.showMessageDialog(rr.getStandingsText() + (results.isEmpty() ? "" : "\n\n" + results),
                localizer.getMessage("lblRoundRobinStandingsTitle", rr.getDeckName()), SOptionPane.INFORMATION_ICON);
    }

    /**
     * Claims the round robin for a run (simulating its AI matches, then starting the human's match).
     * @return false when a run is already going on: the caller must not start another one
     */
    public boolean tryBeginRoundRobinRun() {
        return roundRobinBusy.compareAndSet(false, true);
    }

    /** Ends the run claimed by {@link #tryBeginRoundRobinRun()}. */
    public void endRoundRobinRun() {
        roundRobinBusy.set(false);
    }

    public boolean isRoundRobinRunning() {
        return roundRobinBusy.get();
    }

    public final LimitedRoundRobin getRoundRobin() {
        return roundRobin;
    }

    public final boolean isRoundRobin() {
        return roundRobin != null;
    }

    /**
     * Simulates the AI matches that come before the human's next match of the current round robin. Slow: call it
     * from a background thread, then {@link #hostRoundRobinMatch()} from the GUI thread.
     */
    public void simulateRoundRobinAiMatches(final Consumer<String> progress) {
        if (roundRobin != null) {
            roundRobin.simulateAiMatches(getAiDecks(gameType, humanDeck), progress);
        }
    }

    /**
     * Starts the human's next match of the current round robin.
     * @return false when the human has no match left to play
     */
    public boolean hostRoundRobinMatch() {
        if (roundRobin == null) {
            return false;
        }
        final LimitedRoundRobin.Pairing next = roundRobin.getNextHumanPairing();
        if (next == null) {
            return false;
        }
        roundRobinPairing = next;
        currentRound = next.round;
        final int opponent = next.opponentOf(0);
        host(Collections.singletonList(getAiDecks(gameType, humanDeck).get(opponent - 1)), roundRobin.getName(opponent));
        return true;
    }

    /** Saves the result of the round robin match that just ended. Does nothing if it was saved already. */
    public void recordRoundRobinMatch(final GameView game) {
        if (roundRobin == null || roundRobinPairing == null || roundRobinPairing.isDone() || !game.isMatchOver()) {
            return;
        }
        final LobbyPlayer human = GamePlayerUtil.getGuiPlayer();
        int humanWins = 0, opponentWins = 0, draws = 0;
        for (final GameOutcome outcome : game.getOutcomesOfMatch()) {
            final LobbyPlayer winner = outcome.getWinningLobbyPlayer();
            if (winner == null) {
                draws++;
            } else if (winner.equals(human)) {
                humanWins++;
            } else {
                opponentWins++;
            }
        }
        roundRobin.recordHumanResult(roundRobinPairing, humanWins, opponentWins, draws);
    }

    /** Closes the round robin match that just ended, before the next AI matches are simulated. */
    public void endRoundRobinMatch() {
        if (hostedMatch != null) {
            hostedMatch.endCurrentGame();
        }
    }

}
