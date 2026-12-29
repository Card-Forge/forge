package forge.game.rules;

import static org.testng.Assert.assertEquals;

import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.combat.Combat;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

public class PreventedAmountTest extends AITest {
    private Game game;
    private Player you;
    private Player opponent;

    @BeforeMethod
    public void twoPlayers() {
        game = initAndCreateGame();
        opponent = game.getPlayers().get(0);
        you = game.getPlayers().get(1);
    }

    private int shields() {
        return you.getCardsIn(ZoneType.Command).size();
    }

    /** Bolrac-Clan Basher is 3/2 with double strike: each Forcefield prevents all but 1 of one damage event (CR 609.7b). */
    @Test
    public void twoForcefieldsAgainstADoubleStriker() {
        final Card forcefield = addCard("Forcefield", you);
        final Card basher = addCard("Bolrac-Clan Basher", opponent);
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_BLOCKERS, opponent);
        game.getAction().checkStateEffects(true);
        final Combat combat = new Combat(opponent);
        game.getPhaseHandler().setCombat(combat);
        combat.addAttacker(basher, you);
        combat.setBlocked(basher, false);
        for (int i = 0; i < 2; i++) {
            final SpellAbility shield = findSAWithPrefix(forcefield, "{1}");
            shield.setActivatingPlayer(you);
            AbilityUtils.resolve(shield);
        }

        combat.assignCombatDamage(true);
        combat.dealAssignedDamage();
        assertEquals(you.getLife(), 19);
        assertEquals(shields(), 1);
        combat.assignCombatDamage(false);
        combat.dealAssignedDamage();
        assertEquals(you.getLife(), 18);
        assertEquals(shields(), 0);
    }

    private SpellAbility cast(final String name, final Player caster) {
        final Card card = addCardToZone(name, caster, ZoneType.Hand);
        final SpellAbility sa = card.getFirstSpellAbility();
        sa.setActivatingPlayer(caster);
        sa.setHostCard(game.getAction().moveToStack(card, sa));
        return sa;
    }

    /** Of Lava Axe's 5 damage Refraction Trap prevents 3 and Divine Deflection 1; each deals what it prevented itself (CR 615.5). */
    @Test
    public void refractionTrapFirst() {
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, opponent);
        final SpellAbility axe = cast("Lava Axe", opponent);
        axe.getTargets().add(you);
        game.getStack().add(axe);
        final SpellAbility trap = cast("Refraction Trap", you);
        trap.getSubAbility().getTargets().add(opponent);
        AbilityUtils.resolve(trap);
        final SpellAbility deflection = cast("Divine Deflection", you);
        deflection.setXManaCostPaid(1);
        deflection.getSubAbility().getTargets().add(opponent);
        AbilityUtils.resolve(deflection);
        assertEquals(shields(), 2);

        game.getStack().resolveStack();
        assertEquals(you.getLife(), 19);
        assertEquals(opponent.getLife(), 16);
        assertEquals(shields(), 0);
    }
}
