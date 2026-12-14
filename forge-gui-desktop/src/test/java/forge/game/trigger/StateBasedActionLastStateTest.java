package forge.game.trigger;

import java.util.ArrayList;
import java.util.List;

import forge.ai.AITest;
import forge.ai.LobbyPlayerAi;
import forge.deck.Deck;
import forge.game.Game;
import forge.game.GameRules;
import forge.game.GameStage;
import forge.game.GameType;
import forge.game.Match;
import forge.game.ability.AbilityKey;
import forge.game.card.Card;
import forge.game.card.CardZoneTable;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.RegisteredPlayer;
import forge.game.zone.ZoneType;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

public class StateBasedActionLastStateTest extends AITest {

    private Game commanderGame() {
        List<RegisteredPlayer> players = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            players.add(RegisteredPlayer.forCommander(new Deck()).setPlayer(new LobbyPlayerAi("p" + i, null)));
        }
        GameRules rules = new GameRules(GameType.Commander);
        rules.addAppliedVariant(GameType.Commander);
        Game game = new Match(rules, players, "Test").createGame();
        game.setAge(GameStage.Play);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, game.getPlayers().get(0));
        return game;
    }

    /** Fails if a commander moved from graveyard to command zone by a later SBA check doesn't count as leaving the graveyard. */
    @Test
    public void commanderGoingToCommandZoneLeavesGraveyard() {
        Game game = commanderGame();
        Player p = game.getPlayers().get(0);
        addCard("Insidious Roots", p);
        Card grist = addCard("Grist, the Hunger Tide", p);
        grist.setCommander(true);
        game.copyLastState();

        // no loyalty: dies, then returns to the command zone
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertTrue(game.getCardState(grist).isInZone(ZoneType.Command));

        game.getStack().addAllTriggeredAbilitiesToStack();
        AssertJUnit.assertEquals(1, game.getStack().size());
        AssertJUnit.assertEquals("Insidious Roots", game.getStack().peekAbility().getHostCard().getName());
    }

    /** Fails if a permanent put into the command zone by SBA still sees cards leaving the graveyard afterwards. */
    @Test
    public void commanderInCommandZoneDoesNotTriggerFromLastState() {
        Game game = commanderGame();
        Player p = game.getPlayers().get(0);
        Card quintorius = addCard("Quintorius, History Chaser", p);
        quintorius.setCommander(true);
        Card looting = addCardToZone("Faithless Looting", p, ZoneType.Graveyard);
        game.copyLastState();

        // no loyalty: dies, then returns to the command zone
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertTrue(game.getCardState(quintorius).isInZone(ZoneType.Command));
        game.getStack().addAllTriggeredAbilitiesToStack();
        AssertJUnit.assertTrue(game.getStack().isEmpty());

        // a card leaves the graveyard the way PhaseHandler reports a cast from there
        CardZoneTable table = new CardZoneTable(game.getLastStateBattlefield(), game.getLastStateGraveyard());
        game.getAction().moveTo(ZoneType.Exile, looting, null, AbilityKey.newMap());
        table.put(ZoneType.Graveyard, ZoneType.Exile, game.getCardState(looting));
        table.triggerChangesZoneAll(game, null);
        game.getStack().addAllTriggeredAbilitiesToStack();

        AssertJUnit.assertTrue(game.getStack().isEmpty());
    }
}
