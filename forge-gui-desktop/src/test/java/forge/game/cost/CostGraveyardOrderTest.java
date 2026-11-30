package forge.game.cost;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.RETURNS_DEFAULTS;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import com.google.common.collect.Lists;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.ai.AiCostDecision;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.gui.interfaces.IGuiGame;
import forge.player.PlayerControllerHuman;

/**
 * CR 601.2h: the player pays the total cost in any order. When several parts of a cost put cards into the graveyard
 * (Masked Meower: "Discard a card, Sacrifice this creature"), that order is the order of the cards in the graveyard,
 * so a human player is asked for it.
 */
public class CostGraveyardOrderTest extends AITest {
    private Game game;
    private Player player;
    private IGuiGame gui;

    /** A human player whose order prompts are answered by the mocked GUI: reversed or as offered. */
    private void setUpHuman(final boolean reverse) {
        game = initAndCreateGame();
        player = game.getPlayers().get(1);
        // default methods (the shorter order() overloads) delegate to the stubbed full one
        gui = mock(IGuiGame.class, inv -> inv.getMethod().isDefault() ? inv.callRealMethod() : RETURNS_DEFAULTS.answer(inv));
        when(gui.order(anyString(), anyString(), anyInt(), anyInt(), anyList(), any(), any(), anyBoolean(), anyBoolean()))
                .thenAnswer(inv -> {
                    final List<Object> offered = Lists.newArrayList((List<?>) inv.getArgument(4));
                    return new IGuiGame.OrderResult<>(reverse ? Lists.reverse(offered) : offered, false);
                });
        final PlayerControllerHuman human = new PlayerControllerHuman(game, player, player.getLobbyPlayer());
        human.setGui(gui);
        player.dangerouslySetController(human);
    }

    private SpellAbility meowerAbility(final Card meower) {
        for (final SpellAbility sa : meower.getSpellAbilities()) {
            if (sa.isActivatedAbility()) {
                sa.setActivatingPlayer(player);
                return sa;
            }
        }
        throw new AssertionError("Masked Meower has its activated ability");
    }

    /** Activates Masked Meower discarding the given card and returns the graveyard afterwards (bottom first). */
    private List<Card> activateMeower(final Card meower, final Card toDiscard) {
        final SpellAbility sa = meowerAbility(meower);
        // the decisions themselves don't matter here, only the order the parts are paid in
        final AiCostDecision decision = new AiCostDecision(player, sa, false) {
            @Override
            public PaymentDecision visit(final CostDiscard cost) {
                return PaymentDecision.card(toDiscard);
            }
        };
        AssertJUnit.assertTrue("the cost is paid", new CostPayment(sa.getPayCosts(), sa).payCost(decision));
        return Lists.newArrayList(player.getCardsIn(ZoneType.Graveyard));
    }

    @Test
    public void playerCanSacrificeMeowerBeforeDiscarding() {
        setUpHuman(true);
        final Card meower = addCard("Masked Meower", player);
        final Card bears = addCardToZone("Grizzly Bears", player, ZoneType.Hand);

        final List<Card> graveyard = activateMeower(meower, bears);

        AssertJUnit.assertEquals(2, graveyard.size());
        AssertJUnit.assertTrue("the Meower went first, the discarded card is above it: " + graveyard,
                graveyard.indexOf(meower) < graveyard.indexOf(bears));
    }

    @Test
    public void playerCanDiscardBeforeSacrificingMeower() {
        setUpHuman(false);
        final Card meower = addCard("Masked Meower", player);
        final Card bears = addCardToZone("Grizzly Bears", player, ZoneType.Hand);

        final List<Card> graveyard = activateMeower(meower, bears);

        AssertJUnit.assertEquals(2, graveyard.size());
        AssertJUnit.assertTrue("the discarded card went first, the Meower is above it: " + graveyard,
                graveyard.indexOf(bears) < graveyard.indexOf(meower));
    }

    @Test
    public void onlyTheGraveyardPartsAreReordered() {
        setUpHuman(true);
        final List<CostPart> parts = new Cost("1 T PayLife<2> Discard<1/Card> Sac<1/CARDNAME>", true).getCostPartsWithZeroMana();
        final List<Class<?>> before = Lists.newArrayList();
        for (final CostPart part : parts) {
            before.add(part.getClass());
        }

        final List<CostPart> ordered = player.getController().orderCosts(parts);

        AssertJUnit.assertEquals(parts.size(), ordered.size());
        for (int i = 0; i < parts.size(); i++) {
            final Class<?> expected = before.get(i) == CostDiscard.class ? CostSacrifice.class
                    : before.get(i) == CostSacrifice.class ? CostDiscard.class : before.get(i);
            AssertJUnit.assertEquals("part " + i + " of " + ordered, expected, ordered.get(i).getClass());
        }
    }

    @Test
    public void noPromptWithASingleGraveyardPart() {
        setUpHuman(true);
        final List<CostPart> parts = new Cost("1 T Sac<1/CARDNAME>", true).getCostPartsWithZeroMana();

        final List<CostPart> ordered = player.getController().orderCosts(parts);

        AssertJUnit.assertEquals(parts, ordered);
        verify(gui, never()).order(anyString(), anyString(), anyInt(), anyInt(), anyList(), any(), any(), anyBoolean(), anyBoolean());
    }
}
