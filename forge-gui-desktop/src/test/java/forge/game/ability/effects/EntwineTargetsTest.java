package forge.game.ability.effects;

import static org.testng.AssertJUnit.assertFalse;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.OptionalCost;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/** A spell cast with entwine has all its modes, so each needs a legal target (CR 702.42a, 601.2c). */
public class EntwineTargetsTest extends AITest {

    private boolean entwines(final boolean flyer) {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        addCard("Runeclaw Bear", ai);
        if (flyer) {
            addCard("Wind Drake", game.getPlayers().get(0));
        }
        final Card strike = addCardToZone("Flourishing Strike", ai, ZoneType.Hand);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, ai);
        game.getAction().checkStateEffects(true);
        final SpellAbility sa = strike.getFirstSpellAbility().copy(ai);
        sa.addOptionalCost(OptionalCost.Entwine);
        return CharmEffect.makeChoices(sa);
    }

    @Test
    public void withoutATargetForEachModeItIsNotEntwined() {
        assertFalse("no creature with flying", entwines(false));
    }
}
