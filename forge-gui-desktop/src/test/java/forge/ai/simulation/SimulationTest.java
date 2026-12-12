package forge.ai.simulation;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.google.common.collect.Lists;

import forge.ai.AIOption;
import forge.ai.AITest;
import forge.ai.LobbyPlayerAi;
import forge.ai.simulation.GameStateEvaluator.Score;
import forge.deck.Deck;
import forge.game.Game;
import forge.game.GameRules;
import forge.game.GameStage;
import forge.game.GameType;
import forge.game.Match;
import forge.game.player.Player;
import forge.game.player.RegisteredPlayer;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;

public class SimulationTest extends AITest {

    public Game initAndCreateGame() {
        return initAndCreateGame(false);
    }
    public Game initAndCreateGame(boolean hybrid) {
        return initAndCreateGame(hybrid, 2);
    }
    public Game initAndCreateGame(boolean hybrid, int numPlayers) {
        // need to be done after FModel.initialize, or the Localizer isn't loaded yet
        List<RegisteredPlayer> players = Lists.newArrayList();
        Deck d1 = new Deck();
        players.add(new RegisteredPlayer(d1).setPlayer(new LobbyPlayerAi("p2", null)));
        Set<AIOption> options = new HashSet<>();
        options.add(hybrid ? AIOption.USE_HYBRID_SIMULATION : AIOption.USE_FULL_SIMULATION);
        players.add(new RegisteredPlayer(d1).setPlayer(new LobbyPlayerAi("p1", options)));
        for (int i = 3; i <= numPlayers; i++) {
            players.add(new RegisteredPlayer(d1).setPlayer(new LobbyPlayerAi("p" + i, null)));
        }
        GameRules rules = new GameRules(GameType.Constructed);
        Match match = new Match(rules, players, "Test");
        Game game = new Game(players, rules, match);
        game.setAge(GameStage.Play);
        game.EXPERIMENTAL_RESTORE_SNAPSHOT = false;
        game.AI_TIMEOUT = FModel.getPreferences().getPrefInt(FPref.MATCH_AI_TIMEOUT);

        return game;
    }

    protected GameSimulator createSimulator(Player p) {
        return new GameSimulator(new SimulationController(new Score(0), 0), p.getGame(), p, null);
    }
}
