package forge.game.rules;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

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

public class RikuTest extends AITest {
    /** Riku of Many Paths counts the modes chosen for the spell; the text of a card spliced onto it is no mode (CR 702.47). */
    @Test
    public void rikuWithSplice() {
        final Game game = initAndCreateGame();
        final Player foe = game.getPlayers().get(0);
        final Player me = game.getPlayers().get(1);
        addCards("Swamp", 2, me);
        addCards("Island", 3, me);
        addCard("Riku of Many Paths", me);
        final Card giant = addCard("Hill Giant", foe);
        final Card brutality = addCardToZone("Collective Brutality", me, ZoneType.Hand);
        final Card everdream = addCardToZone("Everdream", me, ZoneType.Hand);
        addCardToZone("Forest", me, ZoneType.Hand); // discarded for escalate
        final AtomicInteger offered = new AtomicInteger();
        me.dangerouslySetController(new PlayerControllerAi(game, me, me.getLobbyPlayer()) {
            @Override
            public List<AbilitySub> chooseModeForAbility(final SpellAbility sa, final List<AbilitySub> possible, final int min, final int num,
                    final boolean allowRepeat) {
                if (sa.isTrigger()) {
                    offered.set(num);
                    return new ArrayList<>();
                }
                return new ArrayList<>(possible.subList(0, 2));
            }

            @Override
            public List<Card> chooseCardsForSplice(final SpellAbility sa, final List<Card> cards) {
                return new ArrayList<>(List.of(everdream));
            }

            @Override
            public boolean chooseTargetsFor(final SpellAbility sa) {
                return sa.getTargets().add(sa.canTarget(giant) ? giant : foe);
            }
        });
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, me);
        game.getAction().checkStateEffects(true);
        game.getTriggerHandler().resetActiveTriggers();

        assertTrue(PlaySpellAbility.playSpellAbility(me.getController(), me, brutality.getFirstSpellAbility()));
        game.getTriggerHandler().runWaitingTriggers();
        game.getStack().addAllTriggeredAbilitiesToStack();
        assertEquals(offered.get(), 2);
    }
}
