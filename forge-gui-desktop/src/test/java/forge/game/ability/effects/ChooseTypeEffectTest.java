package forge.game.ability.effects;

import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

public class ChooseTypeEffectTest extends AITest {

    @Test
    public void banescaleSerpentEntersWhenAnOpponentsLibraryHasNoCreature() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(1);
        addCardToZone("Island", game.getPlayers().get(0), ZoneType.Library);
        Card serpent = addCardToZone("Banescale Serpent", p, ZoneType.Hand);
        SpellAbility sa = serpent.getFirstSpellAbility();
        sa.setActivatingPlayer(p);

        AbilityUtils.resolve(sa);

        serpent = game.getCardState(serpent);
        assertTrue(serpent.isInZone(ZoneType.Battlefield));
        assertFalse(serpent.hasAnyNotedType());
    }
}
