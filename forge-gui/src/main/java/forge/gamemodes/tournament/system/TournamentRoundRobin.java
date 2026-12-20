package forge.gamemodes.tournament.system;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@SuppressWarnings("serial")
public class TournamentRoundRobin extends AbstractTournament {
    // Round Robin tournaments where you play everyone in your group/pod. Declare winner or break to top X
    public TournamentRoundRobin(int ttlRnds, int pairingAmount) {
        super(ttlRnds);
        this.playersInPairing = pairingAmount;
        // Don't initialize the tournament if no players are available
    }

    public TournamentRoundRobin(int ttlRnds, List<TournamentPlayer> allPlayers) {
        super(ttlRnds, allPlayers);
        initializeTournament();
    }

    public TournamentRoundRobin(List<TournamentPlayer> allPlayers, int pairingAmount) {
        super(roundsFor(allPlayers.size()), allPlayers);
        this.playersInPairing = pairingAmount;
    }

    public static int roundsFor(int players) {
        return players % 2 == 0 ? players - 1 : players;
    }

    @Override
    public void generateActivePairings() {
        activeRound++;
        activePairings.addAll(pairingsForRound(activeRound));
    }

    /** The pairings of any round, counted from 1. Each round rotates all players but the first by one place, so the schedule is known in advance. */
    public List<TournamentPairing> pairingsForRound(int round) {
        List<TournamentPlayer> order = new ArrayList<>(this.remainingPlayers);
        // A null place is the bye
        if (order.size() % 2 == 1) {
            order.add(null);
        }
        int numPlayers = order.size();
        TournamentPlayer pivot = order.remove(0);
        Collections.rotate(order, -(round - 1));
        order.add(0, pivot);

        List<TournamentPairing> pairings = new ArrayList<>();
        for (int i = 0; i < numPlayers / 2; i++) {
            List<TournamentPlayer> pair = new ArrayList<>();
            TournamentPlayer first = order.get(i);
            TournamentPlayer second = order.get(numPlayers - i - 1);
            if (first != null) {
                pair.add(first);
            }
            if (second != null) {
                pair.add(second);
            }
            TournamentPairing pairing = new TournamentPairing(round, pair);
            pairing.setBye(pair.size() == 1);
            pairings.add(pairing);
        }
        return pairings;
    }

    @Override
    public boolean reportMatchCompletion(TournamentPairing pairing) {
        // Returns whether there are more matches left in this round
        finishMatch(pairing);

        if (pairing.isBye()) {
            pairing.getPairedPlayers().forEach(TournamentPlayer::addBye);
        } else {
            for (TournamentPlayer tp : pairing.getPairedPlayers()) {
                if (!tp.equals(pairing.getWinner())) {
                    tp.addLoss();
                } else {
                    tp.addWin();
                }
            }
        }

        if (activePairings.isEmpty()) {
            completeRound();
            return false;
        }
        return true;
    }

    @Override
    public boolean completeRound() {
        if (activeRound < totalRounds) {
            if (continualPairing) {
                generateActivePairings();
            }
            return true;
        } else {
            endTournament();
            return false;
        }
    }

    @Override
    public void endTournament() {
        this.activePairings.clear();
    }
}
