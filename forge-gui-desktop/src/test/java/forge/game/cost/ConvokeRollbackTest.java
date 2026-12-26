package forge.game.cost;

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

/** A spell that is taken back untaps what was tapped to convoke or improvise it (CR 734.1). */
public class ConvokeRollbackTest extends AITest {

    @Test
    public void aFailedPaymentUntapsTheConvokedCreature() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card wizard = addCard("Fugitive Wizard", ai);
        addCards("Island", 2, ai);
        final Card message = addCardToZone("Transcendent Message", ai, ZoneType.Hand);
        // the AI convokes with any creature once the opponent has attacked
        game.getPhaseHandler().devModeSet(PhaseType.END_OF_TURN, game.getPlayers().get(0));
        game.getAction().checkStateEffects(true);
        final SpellAbility sa = message.getFirstSpellAbility();
        sa.setActivatingPlayer(ai);
        sa.setXManaCostPaid(0);

        assertFalse("one mana short", ComputerUtil.handlePlayingSpellAbility(ai, sa, null));
        assertEquals("back in the hand", 1, ai.getCardsIn(ZoneType.Hand).size());
        assertFalse("untapped again", wizard.isTapped());
        assertFalse("the lands too", ai.getCardsIn(ZoneType.Battlefield).anyMatch(Card::isTapped));
    }
}
