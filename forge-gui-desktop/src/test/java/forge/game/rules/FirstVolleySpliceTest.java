package forge.game.rules;

import static org.testng.AssertJUnit.assertEquals;
import static org.testng.AssertJUnit.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.ai.PlayerControllerAi;
import forge.game.Game;
import forge.game.GameObject;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.PlaySpellAbility;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/** CR 702.47: the spell has the spliced card's effects too: Glacial Ray spliced onto First Volley deals its 2 damage. */
public class FirstVolleySpliceTest extends AITest {
    private Game game;
    private Player me;
    private Player foe;

    private void start(final String... lands) {
        game = initAndCreateGame();
        me = game.getPlayers().get(1);
        foe = game.getPlayers().get(0);
        for (final String land : lands) {
            addCard(land, me);
        }
        game.getPlayers().forEach(p -> fillLibrary(p, 10));
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, me);
    }

    /** Casts {@code spell} the way a person's client does, with {@code splices} revealed, choosing {@code targets} in order. */
    private void cast(final Card spell, final List<Card> splices, final GameObject... targets) {
        final Deque<GameObject> next = new ArrayDeque<>(List.of(targets));
        me.dangerouslySetController(new PlayerControllerAi(game, me, me.getLobbyPlayer()) {
            @Override
            public List<Card> chooseCardsForSplice(final SpellAbility sa, final List<Card> cards) {
                assertTrue("the splices are offered", cards.containsAll(splices));
                return new ArrayList<>(splices);
            }

            @Override
            public boolean chooseTargetsFor(final SpellAbility sa) {
                final GameObject target = next.poll();
                return target != null && sa.canTarget(target) && sa.getTargets().add(target);
            }
        });
        game.getAction().checkStateEffects(true);
        assertTrue("the cast is legal", PlaySpellAbility.playSpellAbility(me.getController(), me, spell.getFirstSpellAbility()));
        assertEquals("the spell is on the stack", 1, game.getStack().size());
        assertTrue("every target is chosen", next.isEmpty());
        assertTrue("splice costs and mana cost are paid", me.getLandsInPlay().stream().allMatch(Card::isTapped));
        for (final Card c : splices) {
            assertTrue("a spliced card stays in the hand", c.isInZone(ZoneType.Hand));
        }
        game.getStack().resolveStack();
        game.getAction().checkStateEffects(true);
    }

    @Test
    public void glacialRaySplicedOntoFirstVolleyDealsItsDamage() {
        start("Mountain", "Mountain", "Mountain", "Mountain");
        final Card giant = addCard("Hill Giant", foe);
        final Card ray = addCardToZone("Glacial Ray", me, ZoneType.Hand);
        cast(addCardToZone("First Volley", me, ZoneType.Hand), List.of(ray), giant, foe);
        assertEquals("damage on the Giant", 1, giant.getDamage());
        assertEquals("1 from First Volley and 2 from Glacial Ray: their life", 17, foe.getLife());
    }
}
