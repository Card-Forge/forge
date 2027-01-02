package forge.game.rules;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import java.util.List;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.ai.ComputerUtil;
import forge.ai.ComputerUtilCost;
import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/** Nethergoyf's escape cost: "Exile any number of other cards from your graveyard with four or more card types among them". */
public class EscapeCardTypesTest extends AITest {
    private Player ai;

    private boolean escapeWithX(final int x) {
        final Game game = initAndCreateGame();
        ai = game.getPlayers().get(1);
        addCards("Swamp", 3, ai);
        for (final String other : List.of("Runeclaw Bear", "Hill Giant", "Forest", "Divination", "Opt")) {
            addCardToZone(other, ai, ZoneType.Graveyard);
        }
        final Card goyf = addCardToZone("Nethergoyf", ai, ZoneType.Graveyard);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
        game.getAction().checkStateEffects(true);
        final SpellAbility escape = goyf.getAllPossibleAbilities(ai, false).stream().filter(SpellAbility::isEscape).findFirst().get();
        escape.setActivatingPlayer(ai);
        escape.setXManaCostPaid(x);
        return escape.canPlay() && ComputerUtilCost.canPayCost(escape, ai, false) && ComputerUtil.handlePlayingSpellAbility(ai, escape, null);
    }

    @Test
    public void nethergoyfEscapesByExilingFourTypes() {
        assertTrue(escapeWithX(4));
        assertEquals(ai.getCardsIn(ZoneType.Exile).size(), 4);
        assertEquals(AbilityUtils.countCardTypesFromList(ai.getCardsIn(ZoneType.Exile), false), 4);
    }

    @Test
    public void nethergoyfDoesNotEscapeForItsManaAlone() {
        assertFalse(escapeWithX(0));
    }
}
