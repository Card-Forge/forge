package forge.game.rules;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.testng.Assert.assertEquals;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.GameObject;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.gamemodes.match.input.Input;
import forge.gui.FThreads;
import forge.gui.interfaces.IGuiGame;
import forge.player.PlayerControllerHuman;

public class DividedTest extends AITest {
    private static SpellAbility cast(final Card card, final Player p, final GameObject target) {
        final SpellAbility sa = card.getFirstSpellAbility();
        sa.setActivatingPlayer(p);
        sa.getTargets().add(target);
        if (sa.isDividedAsYouChoose()) {
            sa.addDividedAllocation(target, 2);
        }
        sa.setHostCard(p.getGame().getAction().moveToStack(card, sa));
        p.getGame().getStack().add(sa);
        return sa;
    }

    /** Deflection resolves for a human player who would keep the target: they cancel if they can, or click the Bears first. */
    @Test
    public void dividedSpell() throws InterruptedException {
        final Game game = initAndCreateGame();
        final Player opp = game.getPlayers().get(0);
        final Player me = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, me);
        final Card bears = addCard("Grizzly Bears", opp);
        final SpellAbility bolt = cast(addCardToZone("Forked Bolt", me, ZoneType.Hand), me, bears);
        cast(addCardToZone("Deflection", me, ZoneType.Hand), me, bolt);

        final PlayerControllerHuman human = new PlayerControllerHuman(game, me, me.getOriginalLobbyPlayer());
        final IGuiGame gui = mock(IGuiGame.class);
        final AtomicBoolean canCancel = new AtomicBoolean();
        doAnswer(call -> {
            canCancel.set(call.getArgument(2));
            return null;
        }).when(gui).updateButtons(any(), anyBoolean(), anyBoolean(), anyBoolean());
        doAnswer(call -> call.<List<?>>getArgument(1).get(0)).when(gui).oneOrNone(any(), anyList());
        doAnswer(call -> {
            final Input input = human.getInputQueue().getInput();
            FThreads.invokeInEdtAndWait(() -> {
                if (canCancel.get()) {
                    input.selectButtonCancel();
                } else {
                    input.selectCard(bears, null, null);
                    input.selectPlayer(opp, null);
                }
            });
            return null;
        }).when(gui).awaitInput(any());
        human.setGui(gui);
        me.dangerouslySetController(human);

        game.getStack().resolveStack();
        assertEquals(game.getStack().peekAbility().getTargets().get(0), opp);
        game.getStack().resolveStack();
        assertEquals(opp.getLife(), 18);
    }
}
