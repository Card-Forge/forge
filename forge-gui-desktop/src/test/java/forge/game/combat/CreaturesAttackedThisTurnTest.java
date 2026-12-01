package forge.game.combat;

import java.util.List;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.player.Player;

public class CreaturesAttackedThisTurnTest extends AITest {

    /** Declares the attackers in a new combat, as each combat of the turn does. */
    private static void attack(Game game, Player attacker, Player defender, List<Card> attackers) {
        Combat combat = new Combat(attacker);
        for (Card c : attackers) {
            combat.addAttacker(c, defender);
        }
        for (Card c : attackers) {
            CombatUtil.checkDeclaredAttacker(game, c, combat, false);
        }
    }

    /** Evaluates the count for the controller of the host, as its static ability does. */
    private static int count(Card host, String amount) {
        return AbilityUtils.calculateAmount(host, amount, host.getStaticAbilities().iterator().next());
    }

    /** Fails if a Merfolk attacking in two combats counts twice for Deepway Navigator. */
    @Test
    public void creatureAttackingInTwoCombatsCountsOnce() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(1);
        Player opponent = game.getPlayers().get(0);

        Card navigator = addCard("Deepway Navigator", p);
        List<Card> merfolk = addCards("Merfolk of the Pearl Trident", 2, p);

        attack(game, p, opponent, merfolk);
        attack(game, p, opponent, merfolk);
        game.getAction().checkStaticAbilities();

        AssertJUnit.assertEquals(2, count(navigator, "Count$CreaturesAttackedThisTurn Creature.Merfolk"));
        AssertJUnit.assertEquals(2, count(navigator, "Count$AttackersDeclared"));
        AssertJUnit.assertEquals("two Merfolk attacking twice gave the bonus", 1, merfolk.get(0).getNetPower());

        Card third = addCard("Merfolk of the Pearl Trident", p);
        attack(game, p, opponent, List.of(third));
        game.getAction().checkStaticAbilities();

        AssertJUnit.assertEquals(3, count(navigator, "Count$CreaturesAttackedThisTurn Creature.Merfolk"));
        AssertJUnit.assertEquals(2, merfolk.get(0).getNetPower());
        AssertJUnit.assertEquals(3, navigator.getNetPower());
    }

    /** Fails if attackers that are not Merfolk count for Deepway Navigator. */
    @Test
    public void onlyMerfolkAttackersCount() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(1);
        Player opponent = game.getPlayers().get(0);

        Card navigator = addCard("Deepway Navigator", p);
        List<Card> attackers = addCards("Grizzly Bears", 2, p);
        attackers.add(addCard("Merfolk of the Pearl Trident", p));

        attack(game, p, opponent, attackers);
        game.getAction().checkStaticAbilities();

        AssertJUnit.assertEquals(3, count(navigator, "Count$AttackersDeclared"));
        AssertJUnit.assertEquals(1, count(navigator, "Count$CreaturesAttackedThisTurn Creature.Merfolk"));
        AssertJUnit.assertEquals(2, navigator.getNetPower());
    }
}
