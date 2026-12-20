package forge.ai;

import java.util.List;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.ai.simulation.CopyEquivalence;
import forge.ai.simulation.GameCopier;
import forge.ai.simulation.SimAudit;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.card.CounterEnumType;
import forge.game.player.Player;
import forge.game.zone.ZoneType;

// CopyEquivalence accepts a faithful copy and sees a copy that differs, e.g. an attachment on a same-named object
public class CopyEquivalenceTest extends AITest {

    private static String describe(final List<String> differences) {
        return String.join("\n", differences);
    }

    private static List<String> diff(final Game game, final GameCopier copier, final Game copy) {
        return CopyEquivalence.diff(game, copy, copier);
    }

    @Test
    public void aFaithfulCopyOfABoardIsEquivalent() {
        final Game game = initAndCreateGame();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        addCard("Grizzly Bears", ai).setDamage(1);
        addCard("Forest", ai).setTapped(true);
        addCard("Grizzly Bears", opp);
        addCardToZone("Lightning Bolt", ai, ZoneType.Hand);
        addCardToZone("Giant Growth", ai, ZoneType.Graveyard);
        addCardToZone("Island", ai, ZoneType.Library);
        addCardToZone("Swamp", ai, ZoneType.Library);
        addCardToZone("Mountain", ai, ZoneType.Library);
        ai.setPoisonCounters(2, opp);
        ai.setCounters(CounterEnumType.ENERGY, 3, null, false);

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final List<String> differences = diff(game, copier, copy);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());
    }

    @Test
    public void anAttachmentOnAnotherObjectWithTheSameNameIsADifference() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card first = addCard("Grizzly Bears", ai);
        final Card second = addCard("Grizzly Bears", ai);
        addCard("Bonesplitter", ai).attachToEntity(first, null);
        // the original must have its static effects applied, as the copy does
        game.getAction().checkStateEffects(true);

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertTrue("a faithful copy first:\n" + describe(diff(game, copier, copy)), diff(game, copier, copy).isEmpty());

        // equipment now on the other bear of the copy: both are "Grizzly Bears", which a comparison by names would not tell
        Card copiedEquipment = null;
        for (final Card c : copy.getCardsIn(ZoneType.Battlefield)) {
            if ("Bonesplitter".equals(c.getName())) {
                copiedEquipment = c;
            }
        }
        AssertJUnit.assertNotNull(copiedEquipment);
        copiedEquipment.attachToEntity(copier.find(second), null);

        final List<String> differences = diff(game, copier, copy);
        AssertJUnit.assertFalse("a moved attachment must be seen", differences.isEmpty());
        boolean attachmentSeen = false;
        for (final String line : differences) {
            attachmentSeen |= line.contains("#on:") || line.contains("#attached:");
        }
        AssertJUnit.assertTrue("the difference is the attachment:\n" + describe(differences), attachmentSeen);
    }

    @Test
    public void aChangedPlayerResourceIsADifference() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertTrue(diff(game, copier, copy).isEmpty());

        copier.find(ai).setLife(ai.getLife() - 3, null);
        final List<String> differences = diff(game, copier, copy);
        AssertJUnit.assertEquals(describe(differences), 1, differences.size());
        AssertJUnit.assertTrue(describe(differences), differences.get(0).contains(".life"));

        copier.find(ai).setPoisonCounters(1, copier.find(game.getPlayers().get(0)));
        boolean poisonSeen = false;
        for (final String line : diff(game, copier, copy)) {
            poisonSeen |= line.contains(".poison");
        }
        AssertJUnit.assertTrue(describe(diff(game, copier, copy)), poisonSeen);
    }

    @Test
    public void aChangedCardStateIsADifference() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card bear = addCard("Grizzly Bears", ai);
        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertTrue(diff(game, copier, copy).isEmpty());

        copier.find(bear).setTapped(true);
        final List<String> differences = diff(game, copier, copy);
        AssertJUnit.assertEquals(describe(differences), 1, differences.size());
        AssertJUnit.assertTrue(describe(differences), differences.get(0).contains("tapped"));
    }

    @Test
    public void aCardInAnotherZoneIsADifference() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card bear = addCard("Grizzly Bears", ai);
        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertTrue(diff(game, copier, copy).isEmpty());

        copy.getAction().exile(copier.find(bear), null, null);
        final List<String> differences = diff(game, copier, copy);
        AssertJUnit.assertFalse(describe(differences), differences.isEmpty());
    }

    @Test
    public void theGateRejectsAndCountsADifferingCopy() {
        SimAudit.reset();
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertTrue(CopyEquivalence.passes(game, copy, copier));

        copier.find(ai).setLife(1, null);
        AssertJUnit.assertFalse(CopyEquivalence.passes(game, copy, copier));
        AssertJUnit.assertTrue(SimAudit.summary(), SimAudit.summary().contains("copy-differs:player.life=1"));
        SimAudit.reset();
    }

    @Test
    public void differencesAreCountedByKindNotByObject() {
        AssertJUnit.assertEquals("card.tapped", CopyEquivalence.kindOf("c12#tapped: [false] vs [true]"));
        AssertJUnit.assertEquals("effect.triggers", CopyEquivalence.kindOf("~Windbrisk Heights (130)'s Effect/p1#triggers: [3] vs [0]"));
        AssertJUnit.assertEquals("card.on", CopyEquivalence.kindOf("c3#on: [c1] vs [c2]"));
        AssertJUnit.assertEquals("player.life", CopyEquivalence.kindOf("p1.life: [20] vs [17]"));
        AssertJUnit.assertEquals("player.zone", CopyEquivalence.kindOf("p2.Hand: [a] vs [b]"));
        AssertJUnit.assertEquals("game.stack", CopyEquivalence.kindOf("game.stack: [a] vs [b]"));
    }

    @Test
    public void sameNumberOfTriggersButDifferentParametersIsADifference() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card bob = addCard("Dark Confidant", ai);
        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertTrue(diff(game, copier, copy).isEmpty());

        copier.find(bob).getTriggers().iterator().next().putParam("TriggerZones", "Graveyard");
        final List<String> differences = diff(game, copier, copy);
        boolean seen = false;
        for (final String line : differences) {
            seen |= line.contains("#triggers:");
        }
        AssertJUnit.assertTrue("a changed trigger must be seen:\n" + describe(differences), seen);
    }
}
