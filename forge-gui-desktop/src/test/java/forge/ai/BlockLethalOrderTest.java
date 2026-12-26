package forge.ai;

import forge.game.Game;
import forge.game.card.Card;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import org.testng.annotations.Test;

import java.util.List;

import static org.testng.Assert.*;

public class BlockLethalOrderTest extends AITest {
    @Test
    public void chumpDoubleStrikeInsteadOfHigherPowerIfNeededToSurvive() {
        replay(false);
    }

    @Test
    public void cannotUseIllegalSoloChumpOnMenace() {
        replay(true);
    }

    private void replay(final boolean menace) {
        final Game game = initAndCreateGame();
        final Player attacker = game.getPlayers().get(1);
        final Player defender = game.getPlayers().get(0);
        ((LobbyPlayerAi) defender.getLobbyPlayer()).setAiProfile("Default");
        defender.setLife(6, null);
        final Card highPower = addCard("Hill Giant", attacker);
        highPower.addPTBoost(2, 2, game.getNextTimestamp(), 0);
        final Card doubleStrike = addCard("Grizzly Bears", attacker);
        doubleStrike.addPTBoost(2, 2, game.getNextTimestamp(), 0);
        doubleStrike.addChangedCardKeywords(menace ? List.of("Double Strike", "Menace") : List.of("Double Strike"),
                null, false, game.getNextTimestamp(), null);
        final Card blocker = addCard("Elusive Otter", defender);
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_BLOCKERS, attacker);
        game.getAction().checkStateEffects(true);
        assertEquals(highPower.getNetPower(), 5);
        assertEquals(doubleStrike.getNetPower(), 4);
        assertTrue(CombatUtil.canBlock(highPower, blocker));
        assertTrue(CombatUtil.canBlock(doubleStrike, blocker));
        final Combat chumpHighPower = new Combat(attacker);
        chumpHighPower.addAttacker(highPower, defender);
        chumpHighPower.addAttacker(doubleStrike, defender);
        chumpHighPower.addBlocker(highPower, blocker);
        final Combat chumpDoubleStrike = new Combat(attacker);
        chumpDoubleStrike.addAttacker(highPower, defender);
        chumpDoubleStrike.addAttacker(doubleStrike, defender);
        chumpDoubleStrike.addBlocker(doubleStrike, blocker);
        assertEquals(ComputerUtilCombat.lifeThatWouldRemain(defender, chumpHighPower), -2);
        assertEquals(ComputerUtilCombat.lifeThatWouldRemain(defender, chumpDoubleStrike), 1);
        final Combat combat = new Combat(attacker);
        combat.addAttacker(highPower, defender);
        combat.addAttacker(doubleStrike, defender);
        game.getPhaseHandler().setCombat(combat);
        ((PlayerControllerAi) defender.getController()).getAi().declareBlockersFor(defender, combat);
        if (menace) {
            assertFalse(CombatUtil.canAttackerBeBlockedWithAmount(doubleStrike, 1, combat));
            assertTrue(combat.getBlockers(doubleStrike).isEmpty(), "A lone blocker cannot block menace");
        } else {
            assertEquals(ComputerUtilCombat.lifeThatWouldRemain(defender, combat), 1, "A legal chump block prevents lethal");
            assertTrue(combat.getBlockers(doubleStrike).contains(blocker));
        }
    }
}
