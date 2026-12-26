package forge.game.rules;

import static org.testng.AssertJUnit.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.ai.ComputerUtil;
import forge.ai.PlayerControllerAi;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.PlaySpellAbility;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.util.MyRandom;

/**
 * Reach Through Mists ({U}, "Draw a card") with two Veils of Secrecy in hand ("Splice onto Arcane - Return a blue creature
 * you control to its owner's hand"). Each splice cost is paid on its own (CR 702.47a, 601.2h): two Veils, two creatures.
 */
public class AiSplicesTest extends AITest {
    private Game game;
    private Player me;

    /** Casts it with this many Merfolk (and a white Angel) on the battlefield: {spliced Veils, creatures returned}. */
    private int[] cast(final int merfolk, final int veils, final boolean ai) {
        MyRandom.setRandom(new Random(1)); // (the AI splices or not by a roll)
        game = initAndCreateGame();
        me = game.getPlayers().get(1);
        addCard("Island", me);
        addCards("Merfolk of the Pearl Trident", merfolk, me);
        addCard("Serra Angel", me).setSickness(false);
        final Card mists = addCardToZone("Reach Through Mists", me, ZoneType.Hand);
        for (int i = 0; i < veils; i++) {
            addCardToZone("Veil of Secrecy", me, ZoneType.Hand);
        }
        game.getPlayers().forEach(p -> fillLibrary(p, 20));
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, me);
        game.getAction().checkStateEffects(true);
        final SpellAbility sa = mists.getFirstSpellAbility();
        sa.setActivatingPlayer(me);
        final boolean cast;
        if (ai) {
            cast = ComputerUtil.handlePlayingSpellAbility(me, sa, null);
        } else {
            me.dangerouslySetController(new PlayerControllerAi(game, me, me.getLobbyPlayer()) {
                @Override
                public List<Card> chooseCardsForSplice(final SpellAbility s, final List<Card> cards) {
                    return new ArrayList<>(cards); // a person reveals both
                }
            });
            cast = PlaySpellAbility.playSpellAbility(me.getController(), me, sa);
        }
        assertEquals("on the stack", cast ? 1 : 0, game.getStack().size());
        final List<Card> spliced = cast ? game.getStack().peekAbility().getSplicedCards() : null;
        return new int[] {spliced == null ? 0 : spliced.size(), merfolk - countCardsWithName(game, "Merfolk of the Pearl Trident")};
    }

    @Test
    public void oneCreaturePaysForOneVeil() {
        final int[] r = cast(1, 2, true);
        assertEquals("with one Merfolk: creatures returned for " + r[0] + " spliced Veils", r[0], r[1]);
        assertEquals("the AI still splices one", 1, r[0]);
    }
}
