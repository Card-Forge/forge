package forge.ai;

import static org.testng.Assert.*;

import java.util.Random;

import org.testng.annotations.AfterMethod;
import org.testng.annotations.Test;

import forge.game.Game;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.util.MyRandom;

/** GO TO JAIL and Underdome (Unsanctioned). */
public class UnsanctionedCardsTest extends AITest {

    /**
     * Six-sided dice that roll the given faces in turn. MyRandom wraps it and draws through nextInt(), so each value
     * is chosen to make nextInt(6) come out as face - 1.
     */
    private static Random dice(int... faces) {
        return new Random() {
            private int i = 0;
            @Override
            public int nextInt() {
                return (faces[i++ % faces.length] - 1) << 1;
            }
        };
    }

    @AfterMethod
    public void restoreRandom() {
        MyRandom.setRandom(new Random());
    }

    private void resolveTriggers(Game game) {
        game.getAction().checkStateEffects(true);
        game.getStack().addAllTriggeredAbilitiesToStack();
        while (!game.getStack().isEmpty()) {
            game.getStack().resolveStack();
            game.getAction().checkStateEffects(true);
            game.getStack().addAllTriggeredAbilitiesToStack();
        }
    }

    /** Puts GO TO JAIL onto the battlefield under p's control and jails the opponent's Grizzly Bears. */
    private Card jail(Game game, Player p, Card bears) {
        Card jail = addCardToZone("GO TO JAIL", p, ZoneType.Hand);
        game.getAction().checkStateEffects(true);
        game.getAction().moveToPlay(jail, p, null, null);
        game.getAction().checkStateEffects(true);
        game.getStack().addAllTriggeredAbilitiesToStack();
        SpellAbility trigger = game.getStack().peekAbility();
        trigger.getTargets().add(bears);
        resolveTriggers(game);
        return jail;
    }

    /** Plays from the cleanup step of the player before into the upkeep of the given player, and resolves its triggers. */
    private void upkeep(Game game, Player active, int... faces) {
        game.getPhaseHandler().devModeSet(PhaseType.CLEANUP, active.getOpponents().getFirst());
        game.getAction().checkStateEffects(true);
        playUntilPhase(game, PhaseType.UPKEEP);
        MyRandom.setRandom(dice(faces));
        resolveTriggers(game);
    }

    @Test
    public void testGoToJailExilesUntilItLeaves() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(1);
        Player opp = game.getPlayers().get(0);
        Card bears = addCard("Grizzly Bears", opp);
        Card jail = jail(game, p, bears);
        assertTrue(opp.getCardsIn(ZoneType.Exile).anyMatch(c -> c.getName().equals("Grizzly Bears")));

        game.getAction().destroy(jail, null, true, null);
        resolveTriggers(game);
        assertTrue(opp.getCardsIn(ZoneType.Battlefield).anyMatch(c -> c.getName().equals("Grizzly Bears")));
    }

    @Test
    public void testGoToJailDoublesFreeTheCreature() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(1);
        Player opp = game.getPlayers().get(0);
        Card jail = jail(game, p, addCard("Grizzly Bears", opp));

        upkeep(game, opp, 4, 4);
        assertEquals(jail.getZone().getZoneType(), ZoneType.Graveyard, "doubles: sacrifice GO TO JAIL");
        assertTrue(opp.getCardsIn(ZoneType.Battlefield).anyMatch(c -> c.getName().equals("Grizzly Bears")));
    }

    @Test
    public void testGoToJailNoDoublesKeepsTheCreature() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(1);
        Player opp = game.getPlayers().get(0);
        Card jail = jail(game, p, addCard("Grizzly Bears", opp));

        upkeep(game, opp, 2, 5);
        assertEquals(jail.getZone().getZoneType(), ZoneType.Battlefield);
        assertTrue(opp.getCardsIn(ZoneType.Exile).anyMatch(c -> c.getName().equals("Grizzly Bears")));
    }

    @Test
    public void testGoToJailRollsOnlyInTheOwnersUpkeep() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(1);
        Player opp = game.getPlayers().get(0);
        Card jail = jail(game, p, addCard("Grizzly Bears", opp));

        upkeep(game, p, 3, 3);
        assertEquals(jail.getZone().getZoneType(), ZoneType.Battlefield, "no roll in the jailer's upkeep");
    }

    @Test
    public void testUnderdomeColoredManaPaysOnlyUnCosts() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(1);
        Card underdome = addCard("Underdome", p);
        SpellAbility colored = underdome.getManaAbilities().stream()
                .filter(sa -> sa.getManaPart().isAnyMana()).findFirst().orElseThrow();
        SpellAbility colorless = underdome.getManaAbilities().stream()
                .filter(sa -> !sa.getManaPart().isAnyMana()).findFirst().orElseThrow();

        SpellAbility silver = addCardToZone("Adorable Kitten", p, ZoneType.Hand).getFirstSpellAbility();
        SpellAbility black = addCardToZone("Grizzly Bears", p, ZoneType.Hand).getFirstSpellAbility();
        silver.setActivatingPlayer(p);
        black.setActivatingPlayer(p);

        assertTrue(colored.getManaPart().meetsManaRestrictions(silver), "a silver-bordered spell");
        assertFalse(colored.getManaPart().meetsManaRestrictions(black), "a black-bordered spell");
        assertTrue(colorless.getManaPart().meetsManaRestrictions(black));
    }
}
