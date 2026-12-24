package forge.game.combat;

import forge.ai.AITest;
import forge.game.card.CardCopyService;
import forge.game.staticability.StaticAbilityCantAttackBlock;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

public class BlockRestrictionTest extends AITest {
    @Test
    public void flyingOnlyRestrictsTheFlyingAttacker() {
        var game = initAndCreateGame();
        var player = game.getPlayers().get(0);
        var hawk = addCard("Suntail Hawk", player);
        var bear = addCard("Grizzly Bears", player);
        var blocker = addCard("Grizzly Bears", game.getPlayers().get(1));

        AssertJUnit.assertFalse(CombatUtil.canBlock(hawk, blocker));
        AssertJUnit.assertTrue(CombatUtil.canBlock(bear, blocker));
    }

    @Test
    public void selfRestrictionRespectsLastKnownInformationAndInversion() {
        var game = initAndCreateGame();
        var player = game.getPlayers().get(0);
        var source = addCard("Grizzly Bears", player);
        var other = addCard("Grizzly Bears", player);
        var blocker = addCard("Grizzly Bears", game.getPlayers().get(1));
        var restriction = source.addStaticAbility("Mode$ CantBlockBy | ValidAttacker$ Creature.Self");
        var copy = CardCopyService.getLKICopy(source);

        AssertJUnit.assertNotSame(source, copy);
        AssertJUnit.assertTrue(StaticAbilityCantAttackBlock.applyCantBlockByAbility(restriction, copy, blocker));
        restriction.putParam("InvertValidAttacker", "True");
        AssertJUnit.assertFalse(StaticAbilityCantAttackBlock.applyCantBlockByAbility(restriction, copy, blocker));
        AssertJUnit.assertTrue(StaticAbilityCantAttackBlock.applyCantBlockByAbility(restriction, other, blocker));
    }
}
