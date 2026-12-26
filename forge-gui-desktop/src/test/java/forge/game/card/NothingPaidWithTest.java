package forge.game.card;

import static org.testng.AssertJUnit.assertEquals;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/** What an ability counts among the cards its cost was paid with, when there are none. */
public class NothingPaidWithTest extends AITest {

    /** Devouring Rage: "Target creature gets +3/+0 until end of turn", and +3/+0 more for each Spirit sacrificed. */
    @Test
    public void devouringRageGivesThreeWithoutASpirit() {
        final Game game = initAndCreateGame();
        final Player p = game.getPlayers().get(1);
        final Card rage = addCardToZone("Devouring Rage", p, ZoneType.Hand);
        final Card bear = addCard("Runeclaw Bear", p);
        final Card spirit = addCard("Thief of Hope", p);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, p);
        game.getAction().checkStateEffects(true);

        final SpellAbility none = rage.getFirstSpellAbility().copy(p);
        none.setXManaCostPaid(0);
        none.getTargets().add(bear);
        AbilityUtils.resolve(none);
        assertEquals(5, bear.getNetPower());

        final SpellAbility one = rage.getFirstSpellAbility().copy(p);
        one.setXManaCostPaid(1);
        one.addCostToHashList(spirit, "Sacrificed", true);
        assertEquals(6, AbilityUtils.calculateAmount(rage, "Z", one));
    }
}
