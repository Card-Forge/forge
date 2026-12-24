package forge.gamemodes.tournament.system;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import com.google.common.collect.Lists;

import forge.deck.DeckGroup;
import forge.game.player.RegisteredPlayer;
import forge.util.MyRandom;
import forge.util.TextUtil;

@SuppressWarnings("serial")
public abstract class AbstractTournament implements Serializable {
    protected int activeRound;
    protected int totalRounds;
    protected int playersInPairing = 2;
    protected boolean initialized = false;
    protected final List<TournamentPlayer> allPlayers = new ArrayList<>();
    protected transient final List<TournamentPlayer> remainingPlayers = new ArrayList<>();
    protected final List<TournamentPairing> completedPairings = new ArrayList<>();
    protected final List<TournamentPairing> activePairings = new ArrayList<>();
    /** Seeds the first pairings and Swiss's order within a score group, so a tournament seeded alike pairs alike. */
    protected transient Random random = MyRandom.getRandom();

    public List<TournamentPairing> getCompletedPairings() { return completedPairings; }
    public List<TournamentPairing> getActivePairings() { return activePairings; }

    public AbstractTournament(int ttlRnds, List<TournamentPlayer> plrs) {
        activeRound = 0;
        totalRounds = ttlRnds;
        allPlayers.addAll(plrs);
        remainingPlayers.addAll(plrs);
    }

    public void initializeTournament() {
        // "Randomly" seed players to start tournament
        Collections.shuffle(remainingPlayers, random);
        start();
    }

    /** Pairs the first round with the players in the order they were given. */
    public void start() {
        generateActivePairings();
        initialized = true;
    }

    public TournamentPairing getNextPairing() {
        if (activePairings.isEmpty()) {
            return null;
        }
        return activePairings.get(0);
    }

    public int getActiveRound() { return activeRound; }
    public int getTotalRounds() { return totalRounds; }

    public void setTotalRounds(int totalRounds) { this.totalRounds = totalRounds; }

    public void setRandom(Random random) { this.random = random; }

    abstract public void generateActivePairings();
    abstract public boolean reportMatchCompletion(TournamentPairing pairing);

    public boolean completeRound() {
        if (activeRound < totalRounds) {
            generateActivePairings();
            return true;
        } else {
            endTournament();
            return false;
        }
    }

    public void finishMatch(TournamentPairing pairing) {
        activePairings.remove(pairing);
        completedPairings.add(pairing);
    }

    abstract public void endTournament();

    public boolean isTournamentOver() {
        return (initialized && activeRound == totalRounds && activePairings.isEmpty());
    }

    public void sortAllPlayers(String sortType) {
        if (sortType.equals("score")) {
            allPlayers.sort((o1, o2) -> o2.getScore() - o1.getScore());
        } else if (sortType.equals("index")) {
            allPlayers.sort((o1, o2) -> o2.getIndex() - o1.getIndex());
        } else if (sortType.equals("swiss")) {
            allPlayers.sort((o1, o2) -> o2.getSwissScore() - o1.getSwissScore());
        }
    }

    public void outputTournamentResults() {
        sortAllPlayers("score");
        //System.out.println("Name\t\tScore\tW(By)\tL\tT");
        for(TournamentPlayer tp : allPlayers) {
            System.out.println(TextUtil.concatNoSpace(tp.getPlayer().getName(),"\t\t",
                    String.valueOf(tp.getWins())," Wins(",
                    String.valueOf(tp.getByes())," Byes)-",
                    String.valueOf(tp.getLosses())," Losses-",
                    String.valueOf(tp.getTies())," Ties\t=>\t",
                    String.valueOf(tp.getScore())," Points"));
        }
    }

    public List<TournamentPlayer> getAllPlayers() {
        return allPlayers;
    }

    public static List<RegisteredPlayer> registerTournamentPlayers(TournamentPairing pairing, DeckGroup decks) {
        List<RegisteredPlayer> registered = Lists.newArrayList();
        for (TournamentPlayer pl : pairing.getPairedPlayers()) {
            registered.add(new RegisteredPlayer(decks.getAiDecks().get(pl.getIndex())).setPlayer(pl.getPlayer()));
        }
        return registered;
    }
}
