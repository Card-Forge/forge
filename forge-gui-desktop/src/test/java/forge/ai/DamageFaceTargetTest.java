package forge.ai;

import forge.game.Game;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

/**
 * Face damage in multiplayer goes to the biggest threat rather than only the lowest life total. The tests let the AI
 * choose the targets of a real burn spell. Going face does not depend on the random roll in shouldTgtP: it is the
 * AI's own second main phase with more cards in hand than it may keep, so it casts the spell instead of discarding.
 */
public class DamageFaceTargetTest extends AITest {

    /** Three players: the threat at 20 life with three Serra Angels, the AI, and an opponent at the given life with nothing. */
    private Player[] threePlayerBoard(final Game game, final int behindLife) {
        final Player threat = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Player behind = game.getPlayers().get(2);
        threat.setLife(20, null);
        addCards("Serra Angel", 3, threat);
        behind.setLife(behindLife, null);
        return new Player[] {threat, ai, behind};
    }

    private SpellAbility aiChoosesTargets(final Game game, final Player ai, final String spell) {
        addCards("Mountain", 2, ai);
        final Card card = addCardToZone(spell, ai, ZoneType.Hand);
        for (int i = 0; i < ai.getMaxHandSize(); i++) {
            addCardToZone("Mountain", ai, ZoneType.Hand); // more cards than it may keep: cast rather than discard
        }
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
        final SpellAbility sa = card.getFirstSpellAbility();
        sa.setActivatingPlayer(ai);
        SpellApiToAi.Converter.get(sa).canPlayWithSubs(ai, sa);
        return sa;
    }

    @Test
    public void testAnyTargetBurnGoesToBiggestThreat() {
        final Game game = initAndCreateThreePlayerGame();
        final Player[] p = threePlayerBoard(game, 17);
        final SpellAbility bolt = aiChoosesTargets(game, p[1], "Lightning Bolt");
        AssertJUnit.assertTrue("Lightning Bolt should hit the opponent with the big board", bolt.getTargets().contains(p[0]));
        AssertJUnit.assertFalse("Lightning Bolt should not hit the opponent who is only lowest on life", bolt.getTargets().contains(p[2]));
    }

    @Test
    public void testPlayerOnlyBurnGoesToBiggestThreat() {
        final Game game = initAndCreateThreePlayerGame();
        final Player[] p = threePlayerBoard(game, 17);
        final SpellAbility spike = aiChoosesTargets(game, p[1], "Lava Spike");
        AssertJUnit.assertTrue("Lava Spike should hit the opponent with the big board", spike.getTargets().contains(p[0]));
        AssertJUnit.assertFalse(spike.getTargets().contains(p[2]));
    }

    @Test
    public void testBurnStillFinishesLowOpponent() {
        final Game game = initAndCreateThreePlayerGame();
        final Player[] p = threePlayerBoard(game, 7);
        final SpellAbility bolt = aiChoosesTargets(game, p[1], "Lightning Bolt");
        AssertJUnit.assertTrue("damage that brings an opponent below 5 life still goes to that opponent", bolt.getTargets().contains(p[2]));
    }

    @Test
    public void testThreatThatCannotLoseLifeIsNotBurned() {
        final Game game = initAndCreateThreePlayerGame();
        final Player[] p = threePlayerBoard(game, 17);
        addCard("Platinum Emperion", p[0]); // its controller's life total can't change
        final SpellAbility bolt = aiChoosesTargets(game, p[1], "Lightning Bolt");
        AssertJUnit.assertFalse("no burn at an opponent who cannot lose life", bolt.getTargets().contains(p[0]));
        AssertJUnit.assertTrue("the opponent who can lose life is the target instead", bolt.getTargets().contains(p[2]));
    }

    @Test
    public void testOneOpponentUnchanged() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Player opponent = game.getPlayers().get(0);
        addCards("Serra Angel", 2, opponent);
        final SpellAbility bolt = aiChoosesTargets(game, ai, "Lightning Bolt");
        AssertJUnit.assertTrue(bolt.getTargets().contains(opponent));
    }
}
