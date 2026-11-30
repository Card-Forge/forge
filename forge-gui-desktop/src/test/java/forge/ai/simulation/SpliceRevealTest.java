package forge.ai.simulation;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.ai.AiCardMemory;
import forge.ai.AiPlayDecision;
import forge.ai.ComputerUtil;
import forge.ai.PlayerControllerAi;
import forge.game.Game;
import forge.game.GameLogEntry;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * CR 702.47a: a card spliced onto an Arcane spell is revealed from its owner's hand as the spell is cast.
 */
public class SpliceRevealTest extends SimulationTest {

    @Test
    public void splicedCardIsRevealedToOpponentAndLogged() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(1);
        Player opp = game.getPlayers().get(0);

        addCards("Mountain", 3, p);
        Card spike = addCardToZone("Lava Spike", p, ZoneType.Hand);
        Card ray = addCardToZone("Glacial Ray", p, ZoneType.Hand);

        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, p);
        game.getAction().checkStateEffects(true);

        SpellAbility sa = spike.getFirstSpellAbility();
        sa.setActivatingPlayer(p);

        SpellAbility spliced = AbilityUtils.addSpliceEffects(sa);
        AssertJUnit.assertNotNull(spliced.getSplicedCards());
        AssertJUnit.assertTrue(spliced.getSplicedCards().contains(ray));

        AssertJUnit.assertTrue("the opponent must see the spliced card",
                AiCardMemory.isRememberedCard(opp, ray, AiCardMemory.MemorySet.REVEALED_CARDS));

        AssertJUnit.assertEquals("the reveal must be in the game log once", 1, countRevealLogs(game));
    }

    @Test
    public void aiCastRevealsSplicedCardOnce() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(1);
        Player opp = game.getPlayers().get(0);

        addCards("Mountain", 3, p);
        Card spike = addCardToZone("Lava Spike", p, ZoneType.Hand);
        Card ray = addCardToZone("Glacial Ray", p, ZoneType.Hand);

        opp.setLife(4, null);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, p);
        game.getAction().checkStateEffects(true);

        SpellAbility sa = spike.getFirstSpellAbility();
        sa.setActivatingPlayer(p);
        AssertJUnit.assertEquals(AiPlayDecision.WillPlay, ((PlayerControllerAi) p.getController()).getAi().canPlaySa(sa));
        AssertJUnit.assertTrue(ComputerUtil.handlePlayingSpellAbility(p, sa, null));

        SpellAbility onStack = game.getStack().peekAbility();
        AssertJUnit.assertTrue(onStack.getSplicedCards() != null && onStack.getSplicedCards().contains(ray));
        AssertJUnit.assertTrue(AiCardMemory.isRememberedCard(opp, ray, AiCardMemory.MemorySet.REVEALED_CARDS));
        AssertJUnit.assertEquals(1, countRevealLogs(game));
    }

    private static int countRevealLogs(Game game) {
        int n = 0;
        for (GameLogEntry e : game.getGameLog().getLogEntries(null)) {
            if (e.message().contains("reveals") && e.message().contains("Glacial Ray") && e.message().contains("Lava Spike")) {
                n++;
            }
        }
        return n;
    }
}
