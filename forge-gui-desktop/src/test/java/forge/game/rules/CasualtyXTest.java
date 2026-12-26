package forge.game.rules;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;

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
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

public class CasualtyXTest extends AITest {
    /** Casualty X: a creature with power X or greater may be sacrificed (CR 702.153a). There is none. */
    @Test
    public void casualtyXWithoutACreatureAsksForNoNumber() {
        final Game game = initAndCreateGame();
        final Player p = game.getPlayers().get(1);
        addCards("Swamp", 2, p);
        addCard("Mountain", p);
        final Card ob = addCardToZone("Ob Nixilis, the Adversary", p, ZoneType.Hand);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, p);
        game.getAction().checkStateEffects(true);
        final List<String> badRanges = new ArrayList<>();
        p.dangerouslySetController(new PlayerControllerAi(game, p, p.getLobbyPlayer()) {
            @Override
            public int chooseNumber(final SpellAbility sa, final String title, final int min, final int max) {
                if (max < min) {
                    badRanges.add(min + " to " + max);
                }
                return min;
            }
        });

        assertTrue(PlaySpellAbility.playSpellAbility(p.getController(), p, ob.getFirstSpellAbility()));
        assertEquals(badRanges, List.of());
        game.getStack().addAllTriggeredAbilitiesToStack();
        while (!game.getStack().isEmpty()) {
            game.getStack().resolveStack();
            game.getStack().addAllTriggeredAbilitiesToStack();
        }
        assertEquals(countCardsWithName(game, "Ob Nixilis, the Adversary"), 1);
    }
}
