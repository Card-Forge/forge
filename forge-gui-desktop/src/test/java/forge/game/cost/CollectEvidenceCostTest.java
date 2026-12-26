package forge.game.cost;

import static org.testng.AssertJUnit.assertEquals;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/** A spell cast from a graveyard is on the stack while its costs are paid (CR 601.2a, 601.2h): it is no evidence. */
public class CollectEvidenceCostTest extends AITest {

    @Test
    public void aSpellIsNoEvidenceForItself() {
        // Detective's Phoenix (mana value 3) and Hill Giant (4): 7 with itself, 4 without
        assertEquals(false, payable("Hill Giant"));
        assertEquals(true, payable("Hill Giant", "Grizzly Bears"));
    }

    private boolean payable(final String... others) {
        final Game game = initAndCreateGame();
        final Player p = game.getPlayers().get(1);
        final Card phoenix = addCardToZone("Detective's Phoenix", p, ZoneType.Graveyard);
        for (final String name : others) {
            addCardToZone(name, p, ZoneType.Graveyard);
        }
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, p);
        final SpellAbility bestow = phoenix.getKeywords(Keyword.BESTOW).iterator().next().getAbilities().iterator().next();
        bestow.setActivatingPlayer(p);
        for (final CostPart part : bestow.getPayCosts().getCostParts()) {
            if (part instanceof CostCollectEvidence) {
                return part.canPay(bestow, p, false);
            }
        }
        throw new AssertionError("no evidence to collect");
    }
}
