package forge.game.replacement;

import static org.testng.AssertJUnit.assertEquals;
import static org.testng.AssertJUnit.assertTrue;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;

/** A replacement that rolls a die and then changes the damage: the changed damage is dealt (CR 614.6). */
public class DamageRollReplacementTest extends AITest {

    @Test
    public void goblinBowlingTeamDealsItsDamagePlusTheRoll() {
        final Game game = initAndCreateGame();
        final Player opponent = game.getPlayers().get(0);
        final Player controller = game.getPlayers().get(1);
        final Card team = addCard("Goblin Bowling Team", controller);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, controller);
        game.getAction().checkStateEffects(true);

        final SpellAbility sa = AbilityFactory.getAbility("DB$ DealDamage | Defined$ Opponent | NumDmg$ 1", team);
        sa.setActivatingPlayer(controller);
        AbilityUtils.resolve(sa);

        final int dealt = 20 - opponent.getLife();
        assertTrue("1 plus a die roll, not " + dealt, dealt >= 2 && dealt <= 7);
        assertEquals("one roll", 1, controller.getNumRollsThisTurn());
    }
}
