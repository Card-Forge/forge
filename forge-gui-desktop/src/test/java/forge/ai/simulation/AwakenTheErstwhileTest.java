package forge.ai.simulation;

import forge.game.Game;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

public class AwakenTheErstwhileTest extends SimulationTest {

    // All players create their Zombies simultaneously, so Kambal's once-per-turn trigger sees every opponent's token.
    @Test
    public void testAllTokensEnterSimultaneously() {
        Game game = initAndCreateThreePlayerGame();
        Player p = game.getPlayers().get(1);
        Player opp1 = game.getPlayers().get(0);
        Player opp2 = game.getPlayers().get(2);

        addCards("Swamp", 5, p);
        addCard("Kambal, Profiteering Mayor", p);
        Card awaken = addCardToZone("Awaken the Erstwhile", p, ZoneType.Hand);
        addCardToZone("Swamp", p, ZoneType.Hand);
        addCardToZone("Island", opp1, ZoneType.Hand);
        addCardToZone("Island", opp1, ZoneType.Hand);
        addCardToZone("Island", opp2, ZoneType.Hand);
        addCardToZone("Island", opp2, ZoneType.Hand);
        addCardToZone("Island", opp2, ZoneType.Hand);

        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, p);
        game.getAction().checkStateEffects(true);

        SpellAbility sa = awaken.getFirstSpellAbility();
        GameSimulator sim = createSimulator(p);
        sim.simulateSpellAbility(sa);
        Game simGame = sim.getSimulatedGameState();

        Player simOpp1 = simGame.getPlayers().get(0);
        Player simOpp2 = simGame.getPlayers().get(2);
        Player simP = simGame.getPlayers().get(1);
        AssertJUnit.assertEquals(2, simOpp1.getZone(ZoneType.Battlefield).getCards().size());
        AssertJUnit.assertEquals(3, simOpp2.getZone(ZoneType.Battlefield).getCards().size());
        AssertJUnit.assertEquals(0, simOpp2.getZone(ZoneType.Hand).size());
        // own Zombie plus Kambal copies of all 5 opponent tokens
        AssertJUnit.assertEquals(6, simP.getTokensInPlay().size());
        AssertJUnit.assertEquals(11, countCardsWithName(simGame, "Zombie Token"));
    }
}
