package forge.ai;

import java.util.List;

import forge.game.Game;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

/** The AI holds its last land for a discard outlet only when there is one it can use: cycling is not one. */
public class LandDropDiscardOutletTest extends AITest {

    private boolean playsLand(String onBattlefield, String inGraveyard) {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        addCards("Swamp", 10, ai);
        if (onBattlefield != null) {
            addCard(onBattlefield, ai);
        }
        if (inGraveyard != null) {
            addCardToZone(inGraveyard, ai, ZoneType.Graveyard);
        }
        addCardToZone("Swamp", ai, ZoneType.Hand);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
        game.getAction().checkStateEffects(true);
        List<SpellAbility> chosen = ((PlayerControllerAi) ai.getController()).getAi().chooseSpellAbilityToPlay();
        return chosen != null && chosen.stream().anyMatch(SpellAbility::isLandAbility);
    }

    @Test
    public void testLandPlayedWithCyclingLandOnBattlefield() {
        AssertJUnit.assertTrue(playsLand("Fetid Pools", null));
    }

    @Test
    public void testLandPlayedWithCyclingCardInGraveyard() {
        AssertJUnit.assertTrue(playsLand(null, "Fractured Sanity"));
    }

    @Test
    public void testLandHeldForDiscardOutletOnBattlefield() {
        AssertJUnit.assertFalse(playsLand("Wild Mongrel", null));
    }
}
