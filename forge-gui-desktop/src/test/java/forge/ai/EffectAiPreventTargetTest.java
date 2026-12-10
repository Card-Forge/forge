package forge.ai;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.game.Game;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.WrappedAbility;

/**
 * Harvestguard Alseids' constellation trigger ("prevent all damage that would be dealt to target creature this turn")
 * used to fall through to EffectAi's generic trigger targeting, which picks the opponent's best permanent, so the AI
 * protected the opponent's Serra Angel instead of its own creature (Card-Forge/forge#8479).
 */
public class EffectAiPreventTargetTest extends AITest {

    private static SpellAbility triggerAbility(Card card) {
        SpellAbility sa = card.getTriggers().get(0).ensureAbility();
        return sa instanceof WrappedAbility ? ((WrappedAbility) sa).getWrappedAbility() : sa;
    }

    private void assertTargetsOwnCreature(PhaseType phase, boolean aiTurn) {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        ai.setTeam(0);
        Player opp = game.getPlayers().get(0);
        opp.setTeam(1);

        Card alseids = addCard("Harvestguard Alseids", ai);
        Card bears = addCard("Grizzly Bears", ai);
        Card angel = addCard("Serra Angel", opp);
        game.getPhaseHandler().devModeSet(phase, aiTurn ? ai : opp);
        game.getAction().checkStateEffects(true);

        SpellAbility sa = triggerAbility(alseids);
        sa.setActivatingPlayer(ai);
        AssertJUnit.assertTrue("mandatory trigger must be handled",
                SpellApiToAi.Converter.get(sa).doTrigger(ai, sa, true));
        AssertJUnit.assertFalse("must not protect the opponent's Serra Angel",
                sa.getTargets().getTargetCards().contains(angel));
        Card target = sa.getTargets().getFirstTargetedCard();
        AssertJUnit.assertTrue("protects one of its own creatures, got " + target,
                target == alseids || target == bears);
    }

    @Test
    public void protectsOwnCreatureOnOwnTurn() {
        assertTargetsOwnCreature(PhaseType.MAIN1, true);
    }

    @Test
    public void protectsOwnCreatureOnOpponentsTurn() {
        assertTargetsOwnCreature(PhaseType.MAIN2, false);
    }
}
