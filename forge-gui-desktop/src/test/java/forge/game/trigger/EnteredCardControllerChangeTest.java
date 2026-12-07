package forge.game.trigger;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

/**
 * A creature that enters and changes control before the waiting enters trigger is checked is still tested
 * as it entered.
 */
public class EnteredCardControllerChangeTest extends AITest {

    private static void resolve(String ability, Card host, Card target) {
        SpellAbility sa = AbilityFactory.getAbility(ability, host);
        sa.setActivatingPlayer(host.getController());
        sa.getTargets().add(target);
        AbilityUtils.resolve(sa);
    }

    /** Puts the creature onto p's battlefield and gives it to o while the stack is frozen, then lets triggers run. */
    private static void enterThenChangeControl(Game game, Card creature, Card pHost, Card oHost) {
        game.getStack().freezeStack(null);
        resolve("DB$ ChangeZone | Defined$ Targeted | ValidTgts$ Creature | TgtZone$ Graveyard"
                + " | Origin$ Graveyard | Destination$ Battlefield", pHost, creature);
        resolve("DB$ GainControl | Defined$ Targeted | ValidTgts$ Creature", oHost, game.getCardState(creature));
        game.getStack().unfreezeStack();
        game.getAction().checkStateEffects(true);
        game.getStack().addAllTriggeredAbilitiesToStack();
    }

    @Test
    public void enteredCardNowControlledByPlayerWithNothingEnteredThisTurn() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Player o = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, p);
        addCard("Soul Warden", p);
        Card bears = addCardToZone("Grizzly Bears", p, ZoneType.Graveyard);
        Card pHost = addCard("Forest", p);
        Card oHost = addCard("Forest", o);
        game.getAction().checkStateEffects(true);

        enterThenChangeControl(game, bears, pHost, oHost);

        AssertJUnit.assertEquals(o, game.getCardState(bears).getController());
        AssertJUnit.assertEquals(1, game.getStack().size());
        AssertJUnit.assertEquals("Soul Warden", game.getStack().peekAbility().getHostCard().getName());
    }

    @Test
    public void enteredCardNowControlledByPlayerWhoseOtherCardsEnteredThisTurn() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Player o = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, p);
        Card pHost = addCard("Forest", p);
        Card oHost = addCard("Forest", o);
        resolve("DB$ ChangeZone | Defined$ Targeted | ValidTgts$ Creature | TgtZone$ Graveyard"
                + " | Origin$ Graveyard | Destination$ Battlefield", oHost, addCardToZone("Runeclaw Bear", o, ZoneType.Graveyard));
        addCard("Soul Warden", p);
        Card bears = addCardToZone("Grizzly Bears", p, ZoneType.Graveyard);
        game.getAction().checkStateEffects(true);
        game.getStack().addAllTriggeredAbilitiesToStack();
        AssertJUnit.assertTrue(game.getStack().isEmpty());

        enterThenChangeControl(game, bears, pHost, oHost);

        AssertJUnit.assertEquals(o, game.getCardState(bears).getController());
        AssertJUnit.assertEquals(1, game.getStack().size());
        AssertJUnit.assertEquals("Soul Warden", game.getStack().peekAbility().getHostCard().getName());
    }

    @Test
    public void youControlTriggerGoesToThePlayerWhoControlledTheCreatureAsItEntered() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Player o = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, p);
        Card pOrator = addCard("Impassioned Orator", p);
        addCard("Impassioned Orator", o);
        Card bears = addCardToZone("Grizzly Bears", p, ZoneType.Graveyard);
        Card pHost = addCard("Forest", p);
        Card oHost = addCard("Forest", o);
        game.getAction().checkStateEffects(true);

        enterThenChangeControl(game, bears, pHost, oHost);

        AssertJUnit.assertEquals(o, game.getCardState(bears).getController());
        AssertJUnit.assertEquals(1, game.getStack().size());
        AssertJUnit.assertEquals(pOrator, game.getStack().peekAbility().getHostCard());
    }
}
