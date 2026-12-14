package forge.ai.simulation;

import java.util.HashSet;
import java.util.Set;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.ai.AiCostDecision;
import forge.ai.ComputerUtil;
import forge.ai.ComputerUtilCost;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.cost.CostPart;
import forge.game.cost.CostSacrifice;
import forge.game.cost.PaymentDecision;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * Costs that sacrifice several permanents ("a blue creature, a black creature, and a red creature": Demon's Herald)
 * need a different permanent for each part, however many of the parts one multicolored creature fits.
 */
public class SacrificeCostTest extends AITest {
    private Player ai;
    private SpellAbility tutor;

    /** Demon's Herald and its tutor ability with the board of the bug report: three Swamps, Prince of Thralls to find. */
    private void setUp(final String... otherCreatures) {
        final Game game = initAndCreateGame();
        ai = game.getPlayers().get(1);
        final Card herald = addCard("Demon's Herald", ai);
        for (final String name : otherCreatures) {
            addCard(name, ai);
        }
        for (int i = 0; i < 3; i++) {
            addCard("Swamp", ai);
        }
        addCardToZone("Prince of Thralls", ai, ZoneType.Library);
        game.getAction().checkStateEffects(true);
        for (final SpellAbility sa : herald.getSpellAbilities()) {
            if (sa.isActivatedAbility() && sa.getPayCosts() != null && sa.getPayCosts().hasSpecificCostType(CostSacrifice.class)) {
                sa.setActivatingPlayer(ai);
                tutor = sa;
            }
        }
        AssertJUnit.assertNotNull("Demon's Herald has its tutor ability", tutor);
    }

    /** What the AI's payment decides for each sacrifice part, in the order they are decided: false when one has no card. */
    private boolean decidesDifferentCardsForEveryPart() {
        final AiCostDecision decision = new AiCostDecision(ai, tutor, false);
        final Set<Card> chosen = new HashSet<>();
        for (final CostPart part : tutor.getPayCosts().getCostParts()) {
            if (part instanceof CostSacrifice) {
                final PaymentDecision pay = decision.visit((CostSacrifice) part);
                if (pay == null) {
                    return false;
                }
                for (final Card c : pay.cards) {
                    AssertJUnit.assertTrue(c + " is chosen for two parts of the same cost", chosen.add(c));
                }
            }
        }
        return true;
    }

    @Test
    public void manaSourceCannotBeSacrificedTwice() {
        final Game game = initAndCreateGame();
        ai = game.getPlayers().get(1);
        final Card lotus = addCard("Black Lotus", ai);
        final Card tinker = addCardToZone("Tinker", ai, ZoneType.Hand);
        final SpellAbility spell = tinker.getFirstSpellAbility();
        spell.setActivatingPlayer(ai);

        AssertJUnit.assertFalse(ComputerUtilCost.canPayCost(spell, ai, false));
        AssertJUnit.assertFalse(ComputerUtil.handlePlayingSpellAbility(ai, spell, null));
        AssertJUnit.assertTrue(ai.getCardsIn(ZoneType.Hand).contains(tinker));
        AssertJUnit.assertTrue(ai.getCardsIn(ZoneType.Battlefield).contains(lotus));
        AssertJUnit.assertTrue(game.getStack().isEmpty());
    }

    @Test
    public void lotusCanPayWhenAnotherArtifactIsAvailable() {
        final Game game = initAndCreateGame();
        ai = game.getPlayers().get(1);
        final Card lotus = addCard("Black Lotus", ai);
        final Card mox = addCard("Mox Sapphire", ai);
        final SpellAbility spell = addCardToZone("Tinker", ai, ZoneType.Hand).getFirstSpellAbility();
        spell.setActivatingPlayer(ai);

        AssertJUnit.assertTrue(ComputerUtilCost.canPayCost(spell, ai, false));
        AssertJUnit.assertTrue(ComputerUtil.handlePlayingSpellAbility(ai, spell, null));
        AssertJUnit.assertTrue(ai.getCardsIn(ZoneType.Graveyard).contains(lotus));
        AssertJUnit.assertTrue(ai.getCardsIn(ZoneType.Graveyard).contains(mox));
        AssertJUnit.assertEquals(1, game.getStack().size());
    }

    @Test
    public void oneMulticoloredCreatureCannotPayForThreeSacrifices() {
        setUp("Grixis Grimblade"); // blue, black and red on its own, and the Herald is only black
        AssertJUnit.assertTrue("the planner must not offer an ability that cannot be paid",
                ActivationGuard.sacrificesNeedMoreCards(ai, tutor, tutor.getPayCosts()));
        AssertJUnit.assertFalse("the AI's payment has no red creature left once the Grimblade is the blue one",
                decidesDifferentCardsForEveryPart());
    }

    @Test
    public void threeDifferentCreaturesPayForThreeSacrifices() {
        setUp("Grixis Grimblade", "Raging Goblin"); // the Grimblade is blue, the Herald black, the Goblin red
        AssertJUnit.assertFalse(ActivationGuard.sacrificesNeedMoreCards(ai, tutor, tutor.getPayCosts()));
        AssertJUnit.assertTrue(decidesDifferentCardsForEveryPart());
    }

    @Test
    public void counterOutletCannotPayWithItself() {
        final Game game = initAndCreateGame();
        ai = game.getPlayers().get(1);
        final Card feeder = addCard("Carrion Feeder", ai);
        final SpellAbility growth = feeder.getSpellAbilities().stream()
                .filter(sa -> sa.isActivatedAbility() && "AristocratCounters".equals(sa.getParam("AILogic")))
                .findFirst().get();
        growth.setActivatingPlayer(ai);
        final CostSacrifice cost = (CostSacrifice) growth.getPayCosts().getCostParts().get(0);
        AssertJUnit.assertNull("the outlet cannot pay when it is the only creature",
                new AiCostDecision(ai, growth, false).visit(cost));
        final Card goat = addToken("w_0_1_goat", ai);
        AssertJUnit.assertTrue(ComputerUtil.playNoStack(ai, growth, game, false));
        AssertJUnit.assertTrue(ai.getCreaturesInPlay().contains(feeder));
        AssertJUnit.assertFalse(ai.getCreaturesInPlay().contains(goat));
    }
}
