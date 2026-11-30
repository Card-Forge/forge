package forge.game.trigger;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityStackInstance;
import forge.game.zone.ZoneType;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

/**
 * Discarding is not a look-back event (CR 603.10), so a "whenever you discard a ... card" trigger
 * checks the new object the card became after the move, with the continuous effects that apply to it
 * there (Changeling, Maskwood Nexus, Ashes of the Fallen), rather than the stale hand object.
 */
public class DiscardedTriggerTest extends AITest {

    private Player setUp(Game game) {
        Player p = game.getPlayers().get(0);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, p);
        return p;
    }

    private void discardHand(Game game, Player p) {
        game.getAction().checkStateEffects(true);
        SpellAbility sa = AbilityFactory.getAbility("DB$ Discard | Defined$ You | Mode$ Hand", addCard("Forest", p));
        sa.setActivatingPlayer(p);
        AbilityUtils.resolve(sa);
        game.getAction().checkStateEffects(true);
        game.getStack().addAllTriggeredAbilitiesToStack();
    }

    private int countTriggersOnStack(Game game, String hostName) {
        int n = 0;
        for (SpellAbilityStackInstance si : game.getStack()) {
            if (si.getSourceCard().getName().equals(hostName)) {
                n++;
            }
        }
        return n;
    }

    @Test
    public void changelingIsASpiritCardWhenDiscarded() {
        Game game = initAndCreateGame();
        Player p = setUp(game);
        addCard("Shipwreck Sifters", p);
        addCardToZone("Woodland Changeling", p, ZoneType.Hand);

        discardHand(game, p);

        AssertJUnit.assertEquals(1, countTriggersOnStack(game, "Shipwreck Sifters"));
        AssertJUnit.assertEquals(1, p.getDiscardedThisTurn().size());
    }

    @Test
    public void maskwoodNexusMakesDiscardedCreatureASpirit() {
        Game game = initAndCreateGame();
        Player p = setUp(game);
        addCard("Shipwreck Sifters", p);
        addCard("Maskwood Nexus", p);
        addCardToZone("Runeclaw Bear", p, ZoneType.Hand);

        discardHand(game, p);

        AssertJUnit.assertEquals(1, countTriggersOnStack(game, "Shipwreck Sifters"));
    }

    @Test
    public void ashesOfTheFallenAppliesToTheCardInTheGraveyard() {
        Game game = initAndCreateGame();
        Player p = setUp(game);
        addCard("Shipwreck Sifters", p);
        addCard("Ashes of the Fallen", p).setChosenType("Spirit");
        addCardToZone("Runeclaw Bear", p, ZoneType.Hand);

        discardHand(game, p);

        AssertJUnit.assertEquals(1, countTriggersOnStack(game, "Shipwreck Sifters"));
    }

    @Test
    public void nonSpiritDoesNotTrigger() {
        Game game = initAndCreateGame();
        Player p = setUp(game);
        addCard("Shipwreck Sifters", p);
        addCardToZone("Runeclaw Bear", p, ZoneType.Hand);

        discardHand(game, p);

        AssertJUnit.assertEquals(0, countTriggersOnStack(game, "Shipwreck Sifters"));
    }

    @Test
    public void madnessDiscardChecksTheExiledObject() {
        Game game = initAndCreateGame();
        Player p = setUp(game);
        addCard("Shipwreck Sifters", p);
        addCard("Maskwood Nexus", p);
        Card rootwalla = addCardToZone("Basking Rootwalla", p, ZoneType.Hand);

        discardHand(game, p);

        AssertJUnit.assertTrue(game.getCardState(rootwalla).isInZone(ZoneType.Exile));
        AssertJUnit.assertEquals(1, countTriggersOnStack(game, "Shipwreck Sifters"));
    }

    @Test
    public void madnessCardIsStillSeenAsHavingMadness() {
        Game game = initAndCreateGame();
        Player p = setUp(game);
        addCard("Anje Falkenrath", p).setTapped(true);
        addCardToZone("Basking Rootwalla", p, ZoneType.Hand);

        discardHand(game, p);

        AssertJUnit.assertEquals(1, countTriggersOnStack(game, "Anje Falkenrath"));
    }

    @Test
    public void triggeredCardStillRefersToTheCardInTheGraveyard() {
        Game game = initAndCreateGame();
        Player p = setUp(game);
        addCard("Bag of Holding", p);
        Card bear = addCardToZone("Runeclaw Bear", p, ZoneType.Hand);

        discardHand(game, p);
        AssertJUnit.assertEquals(1, countTriggersOnStack(game, "Bag of Holding"));
        playUntilStackClear(game);

        AssertJUnit.assertTrue(game.getCardState(bear).isInZone(ZoneType.Exile));
    }
}
