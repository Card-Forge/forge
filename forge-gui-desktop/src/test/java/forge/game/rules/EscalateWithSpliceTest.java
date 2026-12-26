package forge.game.rules;

import static org.testng.AssertJUnit.assertEquals;
import static org.testng.AssertJUnit.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.ai.PlayerControllerAi;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.PlaySpellAbility;
import forge.game.player.Player;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * Collective Brutality: "Escalate-Discard a card. (Pay this cost for each mode chosen beyond the first.)" A card spliced onto
 * it (Everdream, "Splice onto instant or sorcery {2}{U}") changes nothing about that (CR 702.120a). A person casts it here.
 */
public class EscalateWithSpliceTest extends AITest {
    /** Casts it with these modes, paying {1}{B} (and {2}{U} for Everdream) with every land: how many cards are discarded. */
    private int cast(final boolean splice, final int... modes) {
        final Game game = initAndCreateGame();
        final Player me = game.getPlayers().get(1), foe = game.getPlayers().get(0);
        addCards("Swamp", 2, me);
        addCards("Island", splice ? 3 : 0, me);
        final Card bears = addCard("Hill Giant", foe);
        final Card dream = addCardToZone("Everdream", me, ZoneType.Hand);
        final Card brutality = addCardToZone("Collective Brutality", me, ZoneType.Hand);
        addCardToZone("Forest", me, ZoneType.Hand);
        addCardToZone("Forest", me, ZoneType.Hand);
        me.dangerouslySetController(new PlayerControllerAi(game, me, me.getLobbyPlayer()) {
            @Override
            public List<AbilitySub> chooseModeForAbility(final SpellAbility sa, final List<AbilitySub> possible, final int min, final int num, final boolean rep) {
                final List<AbilitySub> r = new ArrayList<>();
                for (final int m : modes) {
                    r.add(possible.get(m));
                }
                return r;
            }
            @Override
            public List<Card> chooseCardsForSplice(final SpellAbility sa, final List<Card> cards) {
                return splice ? new ArrayList<>(List.of(dream)) : new ArrayList<>();
            }
            @Override
            public boolean chooseTargetsFor(final SpellAbility sa) {
                return sa.getTargets().add(sa.canTarget(bears) ? bears : foe);
            }
        });
        game.getPlayers().forEach(p -> fillLibrary(p, 10));
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, me);
        game.getAction().checkStateEffects(true);
        assertTrue(PlaySpellAbility.playSpellAbility(me.getController(), me, brutality.getFirstSpellAbility()));
        assertTrue(me.getLandsInPlay().stream().allMatch(Card::isTapped));
        return me.getCardsIn(ZoneType.Graveyard).size();
    }
    @Test
    public void escalateIsPaidWithASplicedCardToo() {
        assertEquals("cards discarded for two modes, with Everdream spliced", 1, cast(true, 0, 1));
        assertEquals("cards discarded for three modes, with Everdream spliced", 2, cast(true, 0, 1, 2));
    }
}
