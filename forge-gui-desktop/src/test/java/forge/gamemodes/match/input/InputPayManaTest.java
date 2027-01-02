package forge.gamemodes.match.input;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.card.mana.ManaAtom;
import forge.card.mana.ManaCost;
import forge.card.mana.ManaCostParser;
import forge.game.card.Card;
import forge.game.mana.Mana;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.gui.interfaces.IGuiGame;
import forge.player.PlayerControllerHuman;
import forge.util.ThreadUtil;

/** Whether the Auto button follows what is left to pay after each manual payment. */
public class InputPayManaTest extends AITest {
    private volatile boolean autoEnabled;

    private InputPayMana promptFor(final Player p, final ManaCostBeingPaid cost) {
        final PlayerControllerHuman human = new PlayerControllerHuman(p.getGame(), p, p.getOriginalLobbyPlayer());
        final IGuiGame gui = mock(IGuiGame.class);
        doAnswer(call -> {
            call.<Runnable>getArgument(0).run();
            return null;
        }).when(gui).invokeInInputThreadNowOrLater(any());
        doAnswer(call -> {
            autoEnabled = call.getArgument(3);
            return null;
        }).when(gui).updateButtons(any(), any(), any(), anyBoolean(), anyBoolean(), anyBoolean());
        doAnswer(call -> call.<List<?>>getArgument(1).get(0)).when(gui).getAbilityToPlay(any(), anyList(), any());
        human.setGui(gui);
        p.dangerouslySetController(human);

        final SpellAbility sa = addCardToZone("Grizzly Bears", p, ZoneType.Hand).getFirstSpellAbility();
        sa.setActivatingPlayer(p);
        final InputPayMana input = new InputPayManaOfCostPayment(human, cost, sa, p, null, false);
        input.showMessageInitial();
        return input;
    }

    private static ManaCostBeingPaid cost(final String manaCost) {
        return new ManaCostBeingPaid(new ManaCost(new ManaCostParser(manaCost)));
    }

    /** Mana abilities resolve on the game thread, so tapping there returns only once the prompt is up to date. */
    private static void tap(final InputPayMana input, final SpellAbility manaAbility) throws Exception {
        final FutureTask<Boolean> task = new FutureTask<>(() -> input.selectAbility(manaAbility));
        ThreadUtil.invokeInGameThread(task);
        assertTrue(task.get(30, TimeUnit.SECONDS));
        assertTrue(manaAbility.getHostCard().isTapped());
    }

    @Test
    public void autoEnabledOnceTheRestIsPayable() throws Exception {
        final Player p = initAndCreateGame().getPlayers().get(1);
        addCard("Forest", p);
        final Card city = addCard("City of Brass", p);
        p.setLife(1, null);

        final ManaCostBeingPaid cost = cost("1 G");
        final InputPayMana input = promptFor(p, cost);
        assertFalse(autoEnabled, "Auto would have to take lethal damage from City of Brass");

        tap(input, city.getManaAbilities().get(0));
        assertEquals(cost.getConvertedManaCost(), 1);
        assertTrue(autoEnabled, "Forest can pay the rest");
    }

    @Test
    public void autoDisabledOnceTheRestIsUnpayable() throws Exception {
        final Player p = initAndCreateGame().getPlayers().get(1);
        addCard("Mountain", p);
        final Card taiga = addCard("Taiga", p);

        final ManaCostBeingPaid cost = cost("1 G");
        final InputPayMana input = promptFor(p, cost);
        assertTrue(autoEnabled, "Taiga can pay {G} and Mountain {1}");

        tap(input, taiga.getManaAbilities().stream().filter(sa -> sa.canProduce("R")).findFirst().get());
        assertEquals(cost.toString(), "{G}");
        assertFalse(autoEnabled, "Mountain can't pay {G}");
    }

    @Test
    public void autoFollowsManaPaidFromPool() {
        final Player p = initAndCreateGame().getPlayers().get(1);
        final Card source = addCard("City of Brass", p);
        source.setTapped(true);
        p.getManaPool().addMana(new Mana((byte) ManaAtom.WHITE, source, null, p), new Mana((byte) ManaAtom.BLUE, source, null, p));

        final ManaCostBeingPaid cost = cost("WU WB");
        final InputPayMana input = promptFor(p, cost);
        assertFalse(autoEnabled, "Auto would spend {W} on {W/U}, and {U} can't pay {W/B}");

        input.useManaFromPool((byte) ManaAtom.BLUE);
        assertEquals(cost.toString(), "{W/B}");
        assertTrue(autoEnabled, "{W} can pay the rest");
    }
}
