package forge.ai;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.game.Game;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.spellability.AbilityManaPart;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/** Mana that "can't be spent to cast spells from your hand" (Heartwood Crafter). */
public class CantCastFromHandManaTest extends AITest {

    private AbilityManaPart crafterMana(Player p) {
        Card crafter = addCard("Heartwood Crafter", p);
        return crafter.getManaAbilities().get(0).getManaPart();
    }

    /** Puts a spell cast from its owner's hand on the stack. */
    private SpellAbility castFromHand(Game game, String name, Player p, SpellAbility target) {
        Card c = addCardToZone(name, p, ZoneType.Hand);
        SpellAbility sa = c.getFirstSpellAbility();
        sa.setActivatingPlayer(p);
        Card onStack = game.getAction().moveToStack(c, sa);
        onStack.setCastFrom(p.getZone(ZoneType.Hand));
        sa.setHostCard(onStack);
        if (target != null) {
            sa.getTargets().add(target);
        }
        game.getStack().add(sa);
        AssertJUnit.assertNotNull(game.getStack().getInstanceMatchingSpellAbilityID(sa));
        return sa;
    }

    @Test
    public void canPayUnlessCostOfResolvingSpell() {
        Game game = initAndCreateGame();
        Player me = game.getPlayers().get(0);
        Player opp = game.getPlayers().get(1);
        AbilityManaPart mana = crafterMana(me);

        SpellAbility bears = castFromHand(game, "Grizzly Bears", me, null);
        // opponent's Force Spike asks for {1}; paying it is not casting a spell
        SpellAbility forceSpike = castFromHand(game, "Force Spike", opp, bears);
        AssertJUnit.assertTrue(mana.meetsManaRestrictions(forceSpike));
    }

    @Test
    public void cannotCastSpellFromHand() {
        Game game = initAndCreateGame();
        Player me = game.getPlayers().get(0);
        AbilityManaPart mana = crafterMana(me);

        Card bears = addCardToZone("Grizzly Bears", me, ZoneType.Hand);
        SpellAbility sa = bears.getFirstSpellAbility();
        sa.setActivatingPlayer(me);
        AssertJUnit.assertFalse(mana.meetsManaRestrictions(sa));
    }

    @Test
    public void canCastSpellFromGraveyard() {
        Game game = initAndCreateGame();
        Player me = game.getPlayers().get(0);
        AbilityManaPart mana = crafterMana(me);

        Card bears = addCardToZone("Grizzly Bears", me, ZoneType.Graveyard);
        SpellAbility sa = bears.getFirstSpellAbility();
        sa.setActivatingPlayer(me);
        AssertJUnit.assertTrue(mana.meetsManaRestrictions(sa));
    }
}
