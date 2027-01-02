package forge.game.rules;

import static org.testng.AssertJUnit.assertEquals;
import static org.testng.AssertJUnit.assertTrue;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.ai.ComputerUtil;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * Hired Hexblade: "When Hired Hexblade enters, if mana from a Treasure was spent to cast it, you draw a card and you
 * lose 1 life." With {B} of a Swamp floating, a spell is paid with {B} of a Treasure (CR 601.2g, h): that mana is
 * spent, the Swamp's is left. A Hexblade cast with what is left was not cast with mana from a Treasure.
 */
public class ManaOfAnotherSourceTest extends AITest {

    private void castWithWhatIsLeft(final boolean treasureSpentBefore) {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card floating = addCard("Swamp", ai);
        final Card treasure = addToken("c_a_treasure_sac", ai);
        fillLibrary(ai, 5);
        final SpellAbility ritual = addCardToZone("Dark Ritual", ai, ZoneType.Hand).getFirstSpellAbility();
        final SpellAbility hexblade = addCardToZone("Hired Hexblade", ai, ZoneType.Hand).getFirstSpellAbility();
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
        game.getAction().checkStateEffects(true);
        ritual.setActivatingPlayer(ai);
        hexblade.setActivatingPlayer(ai);

        makeBlack(game, ai, floating);
        final SpellAbility fromTreasure = makeBlack(game, ai, treasure);
        assertEquals(2, ai.getManaPool().totalMana());
        if (treasureSpentBefore) {
            // what the payment of a spell does with a mana ability activated for it
            final ManaCostBeingPaid cost = new ManaCostBeingPaid(ritual.getPayCosts().getTotalMana());
            ai.getManaPool().payManaFromAbility(ritual, cost, fromTreasure);
            assertTrue("{B} is paid", cost.isPaid());
            assertEquals(1, ai.getManaPool().totalMana());
            assertEquals("the mana left", "Swamp", ai.getManaPool().iterator().next().getSourceCard().getName());
            addCard("Swamp", ai);
        }
        final int hand = ai.getCardsIn(ZoneType.Hand).size();
        assertTrue("cast", ComputerUtil.handlePlayingSpellAbility(ai, hexblade, null));
        do {
            game.getStack().resolveStack();
            game.getStack().addAllTriggeredAbilitiesToStack();
        } while (!game.getStack().isEmpty());
        assertEquals(1, countCardsWithName(game, "Hired Hexblade"));
        assertEquals("cards drawn", treasureSpentBefore ? 0 : 1, ai.getCardsIn(ZoneType.Hand).size() - hand + 1);
    }

    private static SpellAbility makeBlack(final Game game, final Player ai, final Card source) {
        final SpellAbility mana = source.getManaAbilities().get(0);
        mana.setActivatingPlayer(ai);
        mana.getManaPart().setExpressChoice("B");
        assertTrue(ComputerUtil.playNoStack(ai, mana, game, false));
        return mana;
    }

    @Test
    public void theTreasuresManaIsSpentOnce() {
        castWithWhatIsLeft(true);
    }
}
