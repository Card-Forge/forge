package forge.game.cost;

import static org.testng.AssertJUnit.assertFalse;
import static org.testng.AssertJUnit.assertTrue;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/** Foil's "discard an Island card and another card" takes two cards besides Foil (CR 118.3, 601.2h). */
public class TwoDiscardsCostTest extends AITest {

    @Test
    public void oneIslandIsNotTwoCards() {
        final Game game = initAndCreateGame();
        final Player p = game.getPlayers().get(1);
        final SpellAbility foil = addCardToZone("Foil", p, ZoneType.Hand).getFirstSpellAbility();
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, p);
        foil.setActivatingPlayer(p);
        final Cost cost = new Cost("Discard<1/Island> Discard<1/Card.Other>", false);

        addCardToZone("Island", p, ZoneType.Hand);
        assertFalse("an Island and Foil itself", cost.canPay(foil, p, false));
        addCardToZone("Island", p, ZoneType.Hand);
        assertTrue("two Islands", cost.canPay(foil, p, false));
    }
}
