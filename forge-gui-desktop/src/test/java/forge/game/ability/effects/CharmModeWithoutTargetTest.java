package forge.game.ability.effects;

import static org.testng.AssertJUnit.assertEquals;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.GameObject;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/** Dawn Charm's "counter target spell that targets you" is no mode to choose while no spell targets you (CR 700.2a). */
public class CharmModeWithoutTargetTest extends AITest {

    private int modes(final boolean atMe) {
        final Game game = initAndCreateGame();
        final Player p = game.getPlayers().get(1);
        final Player opponent = game.getPlayers().get(0);
        final Card bear = addCard("Runeclaw Bear", p);
        final Card bolt = addCardToZone("Lightning Bolt", opponent, ZoneType.Hand);
        final SpellAbility charm = addCardToZone("Dawn Charm", p, ZoneType.Hand).getFirstSpellAbility();
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, opponent);
        game.getAction().checkStateEffects(true);

        final SpellAbility spell = bolt.getFirstSpellAbility();
        spell.setActivatingPlayer(opponent);
        final GameObject target = atMe ? p : bear;
        spell.getTargets().add(target);
        spell.setHostCard(game.getAction().moveToStack(bolt, spell));
        game.getStack().addAndUnfreeze(spell);
        assertEquals(1, game.getStack().size());

        charm.setActivatingPlayer(p);
        return CharmEffect.makePossibleOptions(charm).size();
    }

    @Test
    public void aSpellThatTargetsMyCreatureCannotBeCountered() {
        assertEquals("prevent, regenerate", 2, modes(false));
    }
}
