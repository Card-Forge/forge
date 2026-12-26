package forge.game.rules;

import static org.testng.AssertJUnit.assertEquals;
import static org.testng.AssertJUnit.assertTrue;

import java.util.List;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.ai.ComputerUtil;
import forge.ai.ComputerUtilCost;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * Hogaak, Arisen Necropolis ({5}{B/G}{B/G}, no mana may be spent), cast from the graveyard: the card is on the stack
 * (CR 601.2a) before costs are paid, so it is not among the cards delve can exile (CR 702.66a). With two green creatures
 * to convoke, the {5} needs five other cards in the graveyard; four are not enough.
 */
public class DelveFromGraveyardTest extends AITest {

    private void check(final int others) {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        for (final Card c : addCards("Runeclaw Bear", 2, ai)) {
            c.setSickness(false);
        }
        for (int i = 0; i < others; i++) {
            addCardToZone("Divination", ai, ZoneType.Graveyard);
        }
        final Card hogaak = addCardToZone("Hogaak, Arisen Necropolis", ai, ZoneType.Graveyard);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
        game.getAction().checkStateEffects(true);
        final List<SpellAbility> spells = hogaak.getAllPossibleAbilities(ai, true);
        assertEquals("setup: it may be cast from the graveyard", 1, spells.size());
        final SpellAbility sa = spells.get(0);
        sa.setActivatingPlayer(ai);

        final boolean enough = others >= 5;
        assertEquals("offered as payable with " + others + " other cards", enough, ComputerUtilCost.canPayCost(sa, ai, false));
        assertEquals("cast", enough, ComputerUtil.handlePlayingSpellAbility(ai, sa, null));
        if (enough) {
            assertEquals("the five others", 5, ai.getCardsIn(ZoneType.Exile).size());
            assertTrue(ai.getCardsIn(ZoneType.Exile).allMatch(c -> c.getName().equals("Divination")));
            assertEquals(1, game.getStack().size());
        }
    }

    @Test
    public void fourOtherCardsAreNotEnough() {
        check(4);
    }
}
