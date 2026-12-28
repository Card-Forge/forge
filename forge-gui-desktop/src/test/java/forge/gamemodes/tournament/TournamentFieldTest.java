package forge.gamemodes.tournament;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;

import java.util.List;
import java.util.Set;

import org.testng.annotations.Test;

import com.google.gson.Gson;

import forge.ai.AITest;
import forge.ai.LobbyPlayerAi;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.GameEndReason;
import forge.game.GameType;
import forge.game.Match;
import forge.game.player.Player;
import forge.gamemodes.tournament.Tournament.AiMatches;
import forge.gamemodes.tournament.Tournament.BetweenRounds;
import forge.gamemodes.tournament.Tournament.GauntletLoss;
import forge.gamemodes.tournament.Tournament.MatchShape;
import forge.gamemodes.tournament.Tournament.Settings;
import forge.gamemodes.tournament.Tournament.Structure;
import forge.gamemodes.tournament.system.TournamentPairing;
import forge.player.PlayerIdentity;

public class TournamentFieldTest extends AITest {
    /** Two teams of two in a best of one, with the player on the first. */
    private static Tournament tournament() {
        return new Tournament("Test", new Settings(Structure.SINGLE_ELIMINATION, 0, 1, AiMatches.WEIGHTED, BetweenRounds.FREE, MatchShape.TWO_V_TWO, GauntletLoss.ENDS),
                List.of("P0", "P1", "P2", "P3"), 1);
    }

    private static List<PlayerIdentity> players() {
        return List.of(new PlayerIdentity("P0", 0, 0, ""), new PlayerIdentity("P1", 1, 1, "Default"), new PlayerIdentity("P2", 2, 2, ""),
                new PlayerIdentity("P3", 3, 3, ""));
    }

    private static List<Deck> decks() {
        return List.of(new Deck("Entered"), new Deck("Other"), new Deck("Third"), new Deck("Fourth"));
    }

    @Test
    public void winGoesToTheTeamThatWonTheGame() {
        initAndCreateGame();
        Tournament t = tournament();
        TournamentField field = new TournamentField(t, players(), GameType.Constructed, Set.of(), decks());
        TournamentRunner r = new TournamentRunner(field, new TournamentRunner.Host() {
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
        Match match = new Match(field.rules(), field.players(pairing, seat -> new LobbyPlayerAi("Same", null)), "Test");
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

    @Test
    public void savedDecksKeepTheirCardsAndFormat() {
        initAndCreateGame();
        Deck deck = new Deck("Mine");
        deck.getMain().add("Runeclaw Bear", 2);
        deck.getMain().add("Forest", 3);
        deck.getOrCreate(DeckSection.Sideboard).add("Shock", 1);
        Tournament t = tournament();
        TournamentField field = new TournamentField(t, players(), GameType.CommanderDraft, Set.of(GameType.Commander), decks());
        assertTrue(field.change(1, deck));

        Gson gson = new Gson();
        TournamentField.Saved saved = field.save();
        TournamentField.Saved read = gson.fromJson(gson.toJson(saved), TournamentField.Saved.class);
        assertEquals(read, saved);
        TournamentField loaded = TournamentField.fromSaved(t, read);
        assertEquals(loaded.deck(0).getName(), "Entered");
        assertEquals(loaded.deck(1).getMain(), deck.getMain());
        assertEquals(loaded.deck(1).get(DeckSection.Sideboard), deck.get(DeckSection.Sideboard));
    }
}
