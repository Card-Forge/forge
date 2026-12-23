package forge.gamemodes.tournament.system;

import java.util.ArrayList;
import java.util.List;

@SuppressWarnings("serial")
public class TournamentBracket extends AbstractTournament {
    // Bracket implies single elimination. For non-single elimination, use Swiss or RoundRobin
    public TournamentBracket(List<TournamentPlayer> allPlayers, int pairingAmount) {
        super(roundsFor(allPlayers.size()), allPlayers);
        this.playersInPairing = pairingAmount;
    }

    public static int roundsFor(int players) {
        return (int) Math.ceil(Math.log(players) / Math.log(2));
    }

    @Override
    public void generateActivePairings() {
        activeRound++;

        int numByes = 0;
        if (activeRound == 1) {
            // Determine how many first round byes there should be.
            int fullBracketSize = 1 << roundsFor(this.remainingPlayers.size());
            numByes = fullBracketSize - this.remainingPlayers.size();
        }

        // The first X remaining players will receive the required first round Byes
        // Since this is a bracket, this should "even" the bracket out.
        // Preferably our brackets will always have 2^X amount of players
        List<TournamentPlayer> pair = new ArrayList<>();
        int count = 0;
        for (TournamentPlayer tp : this.remainingPlayers) {
            pair.add(tp);
            count++;
            if (count == this.playersInPairing || numByes > 0) {
                count = 0;
                TournamentPairing pairing = new TournamentPairing(activeRound, pair);
                if (numByes > 0) {
                    numByes--;
                    pairing.setBye(true);
                }

                activePairings.add(pairing);
                pair = new ArrayList<>();
            }
        }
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
                    remainingPlayers.remove(tp);
                    tp.setActive(false);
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
    public void endTournament() {
        this.activePairings.clear();
    }
}
