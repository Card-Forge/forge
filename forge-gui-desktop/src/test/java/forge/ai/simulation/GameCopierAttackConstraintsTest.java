package forge.ai.simulation;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.game.Game;
import forge.game.card.Card;
import forge.game.combat.AttackConstraints;
import forge.game.combat.Combat;
import forge.game.phase.PhaseType;
import forge.game.player.Player;

/** #13292: the copied combat must not list a permanent that is not a creature as an attacker. */
public class GameCopierAttackConstraintsTest extends SimulationTest {

    @Test
    public void aGodWithoutDevotionIsNotAPossibleAttackerInTheCopy() {
        final Game game = initAndCreateGame();
        final Player p = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_ATTACKERS, p);

        addCard("Grand Melee", p); // all creatures attack each combat if able
        final Card god = addCard("Heliod, God of the Sun", p);
        final Card bear = addCard("Grizzly Bears", p);
        god.setSickness(false);
        bear.setSickness(false);
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertFalse(god.isCreature());
        game.getPhaseHandler().setCombat(new Combat(p));

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();

        final Card copiedGod = (Card) copier.find(god);
        final Card copiedBear = (Card) copier.find(bear);
        final AttackConstraints constraints = copy.getPhaseHandler().getCombat().getAttackConstraints();
        AssertJUnit.assertFalse(constraints.getRequirements().containsKey(copiedGod));
        AssertJUnit.assertFalse(constraints.getLegalAttackers().getLeft().containsKey(copiedGod));
        AssertJUnit.assertTrue(constraints.getLegalAttackers().getLeft().containsKey(copiedBear));
    }
}
