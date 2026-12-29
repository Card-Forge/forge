package forge.game.rules;

import static org.testng.Assert.assertEquals;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

public class NomadsRepeatedTest extends AITest {
    @Test
    public void damageRedirectedToItselfTwiceIsStillDealtOnce() {
        final Game game = initAndCreateGame();
        final Player opp = game.getPlayers().get(0);
        final Player you = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, opp);
        final Card nomads = addCard("Nomads en-Kor", you);
        for (int i = 0; i < 2; i++) {
            final SpellAbility redirect = findSAWithPrefix(nomads, "{0}");
            redirect.setActivatingPlayer(you);
            redirect.resetTargets();
            redirect.getTargets().add(nomads);
            AbilityUtils.resolve(redirect);
        }
        game.getAction().checkStateEffects(true);

        final Card card = addCardToZone("Lightning Bolt", opp, ZoneType.Hand);
        final SpellAbility bolt = card.getFirstSpellAbility();
        bolt.setActivatingPlayer(opp);
        bolt.getTargets().add(nomads);
        bolt.setHostCard(game.getAction().moveToStack(card, bolt));
        AbilityUtils.resolve(bolt);
        assertEquals(nomads.getDamage(), 3);
    }
}
