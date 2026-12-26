package forge.game.spellability;

import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.zone.ZoneType;

public class StackTargetTest extends AITest {
    @Test
    public void aSpellOrPermanentIsNoAbility() {
        final Game game = initAndCreateGame();
        final Player me = game.getPlayers().get(1);
        final Player other = game.getPlayers().get(0);
        final SpellAbility gust = addCardToZone("Aether Gust", me, ZoneType.Hand).getFirstSpellAbility();
        final SpellAbility stifle = addCardToZone("Stifle", me, ZoneType.Hand).getFirstSpellAbility();
        gust.setActivatingPlayer(me);
        stifle.setActivatingPlayer(me);

        final Card forest = addCard("Forest", other);
        final SpellAbility untap = findSAWithPrefix(addCard("Arbor Elf", other), "{T}: Untap target Forest");
        untap.setActivatingPlayer(other);
        untap.getTargets().add(forest);
        game.getStack().add(untap);
        final SpellAbility ability = game.getStack().peekAbility();
        assertFalse(gust.canTargetSpellAbility(ability), "the ability of a green permanent");
        assertTrue(stifle.canTargetSpellAbility(ability), "an ability, for a card that says so");

        final SpellAbility bears = addCardToZone("Grizzly Bears", other, ZoneType.Hand).getFirstSpellAbility();
        bears.setActivatingPlayer(other);
        bears.setHostCard(game.getAction().moveToStack(bears.getHostCard(), bears));
        game.getStack().add(bears);
        assertTrue(gust.canTargetSpellAbility(game.getStack().peekAbility()), "a green spell");
    }
}
