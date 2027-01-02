package forge.ai;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.game.Game;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.Trigger;
import forge.game.trigger.WrappedAbility;
import forge.game.zone.ZoneType;

/**
 * Felidar Guardian blinks Saheeli Rai, which comes back as a new planeswalker with a fresh count of activations, so the
 * AI copied the Guardian for ever until the heap was full. The count is kept by the card's name and the ability.
 */
public class RunawayLoopTest extends AITest {
    @Test
    public void anAbilityThatKeepsComingBackIsStoppedAfterTheLimit() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card saheeli = addCardToZone("Saheeli Rai", ai, ZoneType.Battlefield);
        SpellAbility copy = null;
        for (final SpellAbility sa : saheeli.getSpellAbilities()) {
            if (sa.isActivatedAbility() && sa.getApi() == forge.game.ability.ApiType.CopyPermanent) {
                copy = sa;
            }
        }
        AssertJUnit.assertNotNull("Saheeli's copy ability", copy);
        copy.setActivatingPlayer(ai);
        for (int i = 0; i < RunawayLoop.LIMIT - 1; i++) {
            RunawayLoop.note(ai, copy);
        }
        AssertJUnit.assertFalse("one activation short of the limit", RunawayLoop.exceeded(copy));
        RunawayLoop.note(ai, copy);
        AssertJUnit.assertTrue("at the limit", RunawayLoop.exceeded(copy));
        AssertJUnit.assertTrue("and the AI is told to stop", ComputerUtil.preventRunAwayActivations(copy));
    }

    /** Two Enduring Scalelords, each trigger of one caused by the other: the AI says yes 40 times in all, then no, for both. */
    @Test(timeOut = 60000)
    public void anOptionalTriggerThatCausesItselfIsDeclinedAfterTheLimitAcrossTwoCopies() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card[] scalelords = {
                addCardToZone("Enduring Scalelord", ai, ZoneType.Battlefield),
                addCardToZone("Enduring Scalelord", ai, ZoneType.Battlefield) };
        final Trigger[] triggers = new Trigger[2];
        final SpellAbility[] abilities = new SpellAbility[2];
        for (int i = 0; i < 2; i++) {
            triggers[i] = scalelords[i].getTriggers().get(0);
            abilities[i] = triggers[i].ensureAbility();
            abilities[i].setActivatingPlayer(ai);
            abilities[i].setOptionalTrigger(true); // what the trigger handler does for an OptionalDecider
        }
        final PlayerControllerAi controller = (PlayerControllerAi) ai.getController();
        int yes = 0;
        for (int i = 0; i < RunawayLoop.LIMIT + 10; i++) {
            final int who = i % 2; // each one's counter is the other one's trigger
            if (controller.confirmTrigger(new WrappedAbility(triggers[who], abilities[who], ai))) {
                yes++;
            }
        }
        AssertJUnit.assertTrue("the AI takes the counter to begin with", yes > 0);
        AssertJUnit.assertEquals("and stops at the limit for the two together", RunawayLoop.LIMIT, yes);
        AssertJUnit.assertFalse("the first copy is declined", controller.confirmTrigger(new WrappedAbility(triggers[0], abilities[0], ai)));
        AssertJUnit.assertFalse("and so is the second", controller.confirmTrigger(new WrappedAbility(triggers[1], abilities[1], ai)));
    }

    /** In a copy of the game a rollout plays in, the AI still says yes to an optional trigger that fires seven times in a row (a generic repeated optional trigger, as one Suture Priest drain per Xyris Snake does). */
    @Test(timeOut = 60000)
    public void anOptionalTriggerIsNotDeclinedSoonerInASimulationCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card scalelord = addCardToZone("Enduring Scalelord", ai, ZoneType.Battlefield);
        final Trigger trigger = scalelord.getTriggers().get(0);
        final SpellAbility sa = trigger.ensureAbility();
        sa.setActivatingPlayer(ai);
        sa.setOptionalTrigger(true); // what the trigger handler does for an OptionalDecider
        game.markAsSimulationCopy(); // this game stands in for the copy a rollout is played in
        final PlayerControllerAi controller = (PlayerControllerAi) ai.getController();
        int yes = 0;
        for (int i = 0; i < 7; i++) {
            if (controller.confirmTrigger(new WrappedAbility(trigger, sa, ai))) {
                yes++;
            }
        }
        AssertJUnit.assertEquals("a rollout needs all seven", 7, yes);
    }

    /** Another turn is another count: the AI takes the trigger again. */
    @Test(timeOut = 60000)
    public void theCountOfAnOptionalTriggerStartsAgainNextTurn() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(forge.game.phase.PhaseType.MAIN1, ai, 1);
        final Card scalelord = addCardToZone("Enduring Scalelord", ai, ZoneType.Battlefield);
        final Trigger trigger = scalelord.getTriggers().get(0);
        final SpellAbility sa = trigger.ensureAbility();
        sa.setActivatingPlayer(ai);
        sa.setOptionalTrigger(true); // what the trigger handler does for an OptionalDecider
        final PlayerControllerAi controller = (PlayerControllerAi) ai.getController();
        for (int i = 0; i < RunawayLoop.LIMIT; i++) {
            AssertJUnit.assertTrue(controller.confirmTrigger(new WrappedAbility(trigger, sa, ai)));
        }
        AssertJUnit.assertFalse("the limit is reached", controller.confirmTrigger(new WrappedAbility(trigger, sa, ai)));
        game.getPhaseHandler().devModeSet(forge.game.phase.PhaseType.MAIN1, ai, 2); // the next turn
        AssertJUnit.assertTrue("a new turn, a new count", controller.confirmTrigger(new WrappedAbility(trigger, sa, ai)));
    }
}
