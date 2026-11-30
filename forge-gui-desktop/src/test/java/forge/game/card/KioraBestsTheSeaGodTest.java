package forge.game.card;

import static org.testng.AssertJUnit.assertFalse;
import static org.testng.AssertJUnit.assertTrue;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityUtils;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;

/**
 * Kiora Bests the Sea God chapter II: "Tap all nonland permanents target opponent controls.
 * They don't untap during their controller's next untap step." The lock must cover every
 * nonland permanent, not only creatures.
 */
public class KioraBestsTheSeaGodTest extends AITest {

    @Test
    public void chapterTwoLocksAllNonlandPermanents() {
        Game game = initAndCreateGame();
        Player me = game.getPlayers().get(0);
        Player opp = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, me);

        Card kiora = addCard("Kiora Bests the Sea God", me);
        Card bears = addCard("Grizzly Bears", opp);
        Card ring = addCard("Sol Ring", opp);
        Card land = addCard("Forest", opp);
        Card mine = addCard("Sol Ring", me);
        game.getAction().checkStateEffects(true);

        SpellAbility sa = AbilityFactory.getAbility(kiora, "TrigTap");
        sa.setActivatingPlayer(me);
        sa.getTargets().add(opp);
        AbilityUtils.resolve(sa);
        game.getAction().checkStateEffects(true);

        assertTrue(bears.isTapped());
        assertTrue(ring.isTapped());
        assertFalse("lands are not tapped", land.isTapped());
        assertFalse("my permanents are not tapped", mine.isTapped());

        assertFalse("creature must not untap", bears.canUntap(opp, false));
        assertFalse("noncreature nonland permanent must not untap", ring.canUntap(opp, false));

        // a land tapped for other reasons still untaps normally
        land.tap(null, null);
        assertTrue("lands are unaffected by the lock", land.canUntap(opp, false));
    }
}
