package forge.ai;

import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

public class AiAttackProtectionTest extends AITest {
    // Guardian Archon gives its controller "protection from the chosen player"
    private boolean protectedFrom(boolean chooseAttacker) {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1), opp = game.getPlayers().get(0);
        Card archon = addCard("Guardian Archon", opp);
        Card bear = addCard("Grizzly Bears", ai);
        archon.setChosenPlayer(chooseAttacker ? ai : opp);
        SpellAbility pumpYou = null;
        for (SpellAbility sa : archon.getSpellAbilities()) {
            if (sa.getSubAbility() != null) {
                pumpYou = sa.getSubAbility();
            }
        }
        pumpYou.setActivatingPlayer(opp);
        AbilityUtils.resolve(pumpYou);
        return AiAttackController.isDamageProtected(opp, bear);
    }

    @Test
    public void protectedFromChosenPlayer() {
        AssertJUnit.assertTrue(protectedFrom(true));
    }

    @Test
    public void notProtectedFromOtherPlayers() {
        AssertJUnit.assertFalse(protectedFrom(false));
    }
}
