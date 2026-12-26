package forge.game.rules;

import static org.testng.AssertJUnit.assertEquals;
import static org.testng.AssertJUnit.assertTrue;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.ai.AiPlayDecision;
import forge.ai.ComputerUtil;
import forge.ai.PlayerControllerAi;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * CR 702.47: whoever pays the splice cost of Everdream ({2}{U}, "Splice onto instant or sorcery") as they cast a modal
 * spell gets its effect, "Draw a card", with those of the chosen mode. Forge's AI casts Abrade here.
 */
public class SpliceOntoModalSpellTest extends AITest {
    private Game game;
    private Player ai;
    private Player foe;
    private Card dream;

    /** The AI casts Abrade ({1}{R}) with Everdream in hand and these lands; only its mode "3 damage to target creature" has a target. */
    private void castAbrade(final int islands) {
        game = initAndCreateGame();
        ai = game.getPlayers().get(1);
        foe = game.getPlayers().get(0);
        addCard("Mountain", ai);
        addCards("Island", islands, ai);
        addCard("Grizzly Bears", foe);
        dream = addCardToZone("Everdream", ai, ZoneType.Hand);
        final Card abrade = addCardToZone("Abrade", ai, ZoneType.Hand);
        game.getPlayers().forEach(p -> fillLibrary(p, 20));
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
        game.getAction().checkStateEffects(true);
        final SpellAbility sa = abrade.getFirstSpellAbility();
        sa.setActivatingPlayer(ai);
        assertEquals("the AI wants to cast it", AiPlayDecision.WillPlay, ((PlayerControllerAi) ai.getController()).getAi().canPlaySa(sa));
        assertTrue("it casts it", ComputerUtil.handlePlayingSpellAbility(ai, sa, null));
        assertEquals("Abrade is on the stack", 1, game.getStack().size());
    }

    private void resolve() {
        game.getStack().resolveStack();
        game.getAction().checkStateEffects(true);
    }

    @Test
    public void everdreamPaidForDrawsItsCard() {
        castAbrade(4);
        assertEquals("Everdream was revealed", java.util.List.of(dream), game.getStack().peekAbility().getSplicedCards());
        assertEquals("{1}{R} and {2}{U} are paid: lands tapped", 5, ai.getLandsInPlay().stream().filter(Card::isTapped).count());
        resolve();
        assertEquals("the chosen mode kills the Bears", 0, countCardsWithName(game, "Grizzly Bears"));
        assertEquals("the hand: Everdream and the card it draws", 2, ai.getCardsIn(ZoneType.Hand).size());
    }
}
