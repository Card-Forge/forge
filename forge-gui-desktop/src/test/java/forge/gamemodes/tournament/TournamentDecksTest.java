package forge.gamemodes.tournament;

import static org.testng.Assert.assertEquals;

import java.util.List;
import java.util.Set;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.ai.LobbyPlayerAi;
import forge.deck.Deck;
import forge.game.Game;
import forge.game.GameEndReason;
import forge.game.GameType;
import forge.game.Match;
import forge.game.player.Player;
import forge.gamemodes.tournament.Tournament.AiMatches;
import forge.gamemodes.tournament.Tournament.BetweenRounds;
import forge.gamemodes.tournament.Tournament.MatchShape;
import forge.gamemodes.tournament.Tournament.Settings;
import forge.gamemodes.tournament.Tournament.Structure;
import forge.gamemodes.tournament.system.TournamentPairing;

public class TournamentDecksTest extends AITest {
    /** Two teams of two in a best of one, with the player on the first. */
    private static Tournament tournament() {
        return new Tournament("Test", new Settings(Structure.SINGLE_ELIMINATION, 0, 1, AiMatches.WEIGHTED, BetweenRounds.FREE, MatchShape.TWO_V_TWO),
                List.of("P0", "P1", "P2", "P3"), 1);
    }

    private static List<Deck> decks() {
        return List.of(new Deck("Entered"), new Deck("Other"), new Deck("Third"), new Deck("Fourth"));
    }

    @Test
    public void winGoesToTheTeamThatWonTheGame() {
        initAndCreateGame();
        Tournament t = tournament();
        TournamentDecks decks = new TournamentDecks(t, GameType.Constructed, Set.of(), decks());
        TournamentRunner r = new TournamentRunner(decks, new TournamentRunner.Host() {
            @Override
            public void open(TournamentPairing pairing) { }
            @Override
            public void save() { }
            @Override
            public void changed() { }
        });
        r.ready(0);
        TournamentPairing pairing = r.onScreen();
        // Every seat has the same player name, so only the team can tell the sides apart
        Match match = new Match(decks.rules(), decks.players(pairing, seat -> new LobbyPlayerAi("Same", null)), "Test");
        int winner = Tournament.entrants(pairing).get(1);
        Game game = match.createGame();
        for (Player p : game.getPlayers()) {
            if (p.getRegisteredPlayer().getTeamNumber() == 0) {
                p.concede();
            }
        }
        game.setGameOver(GameEndReason.AllOpposingTeamsLost);
        r.gameEnded(pairing, match);
        assertEquals(t.view().champion(), winner);
    }
}
