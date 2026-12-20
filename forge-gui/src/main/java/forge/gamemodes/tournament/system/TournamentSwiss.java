package forge.gamemodes.tournament.system;

import java.util.*;

import com.google.common.collect.Lists;

@SuppressWarnings("serial")
public class TournamentSwiss extends AbstractTournament {
    // Basically allow each player to not repeat an opponent or have more than one bye
    // But have a limited number of rounds because RoundRobin isn't feasible
    //http://www.wizards.com/DCI/downloads/Swiss_Pairings.pdf
    public TournamentSwiss(int ttlRnds, int pairingAmount) {
        super(ttlRnds);
        this.playersInPairing = pairingAmount;
        // Don't initialize the tournament if no players are available
    }

    public TournamentSwiss(List<TournamentPlayer> allPlayers, int pairingAmount) {
        // Technically not 100% correct for huge tournaments, but yknow.. close enough.
        super(roundsFor(allPlayers.size()), allPlayers);
        this.playersInPairing = pairingAmount;
    }

    public static int roundsFor(int players) {
        return TournamentBracket.roundsFor(players);
    }

    @Override
    public void generateActivePairings() {
        // Group by Score
        // all the X-0s play each other
        // all the X-1s play each other, etc
        // if an odd amount in a grouping, last gets bumped down to lower group
        // award a bye to the last player without a pairing

        TournamentPlayer byePlayer = null;
        activeRound++;

        // Randomize players, then sort by scores
        Collections.shuffle(allPlayers, random);
        sortAllPlayers("swiss");

        if (allPlayers.size() % 2 == 1) {
            int i = allPlayers.size() - 1;
            while (byePlayer == null && i >= 0) {
                TournamentPlayer pl = allPlayers.get(i);
                if (pl.getByes() == 0) {
                    byePlayer = pl;
                }
                i--;
            }
            // Once everyone has had a bye, the lowest player takes another, so the rest can still be paired
            if (byePlayer == null) {
                byePlayer = allPlayers.get(allPlayers.size() - 1);
            }
        }

        List<TournamentPlayer> groupPlayers = Lists.newArrayList(allPlayers);

        if (byePlayer != null) {
            groupPlayers.remove(byePlayer);

            TournamentPairing byePair = new TournamentPairing(activeRound, Lists.newArrayList(byePlayer));
            byePair.setBye(true);
            activePairings.add(byePair);
        }

        if (this.playersInPairing != 2) {
            pairInOrder(groupPlayers);
            return;
        }
        int rematches = 0;
        while (!pairOff(groupPlayers, rematches)) {
            rematches++;
        }
    }

    /**
     * Pairs the players, listed from the highest score, each with the closest one below they have not met. An earlier pair is
     * undone when it would leave the rest more than the allowed number of rematches. Returns false if no pairing is within it.
     */
    private boolean pairOff(List<TournamentPlayer> players, int rematches) {
        if (players.isEmpty()) {
            return true;
        }
        TournamentPlayer first = players.get(0);
        for (TournamentPlayer opponent : players.subList(1, players.size())) {
            int left = first.getPreviousOpponents().contains(opponent.getIndex()) ? rematches - 1 : rematches;
            if (left < 0) {
                continue;
            }
            TournamentPairing pairing = new TournamentPairing(activeRound, List.of(first, opponent));
            activePairings.add(pairing);
            List<TournamentPlayer> rest = new ArrayList<>(players);
            rest.removeAll(pairing.getPairedPlayers());
            if (pairOff(rest, left)) {
                return true;
            }
            activePairings.remove(pairing);
        }
        return false;
    }

    /** Groups the players as listed, for matches of more than two, without regard to who has met. */
    private void pairInOrder(List<TournamentPlayer> players) {
        for (List<TournamentPlayer> group : Lists.partition(players, this.playersInPairing)) {
            activePairings.add(new TournamentPairing(activeRound, group));
        }
    }

    @Override
    public boolean reportMatchCompletion(TournamentPairing pairing) {
        // Returns whether there are more matches left in this round
        finishMatch(pairing);

        List<Integer> oppIndexes = new ArrayList<>();

        for (TournamentPlayer tp : pairing.getPairedPlayers()) {
            if (pairing.isBye()) {
                tp.addBye();
            } else {
                oppIndexes.add(tp.getIndex());
                if (!tp.equals(pairing.getWinner())) {
                    tp.addLoss();
                } else {
                    tp.addWin();
                }
            }
        }

        for (TournamentPlayer tp : pairing.getPairedPlayers()) {
            for (Integer i : oppIndexes) {
                if (i != null && !i.equals(tp.getIndex())) {
                    tp.addOpponentIndex(i);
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
    public void endTournament() {
        this.activePairings.clear();
    }
}
