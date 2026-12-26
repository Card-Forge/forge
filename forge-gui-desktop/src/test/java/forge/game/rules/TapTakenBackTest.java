package forge.game.rules;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;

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

public class TapTakenBackTest extends AITest {
    /** Doom Blade is cast with City of Brass but without a target: the cast is undone, and nothing triggers (CR 734.1). */
    @Test
    public void theCityDealsNoDamageAfterACastWithoutItsTargetIsUndone() {
        final Game game = initAndCreateGame();
        final Player p = game.getPlayers().get(1);
        final Card city = addCard("City of Brass", p);
        addCard("Swamp", p);
        addCard("Hill Giant", game.getPlayers().get(0));
        final Card blade = addCardToZone("Doom Blade", p, ZoneType.Hand);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, p);
        game.getAction().checkStateEffects(true);
        p.dangerouslySetController(new PlayerControllerAi(game, p, p.getLobbyPlayer()) {
            @Override
            public boolean chooseTargetsFor(final SpellAbility sa) {
                return true;
            }
        });

        PlaySpellAbility.playSpellAbility(p.getController(), p, blade.getFirstSpellAbility());
        game.getAction().checkStateEffects(true);
        game.getStack().addAllTriggeredAbilitiesToStack();
        while (!game.getStack().isEmpty()) {
            game.getStack().resolveStack();
        }
        assertEquals(p.getCardsIn(ZoneType.Hand).size(), 1);
        assertFalse(city.isTapped());
        assertEquals(p.getLife(), 20);
    }
}
