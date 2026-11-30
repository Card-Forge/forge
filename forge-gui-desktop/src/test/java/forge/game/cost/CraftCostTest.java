package forge.game.cost;

import java.util.List;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.ai.AiCostDecision;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.card.CardLists;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * Craft exiles the source as part of its cost. Exiling can't be undone, so the materials
 * must be chosen before the source leaves the battlefield: cancelling the material choice
 * must leave the source where it was.
 */
public class CraftCostTest extends AITest {
    private Player p;
    private Card blade;
    private SpellAbility craft;

    private void setUp() {
        final Game game = initAndCreateGame();
        p = game.getPlayers().get(1);
        blade = addCard("Tithing Blade", p);
        addCard("Grizzly Bears", p);
        addCards("Swamp", 5, p);
        game.getAction().checkStateEffects(true);
        for (final SpellAbility sa : blade.getSpellAbilities()) {
            if (sa.isCraft()) {
                craft = sa;
            }
        }
        AssertJUnit.assertNotNull("Tithing Blade has a craft ability", craft);
        craft.setActivatingPlayer(p);
    }

    @Test
    public void materialsArePaidBeforeTheSourceIsExiled() {
        setUp();
        final List<CostPart> parts = craft.getPayCosts().getCostParts();
        int self = -1, material = -1;
        for (int i = 0; i < parts.size(); i++) {
            if (parts.get(i) instanceof CostExile) {
                if (parts.get(i).payCostFromSource()) {
                    self = i;
                } else {
                    material = i;
                }
            }
        }
        AssertJUnit.assertTrue("craft has both exile parts", self >= 0 && material >= 0);
        AssertJUnit.assertTrue("material exile is paid before exiling the source: " + parts, material < self);
    }

    @Test
    public void cancellingMaterialChoiceKeepsSourceOnBattlefield() {
        setUp();
        final int[] tappedAtMaterialChoice = {0};
        // decline the material choice, like an empty selection from the client
        final AiCostDecision cancelMaterials = new AiCostDecision(p, craft, false) {
            @Override
            public PaymentDecision visit(final CostExile cost) {
                if (cost.payCostFromSource()) {
                    return super.visit(cost);
                }
                tappedAtMaterialChoice[0] = CardLists.count(p.getLandsInPlay(), Card::isTapped);
                return null;
            }
        };
        final CostPayment payment = new CostPayment(craft.getPayCosts(), craft);
        AssertJUnit.assertFalse(payment.payCost(cancelMaterials));
        payment.refundPayment();

        AssertJUnit.assertTrue("Tithing Blade stays on the battlefield, zone: " + p.getGame().getZoneOf(blade),
                p.getGame().getCardState(blade).isInZone(ZoneType.Battlefield));
        AssertJUnit.assertEquals(0, p.getCardsIn(ZoneType.Exile).size());
        AssertJUnit.assertEquals("mana was paid before the material choice", 5, tappedAtMaterialChoice[0]);
        for (final Card land : p.getLandsInPlay()) {
            AssertJUnit.assertFalse("mana payment is refunded: " + land, land.isTapped());
        }
    }

    @Test
    public void craftStillWorks() {
        setUp();
        final CostPayment payment = new CostPayment(craft.getPayCosts(), craft);
        AssertJUnit.assertTrue(payment.payCost(new AiCostDecision(p, craft, false)));
        AssertJUnit.assertEquals(2, p.getCardsIn(ZoneType.Exile).size());
        AssertJUnit.assertTrue(p.getGame().getCardState(blade).isInZone(ZoneType.Exile));
    }
}
