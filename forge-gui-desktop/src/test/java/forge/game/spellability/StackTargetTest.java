package forge.game.spellability;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.player.Player;
import forge.game.zone.ZoneType;

public class StackTargetTest extends AITest {
    /** The storm trigger of a spell still on the stack is not a spell: only the spell can be copied or returned. */
    @Test
    public void aStormTriggerIsNoSpell() {
        final Game game = initAndCreateGame();
        final Player me = game.getPlayers().get(1);
        final Player other = game.getPlayers().get(0);
        final SpellAbility rootha = findSAWithPrefix(addCard("Rootha, Mercurial Artist", me), "{2}, Return");
        final SpellAbility reprieve = addCardToZone("Reprieve", other, ZoneType.Hand).getFirstSpellAbility();
        final SpellAbility stifle = addCardToZone("Stifle", other, ZoneType.Hand).getFirstSpellAbility();
        rootha.setActivatingPlayer(me);
        reprieve.setActivatingPlayer(other);
        stifle.setActivatingPlayer(other);

        final SpellAbility grapeshot = addCardToZone("Grapeshot", me, ZoneType.Hand).getFirstSpellAbility();
        grapeshot.setActivatingPlayer(me);
        grapeshot.setHostCard(game.getAction().moveToStack(grapeshot.getHostCard(), grapeshot));
        grapeshot.getTargets().add(other);
        game.getTriggerHandler().resetActiveTriggers();
        game.getStack().add(grapeshot);
        game.getTriggerHandler().runWaitingTriggers();
        final SpellAbility spell = game.getStack().peekAbility();
        game.getStack().addAllTriggeredAbilitiesToStack();
        final SpellAbility storm = game.getStack().peekAbility();
        assertEquals(game.getStack().size(), 2);
        assertTrue(storm.isTrigger());

        assertTrue(rootha.canTargetSpellAbility(spell));
        assertTrue(reprieve.canTargetSpellAbility(spell));
        assertFalse(rootha.canTargetSpellAbility(storm), "copy target instant or sorcery spell");
        assertFalse(reprieve.canTargetSpellAbility(storm), "return target spell");
        assertTrue(stifle.canTargetSpellAbility(storm));
    }
}
