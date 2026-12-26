package forge.game.ability;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/** "Phases out until CARDNAME leaves the battlefield" (CR 610.4). */
public class PhaseOutUntilHostLeavesTest extends AITest {

    private Card enter(Game game, String name, Player owner) {
        Card host = addCardToZone(name, owner, ZoneType.Hand);
        game.getAction().moveToPlay(host, null, AbilityKey.newMap());
        game.getAction().checkStateEffects(true);
        playUntilStackClear(game);
        return findCardWithName(game, name);
    }

    private void ownerLeaves(String hostName) {
        Game game = initAndCreateThreePlayerGame();
        Player owner = game.getPlayers().get(1);
        Player other = game.getPlayers().get(2);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, owner);
        Card bears = addCard("Grizzly Bears", other);
        game.getAction().checkStateEffects(true);

        enter(game, hostName, owner);
        assertTrue(bears.isPhasedOut(), "setup: the creature should be phased out");

        game.onPlayerLost(owner);
        game.getAction().checkStateEffects(true);
        playUntilStackClear(game);

        assertFalse(game.isGameOver(), "setup: two players are left");
        assertFalse(bears.isPhasedOut(), "still phased out after the owner of " + hostName + " left");
        assertEquals(bears.isTapped(), hostName.equals("Oubliette"), "only Oubliette taps the creature");
        assertFalse(bears.isWontPhaseInNormal());
        assertFalse(game.getCardsIn(ZoneType.Command).anyMatch(c -> hostName.equals(String.valueOf(c.getEffectSource() == null ? null : c.getEffectSource().getName()))), "the effect should be gone");
    }

    @Test
    public void outOfTimeOwnerLeavesGame() {
        ownerLeaves("Out of Time");
    }

    @Test
    public void oublietteOwnerLeavesGame() {
        ownerLeaves("Oubliette");
    }

    /** The Moment targets a creature its controller controls: here one that another player owns. */
    @Test
    public void theMomentOwnerLeavesGame() {
        Game game = initAndCreateThreePlayerGame();
        Player owner = game.getPlayers().get(1);
        Player other = game.getPlayers().get(2);
        Card bears = addCard("Grizzly Bears", other);
        game.getAction().checkStateEffects(true);
        bears.addTempController(owner, game.getNextTimestamp());
        game.getAction().controllerChangeZoneCorrection(bears);
        Card moment = enter(game, "The Moment", owner);

        SpellAbility sa = findSAWithPrefix(moment, "{2}, {T}:");
        sa.setActivatingPlayer(owner);
        assertTrue(sa.canTarget(bears), "setup: The Moment can target a creature its controller controls");
        sa.getTargets().add(bears);
        AbilityUtils.resolve(sa);
        playUntilStackClear(game);
        assertTrue(bears.isPhasedOut(), "setup: the creature should be phased out");

        game.onPlayerLost(owner);
        game.getAction().checkStateEffects(true);
        playUntilStackClear(game);
        assertFalse(bears.isPhasedOut(), "still phased out after the owner of The Moment left");
        assertEquals(bears.getController(), other, "the creature returns to its owner");
    }

    @Test
    public void ownerLeavesWhileAnotherPlayerControlsOutOfTime() {
        Game game = initAndCreateThreePlayerGame();
        Player owner = game.getPlayers().get(1);
        Player other = game.getPlayers().get(2);
        Card bears = addCard("Grizzly Bears", other);
        game.getAction().checkStateEffects(true);

        Card host = enter(game, "Out of Time", owner);
        host.addTempController(other, game.getNextTimestamp());
        game.getAction().controllerChangeZoneCorrection(host);
        assertTrue(bears.isPhasedOut(), "setup: the creature should be phased out");

        game.onPlayerLost(owner);
        assertFalse(bears.isPhasedOut(), "still phased out after the owner of Out of Time left");
    }

    /** CR 610.4a: phased in by something else, so the creature no longer waits for Out of Time. */
    @Test
    public void creaturePhasedInEarlierIsNotPhasedInAgain() {
        Game game = initAndCreateThreePlayerGame();
        Player owner = game.getPlayers().get(1);
        Player other = game.getPlayers().get(2);
        Card bears = addCard("Grizzly Bears", other);
        game.getAction().checkStateEffects(true);
        enter(game, "Out of Time", owner);

        bears.phase(false);
        bears.setWontPhaseInNormal(false);
        game.getTriggerHandler().runWaitingTriggers();
        assertFalse(bears.isPhasedOut(), "setup: phased in by another effect");
        bears.phase(false);
        assertTrue(bears.isPhasedOut(), "setup: phased out again by another effect");

        game.onPlayerLost(owner);
        assertTrue(bears.isPhasedOut(), "must wait for its controller's untap step");
    }

    /** CR 610.4: the creature no longer waits for Out of Time, so it phases in at a later untap step. */
    @Test
    public void creatureThatCantPhaseInNowPhasesInLater() {
        Game game = initAndCreateThreePlayerGame();
        Player owner = game.getPlayers().get(1);
        Player other = game.getPlayers().get(2);
        Card bears = addCard("Grizzly Bears", other);
        game.getAction().checkStateEffects(true);
        Card host = enter(game, "Out of Time", owner);
        assertTrue(bears.isWontPhaseInNormal(), "setup: waits for Out of Time");

        addCard("Disciple of Caelus Nin", owner); // "Permanents can't phase in."
        game.getAction().checkStateEffects(true);
        game.getAction().destroy(host, null, false, AbilityKey.newMap());
        game.getAction().checkStateEffects(true);
        playUntilStackClear(game);

        assertTrue(bears.isPhasedOut(), "Disciple of Caelus Nin keeps it phased out");
        assertFalse(bears.isWontPhaseInNormal(), "it phases in at a later untap step");
    }

    @Test
    public void outOfTimeDestroyed() {
        Game game = initAndCreateThreePlayerGame();
        Player owner = game.getPlayers().get(1);
        Player other = game.getPlayers().get(2);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, owner);
        Card bears = addCard("Grizzly Bears", other);
        game.getAction().checkStateEffects(true);

        Card host = enter(game, "Out of Time", owner);
        assertTrue(bears.isPhasedOut(), "setup: the creature should be phased out");

        game.getAction().destroy(host, null, false, AbilityKey.newMap());
        game.getAction().checkStateEffects(true);
        playUntilStackClear(game);
        assertFalse(bears.isPhasedOut(), "still phased out after Out of Time was destroyed");
    }
}
