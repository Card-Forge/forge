package forge.game.rules;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import org.testng.annotations.BeforeMethod;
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

/** "Change the target" (Deflection) needs another legal target if there is one (CR 115.7a). */
public class ChangeTheTargetTest extends AITest {
    private Game game;
    private Player opp;
    private Player me;

    @BeforeMethod
    public void myMainPhase() {
        game = initAndCreateGame();
        opp = game.getPlayers().get(0);
        me = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, me);
    }

    private SpellAbility cast(final Player p, final String name, final GameObject target) {
        final Card card = addCardToZone(name, p, ZoneType.Hand);
        final SpellAbility sa = card.getFirstSpellAbility();
        sa.setActivatingPlayer(p);
        if (target != null) {
            sa.getTargets().add(target);
        }
        sa.setHostCard(game.getAction().moveToStack(card, sa));
        game.getStack().add(sa);
        return sa;
    }

    /** Deflection resolves for a human player who cancels if that is possible, and else makes these clicks. */
    private GameObject targetAfterDeflection(final Consumer<Input> clicks) throws InterruptedException {
        final PlayerControllerHuman human = new PlayerControllerHuman(game, me, me.getOriginalLobbyPlayer());
        final IGuiGame gui = mock(IGuiGame.class);
        final AtomicBoolean canCancel = new AtomicBoolean();
        when(gui.canPickStackTargets()).thenReturn(true);
        doAnswer(call -> {
            canCancel.set(call.getArgument(2));
            return null;
        }).when(gui).updateButtons(any(), anyBoolean(), anyBoolean(), anyBoolean());
        doAnswer(call -> {
            final Input input = human.getInputQueue().getInput();
            FThreads.invokeInEdtAndWait(() -> {
                if (canCancel.get()) {
                    input.selectButtonCancel();
                } else {
                    clicks.accept(input);
                }
            });
            return null;
        }).when(gui).awaitInput(any());
        human.setGui(gui);
        me.dangerouslySetController(human);
        game.getStack().resolveStack();
        return game.getStack().peekAbility().getTargets().get(0);
    }

    @Test
    public void deflectionNeedsAnotherTarget() throws InterruptedException {
        final Card bears = addCard("Grizzly Bears", opp);
        cast(me, "Deflection", cast(me, "Shock", bears));
        assertEquals(targetAfterDeflection(input -> {
            input.selectCard(bears, null, null);
            input.selectPlayer(opp, null);
        }), opp);
        game.getStack().resolveStack();
        assertEquals(opp.getLife(), 18);
        assertTrue(bears.isInPlay());
    }

    /** Deflection is still on the stack as it resolves, so Counterspell can target it. */
    @Test
    public void aSpellThatTargetsASpellNeedsAnotherTarget() throws InterruptedException {
        final SpellAbility divination = cast(me, "Divination", null);
        final SpellAbility deflection = cast(me, "Deflection", cast(opp, "Counterspell", divination));
        assertEquals(targetAfterDeflection(input -> {
            input.selectAbility(divination);
            input.selectAbility(deflection);
        }), deflection);
    }
}
