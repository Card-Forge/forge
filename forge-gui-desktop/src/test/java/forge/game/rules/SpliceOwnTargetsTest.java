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

/**
 * CR 702.47: a spliced card's text is added to the spell and has targets of its own. "That creature's controller" in
 * First Volley is the controller of First Volley's target, and "that creature" of a spliced card is that card's target.
 */
public class SpliceOwnTargetsTest extends AITest {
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

    private void cast(final Card card, final List<Card> splices, final GameObject... targets) {
        cast(card.getFirstSpellAbility(), splices, targets);
    }

    /** Casts {@code spell} the way a person's client does, with {@code splices} revealed, choosing {@code targets} in order. */
    private void cast(final SpellAbility spell, final List<Card> splices, final GameObject... targets) {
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
        assertTrue("the cast is legal", PlaySpellAbility.playSpellAbility(me.getController(), me, spell));
        assertEquals("the spell is on the stack", 1, game.getStack().size());
        assertTrue("every target is chosen", next.isEmpty());
        assertTrue("splice costs and mana cost are paid", me.getLandsInPlay().stream().allMatch(Card::isTapped));
        for (final Card c : splices) {
            assertTrue("a spliced card stays in the hand", c.isInZone(ZoneType.Hand));
        }
        game.getStack().resolveStack();
        game.getAction().checkStateEffects(true);
    }

    /** First Volley on their Giant, with Kodama's Might spliced onto it for my Bear: only they are dealt damage. */
    @Test
    public void firstVolleyDealsDamageToItsOwnTargetsController() {
        start("Mountain", "Mountain", "Forest");
        final Card theirs = addCard("Hill Giant", foe);
        final Card mine = addCard("Grizzly Bears", me);
        final Card might = addCardToZone("Kodama's Might", me, ZoneType.Hand);
        cast(addCardToZone("First Volley", me, ZoneType.Hand), List.of(might), theirs, mine);
        assertEquals("damage on the Giant", 1, theirs.getDamage());
        assertEquals("my Bear gets +2/+2", 4, mine.getNetPower());
        assertEquals("the Giant's controller is dealt 1", 19, foe.getLife());
        assertEquals("I control no creature that First Volley targets: my life", 20, me.getLife());
    }

    /**
     * The halves of a fused spell are two texts as well (CR 702.102): Toil ("Target player draws two cards and loses 2 life") on
     * me, Trouble ("deals damage to target player equal to the number of cards in that player's hand") on the opponent.
     */
    @Test
    public void eachHalfOfAFusedSpellHasItsOwnTarget() {
        start("Swamp", "Swamp", "Swamp", "Mountain", "Mountain", "Mountain");
        addCardToZone("Plains", foe, ZoneType.Hand);
        final Card toil = addCardToZone("Toil", me, ZoneType.Hand);
        final SpellAbility fused = toil.getSpellAbilities().stream().filter(s -> s.getDescription().startsWith("Fuse")).findFirst().get();
        cast(fused, List.of(), me, foe);
        assertEquals("I draw two", 2, me.getCardsIn(ZoneType.Hand).size());
        assertEquals("Toil: I lose 2", 18, me.getLife());
        assertEquals("Trouble: 1 damage for the one card in their hand", 19, foe.getLife());
    }
}
