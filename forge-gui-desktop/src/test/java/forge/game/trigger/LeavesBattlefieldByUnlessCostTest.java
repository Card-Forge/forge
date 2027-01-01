package forge.game.trigger;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

public class LeavesBattlefieldByUnlessCostTest extends AITest {

    @Test
    public void munitionsTriggersWhenSacrificedToDaretti() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Player opponent = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, p);

        Card daretti = addCard("Daretti, Ingenious Iconoclast", p);
        Card munitions = addToken("munitions", p);
        Card bears = addCard("Grizzly Bears", opponent);
        game.getAction().checkStateEffects(true);

        SpellAbility sa = null;
        for (SpellAbility s : daretti.getSpellAbilities()) {
            if (s.getApi() == ApiType.Destroy) {
                sa = s;
            }
        }
        sa.setActivatingPlayer(p);
        sa.getTargets().add(bears);

        // the sacrifice is paid while the ability resolves, before the destroy
        game.getStack().freezeStack(sa);
        AbilityUtils.resolve(sa);
        game.getStack().unfreezeStack();

        AssertJUnit.assertFalse(game.getCardState(munitions).isInPlay());
        AssertJUnit.assertFalse(game.getCardState(bears).isInPlay());

        game.getAction().checkStateEffects(true);
        game.getStack().addAllTriggeredAbilitiesToStack();
        AssertJUnit.assertEquals(1, game.getStack().size());
        AssertJUnit.assertEquals("Munitions", game.getStack().peekAbility().getHostCard().getName());
    }
}
