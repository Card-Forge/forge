package forge.game.player;

import forge.ai.ComputerUtil;
import forge.ai.PlayerControllerAi;
import forge.ai.simulation.SimulationTest;
import forge.card.mana.ManaCost;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.cost.Cost;
import forge.game.cost.CostPartMana;
import forge.game.mana.ManaConversionMatrix;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.phase.PhaseType;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

public class PlaySpellAbilityTest extends SimulationTest {

    /**
     * Declining Mana Leak's unless cost must only refund mana spent during that payment:
     * the Plains used to cast Mana Leak stays tapped and the payer keeps the {W} floating.
     */
    @Test
    public void testDeclinedUnlessCostKeepsManaSpentOnSourceAbility() {
        Game game = initAndCreateGame();
        Player payer = game.getPlayers().get(0);
        Player caster = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, caster);

        Card casterPlains = addCard("Plains", caster);
        Card payerPlains = addCard("Plains", payer);
        Card leak = addCardToZone("Mana Leak", caster, ZoneType.Hand);
        game.getAction().checkStateEffects(true);

        // Mana Leak was paid for with the caster's Plains
        SpellAbility leakSA = leak.getFirstSpellAbility();
        leakSA.setActivatingPlayer(caster);
        SpellAbility casterMana = casterPlains.getManaAbilities().get(0);
        casterMana.setActivatingPlayer(caster);
        AssertJUnit.assertTrue(ComputerUtil.playNoStack(caster, casterMana, game, false));
        caster.getManaPool().payManaFromAbility(leakSA, new ManaCostBeingPaid(leakSA.getPayCosts().getTotalMana()), casterMana);
        AssertJUnit.assertEquals(0, caster.getManaPool().totalMana());

        // the payer has {W} floating
        SpellAbility payerMana = payerPlains.getManaAbilities().get(0);
        payerMana.setActivatingPlayer(payer);
        AssertJUnit.assertTrue(ComputerUtil.playNoStack(payer, payerMana, game, false));
        AssertJUnit.assertEquals(1, payer.getManaPool().totalMana());

        // listing the payer's usable mana abilities sets the activator on every source
        casterMana.setActivatingPlayer(payer);

        payer.dangerouslySetController(new PlayerControllerAi(game, payer, payer.getLobbyPlayer()) {
            @Override
            public boolean payManaCost(ManaCost toPay, CostPartMana costPartMana, SpellAbility sa, String prompt, ManaConversionMatrix matrix, boolean effect) {
                return false; // the payer declines
            }
        });

        AssertJUnit.assertFalse(PlaySpellAbility.payCostDuringAbilityResolve(payer.getController(), payer, new Cost("3", false), leakSA, null));

        AssertJUnit.assertTrue(casterPlains.isTapped());
        AssertJUnit.assertEquals(1, payer.getManaPool().totalMana());
    }
}
