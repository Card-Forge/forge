package forge.game.rules;

import static org.testng.AssertJUnit.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.ai.ComputerUtil;
import forge.ai.ComputerUtilCost;
import forge.card.MagicColor;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.mana.Mana;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * Jegantha, the Wellspring: "Add {W}{U}{B}{R}{G}. This mana can't be spent to pay generic mana costs."
 * - {1}{G} can't be paid with Jegantha alone; with a Forest too it can ({G} from Jegantha, {1} from the Forest).
 * - Each {2/B} is paid with {B} or with two generic mana (CR 107.4e). Jegantha's {B} pays one of them; none of its other
 *   mana can be part of the two generic. So {2/B}{2/B}{2/B} is not payable with Jegantha, a Swamp and a Mountain, and is
 *   with a second Mountain.
 */
public class JeganthaTest extends AITest {

    private void check(final boolean payable, final String spell, final String... lands) {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        addCard("Jegantha, the Wellspring", ai).setSickness(false);
        for (final String land : lands) {
            addCard(land, ai);
        }
        final Card card = addCardToZone(spell, ai, ZoneType.Hand);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
        game.getAction().checkStateEffects(true);
        final SpellAbility sa = card.getFirstSpellAbility();
        sa.setActivatingPlayer(ai);

        assertEquals(spell + " offered as payable", payable, ComputerUtilCost.canPayCost(sa, ai, false));
        assertEquals(spell + " cast", payable, ComputerUtil.handlePlayingSpellAbility(ai, sa, null));
    }

    /** In the pool Jegantha's {R} is first and the Mountain's second: the Mountain's pays {1}, as a player clicking on red mana asks. */
    @Test
    public void anotherManaOfItsColorPaysTheGenericCost() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card jegantha = addCard("Jegantha, the Wellspring", ai);
        jegantha.setSickness(false);
        final Card mountain = addCard("Mountain", ai);
        final SpellAbility sa = addCardToZone("Sol Ring", ai, ZoneType.Hand).getFirstSpellAbility();
        sa.setActivatingPlayer(ai);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
        game.getAction().checkStateEffects(true);
        for (final Card source : List.of(jegantha, mountain)) {
            final SpellAbility mana = source.getManaAbilities().get(0);
            mana.setActivatingPlayer(ai);
            assertEquals(true, ComputerUtil.playNoStack(ai, mana, game, false));
        }
        assertEquals(6, ai.getManaPool().totalMana());
        final ManaCostBeingPaid cost = new ManaCostBeingPaid(sa.getPayCosts().getTotalMana());
        final List<Mana> spent = new ArrayList<>();
        assertEquals("{1} paid with red mana", true, ai.getManaPool().tryPayCostWithColor(MagicColor.RED, sa, cost, spent));
        assertEquals("Mountain", spent.get(0).getSourceCard().getName());
        assertEquals(true, cost.isPaid());
    }

    @Test
    public void itDoesNotPayAGenericCost() {
        check(false, "Runeclaw Bear");
    }
}
