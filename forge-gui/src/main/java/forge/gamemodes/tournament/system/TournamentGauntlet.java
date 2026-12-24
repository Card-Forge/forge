package forge.gamemodes.tournament.system;

import java.util.List;

/** The first player meets every other player in order, one match a round. A loss ends the run, and the others never play each other. */
@SuppressWarnings("serial")
public class TournamentGauntlet extends AbstractTournament {
    public TournamentGauntlet(List<TournamentPlayer> allPlayers) {
        super(roundsFor(allPlayers.size()), allPlayers);
    }

    public static int roundsFor(int players) {
        return players - 1;
    }

    @Override
    public void initializeTournament() {
        // The order is the gauntlet's, so the players are not shuffled
        start();
    }

    @Override
    public void generateActivePairings() {
        activeRound++;
        activePairings.add(new TournamentPairing(activeRound, List.of(allPlayers.get(0), allPlayers.get(activeRound))));
    }

    @Override
    public boolean reportMatchCompletion(TournamentPairing pairing) {
        finishMatch(pairing);
        for (TournamentPlayer tp : pairing.getPairedPlayers()) {
            if (tp.equals(pairing.getWinner())) {
                tp.addWin();
            } else {
                tp.addLoss();
                tp.setActive(false);
            }
        }
        if (!allPlayers.get(0).isActive()) {
            endTournament();
        } else {
            completeRound();
        }
        return false;
    }

    @Override
    public boolean isTournamentOver() {
        return initialized && activePairings.isEmpty() && (activeRound == totalRounds || !allPlayers.get(0).isActive());
    }

    @Override
    public void endTournament() {
        activePairings.clear();
    }
}
