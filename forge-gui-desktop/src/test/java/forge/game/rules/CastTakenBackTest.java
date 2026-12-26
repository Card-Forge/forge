package forge.game.rules;

import static org.testng.AssertJUnit.assertEquals;
import static org.testng.AssertJUnit.assertFalse;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.ai.ComputerUtil;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * An AI starts to cast a spell and can't finish the payment. 734.1: the cast is reversed whole and its payments are
 * canceled; no ability triggers because of it. So what was tapped for the cast is untapped and its "becomes tapped"
 * abilities do not trigger; when the cast goes through, they do. A mana ability may be reversed too, but it doesn't have
 * to be: one that isn't (a sacrificed Treasure) has happened, and what triggered on it stays.
 */
public class CastTakenBackTest extends AITest {
    private Game game;
    private Player ai;

    private void setUp() {
        game = initAndCreateGame();
        ai = game.getPlayers().get(1);
        game.getPlayers().forEach(p -> fillLibrary(p, 20));
        // the AI convokes with any creature after its own combat
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
    }

    private boolean cast(final String spell) {
        final SpellAbility sa = addCardToZone(spell, ai, ZoneType.Hand).getFirstSpellAbility();
        game.getAction().checkStateEffects(true);
        sa.setActivatingPlayer(ai);
        return ComputerUtil.handlePlayingSpellAbility(ai, sa, null);
    }

    private void resolveAll() {
        game.getAction().checkStateEffects(true);
        game.getStack().addAllTriggeredAbilitiesToStack();
        while (!game.getStack().isEmpty()) {
            game.getStack().resolveStack();
            game.getAction().checkStateEffects(true);
            game.getStack().addAllTriggeredAbilitiesToStack();
        }
    }

    private void isBackInHand() {
        assertEquals("setup: the spell is back in the hand", 1, ai.getCardsIn(ZoneType.Hand).size());
    }

    /** City of Brass: "Whenever City of Brass becomes tapped, it deals 1 damage to you." */
    @Test
    public void anUndoneManaAbilityTriggersNothing() {
        setUp();
        final Card city = addCard("City of Brass", ai);
        assertFalse("one mana short", cast("Runeclaw Bear"));
        isBackInHand();
        assertFalse("the City is tapped", city.isTapped());
        resolveAll();
        assertEquals("life", 20, ai.getLife());
    }
}
