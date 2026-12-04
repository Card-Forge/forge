package forge.ai;

import java.util.List;
import java.util.Map;

import org.testng.Assert;
import org.testng.annotations.Test;

import forge.card.ColorSet;
import forge.game.Game;
import forge.game.GameEntity;
import forge.game.card.Card;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.zone.ZoneType;

/** Blockers grouped into one class must be interchangeable to the combat predicates evaluated once per class. */
public class AiBlockerClassTest extends AITest {

    @Test
    public void attackerRequirementSeparatesBlockersItsFilterTellsApart() {
        final Game game = initAndCreateGame();
        final Player attacker = game.getPlayers().get(1);
        final Player ai = game.getPlayers().get(0);
        final Card lure = addCard("Grizzly Bears", attacker);
        lure.addChangedCardKeywords(List.of("All creatures able to block CARDNAME do so."), null, false, game.getNextTimestamp(), null);
        final Card picky = addCard("Grizzly Bears", attacker);
        picky.addChangedCardKeywords(List.of("MustBeBlockedBy Creature.Black"), null, false, game.getNextTimestamp(), null);
        final Card green = addCard("Grizzly Bears", ai);
        final Card black = addCard("Grizzly Bears", ai);
        black.addColor(ColorSet.B, false, game.getNextTimestamp(), null);
        final Combat combat = attack(game, attacker, ai, lure, picky);

        // the lure forces both to block it, except where the picky attacker's requirement exempts one
        Assert.assertNotEquals(CombatUtil.canBlock(picky, green, combat), CombatUtil.canBlock(picky, black, combat));
        final Map<Card, Integer> classes = classesAgreeingWithEngine(ai, combat, List.of(green, black));
        Assert.assertNotEquals(classes.get(green), classes.get(black));
    }

    @Test
    public void preventionNamingOneBlockerSeparatesIt() {
        final Game game = initAndCreateGame();
        final Player attacker = game.getPlayers().get(1);
        final Player ai = game.getPlayers().get(0);
        final Card oaf = addCard("Indentured Oaf", attacker);
        final Card green = addCard("Grizzly Bears", ai);
        final Card red = addCard("Grizzly Bears", ai);
        red.addColor(ColorSet.R, false, game.getNextTimestamp(), null);
        final Combat combat = attack(game, attacker, ai, oaf);

        // the Oaf's damage to red creatures is prevented, so only the green bear dies to it
        Assert.assertNotEquals(ComputerUtilCombat.canDestroyBlocker(ai, green, oaf, combat, false),
                ComputerUtilCombat.canDestroyBlocker(ai, red, oaf, combat, false));
        final Map<Card, Integer> classes = classesAgreeingWithEngine(ai, combat, List.of(green, red));
        Assert.assertNotEquals(classes.get(green), classes.get(red));
    }

    @Test
    public void preventionTreatingBlockersAlikeKeepsThemTogether() {
        final Game game = initAndCreateGame();
        final Player attacker = game.getPlayers().get(1);
        final Player ai = game.getPlayers().get(0);
        addCard("Energy Storm", ai);
        final Card giant1 = addCard("Callous Giant", ai);
        final Card giant2 = addCard("Callous Giant", ai);
        final Combat combat = attack(game, attacker, ai, addCard("Grizzly Bears", attacker));

        final Map<Card, Integer> classes = classesAgreeingWithEngine(ai, combat, List.of(giant1, giant2));
        Assert.assertEquals(classes.get(giant1), classes.get(giant2));
    }

    /** The canBlock memo is exact: blockers sharing a class get the same answer against every attacker in the combat. */
    private static Map<Card, Integer> classesAgreeingWithEngine(final Player ai, final Combat combat, final List<Card> blockers) {
        final Map<Card, Integer> classes = new AiBlockController(ai, ai).buildBlockerClasses(combat, blockers);
        for (final Card a : combat.getAttackers()) {
            for (final Card b1 : blockers) {
                for (final Card b2 : blockers) {
                    if (b1 != b2 && classes.get(b1).equals(classes.get(b2))) {
                        Assert.assertEquals(CombatUtil.canBlock(a, b1, combat), CombatUtil.canBlock(a, b2, combat),
                                b1 + " and " + b2 + " share a class but differ against " + a);
                    }
                }
            }
        }
        return classes;
    }

    private static Combat attack(final Game game, final Player attacker, final Player defender, final Card... attackers) {
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_BLOCKERS, attacker);
        for (final Card c : attacker.getCardsIn(ZoneType.Battlefield)) {
            c.setSickness(false);
        }
        game.getAction().checkStateEffects(true);
        final Combat combat = new Combat(attacker);
        for (final Card c : attackers) {
            combat.addAttacker(c, (GameEntity) defender);
        }
        game.getPhaseHandler().setCombat(combat);
        return combat;
    }
}
