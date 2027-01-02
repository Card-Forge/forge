package forge.gamesimulationtests.priority;

import static org.testng.Assert.assertEquals;

import org.testng.annotations.Test;

import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.zone.ZoneType;

/**
 * CR 117.2c, 117.3a: turn-based actions are dealt with before anyone receives priority, then the active player receives
 * it. A spell cast during a turn-based action (combat damage) does not give its caster priority (CR 601.2i).
 */
public class TurnBasedActionCastPriorityTest extends PriorityTestBase {

    /**
     * a's Grizzly Bears attacks and b's Vampire Nighthawk blocks. As combat damage is dealt, Nighthawk's lifelink would
     * gain b life; b's Lich turns that into draws and Archmage Ascension into a search, during which b casts Panglacial
     * Wurm. The active player a still receives priority first in the combat damage step.
     */
    @Test(timeOut = 60000)
    public void castDuringCombatDamageByNonActivePlayer() {
        setUpGame();
        final Card bears = addCard("Grizzly Bears", a);
        bears.setSickness(false);
        final Card nighthawk = addCard("Vampire Nighthawk", b);
        wurmEngine(b);
        ctrl(a).attackWith = bears;
        ctrl(b).blockWith = nighthawk;
        ctrl(b).blocked = bears;

        final Priority damage = runUntilPriorityIn(1, PhaseType.COMBAT_DAMAGE);
        assertEquals(damage.stackTop(), WURM, "b cast the Wurm as combat damage was dealt\n" + log);
        assertEquals(damage.player(), a, "the active player gets priority first after the turn-based action, not the Wurm's caster\n" + log);
    }

    /** With combat damage on the stack, a's Mogg Fanatic is sacrificed in response and still damages its blocker. */
    @Test(timeOut = 60000)
    public void sacrificedWithCombatDamageOnTheStack() {
        setUpGame();
        game.getRules().setCombatDamageOnStack(true);
        final Card fanatic = addCard("Mogg Fanatic", a);
        fanatic.setSickness(false);
        final Card giant = addCard("Hill Giant", b);
        ctrl(a).attackWith = fanatic;
        ctrl(b).blockWith = giant;
        ctrl(b).blocked = fanatic;
        ctrl(a).actIn = PhaseType.COMBAT_DAMAGE;
        firstAbility(fanatic).getTargets().add(b);
        activate(fanatic, a);

        runUntil(() -> count("Mogg Fanatic", ZoneType.Graveyard) == 1, "the sacrifice");
        assertEquals(giant.getDamage(), 0);
        runUntilPhase(1, PhaseType.COMBAT_END);
        assertEquals(giant.getDamage(), 1);
    }
}
