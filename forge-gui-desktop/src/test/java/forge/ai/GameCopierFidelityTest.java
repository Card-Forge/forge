package forge.ai;

import java.util.List;

import com.google.common.collect.HashMultiset;
import com.google.common.collect.Lists;
import com.google.common.collect.Multiset;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.ai.simulation.CopyEquivalence;
import forge.ai.simulation.GameCopier;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.card.CounterEnumType;
import forge.game.card.CounterType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

// what GameCopier must carry over beyond the cards: effect cards with their abilities and the spells cast this turn
public class GameCopierFidelityTest extends AITest {

    private static String describe(final List<String> differences) {
        return String.join("\n", differences);
    }

    @Test
    public void theMonarchEffectKeepsItsTriggers() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        game.getAction().becomeMonarch(ai, null);

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());

        Card effect = null;
        for (final Card c : copy.getPlayers().get(1).getCardsIn(ZoneType.Command)) {
            if ("The Monarch".equals(c.getName())) {
                effect = c;
            }
        }
        AssertJUnit.assertNotNull(effect);
        AssertJUnit.assertEquals("the draw and the steal trigger", 2, effect.getTriggers().size());
    }

    @Test
    public void spellsCastThisTurnSurviveTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card bolt = addCardToZone("Lightning Bolt", ai, ZoneType.Graveyard);
        final SpellAbility cast = bolt.getFirstSpellAbility();
        cast.setActivatingPlayer(ai);
        game.getStack().getSpellsCastThisTurn().add(cast);
        AssertJUnit.assertEquals(1, ai.getSpellsCastThisTurn());

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertEquals("storm needs the count", 1, copy.getPlayers().get(1).getSpellsCastThisTurn());
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());
    }

    @Test
    public void aKeywordGrantedToACardInTheGraveyardSurvivesTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card bolt = addCardToZone("Lightning Bolt", ai, ZoneType.Graveyard);
        bolt.addChangedCardKeywords(Lists.newArrayList("Flashback:R"), null, false, game.getNextTimestamp(), null);
        bolt.updateKeywordsCache();

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());
        AssertJUnit.assertEquals(bolt.getKeywords().size(), copier.find(bolt).getKeywords().size());
    }

    @Test
    public void aSpellOnTheStackIsInTheHistoryOnce() {
        final Game game = initAndCreateGame();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card bear = addCard("Grizzly Bears", ai);
        final Card bolt = addCardToZone("Lightning Bolt", opp, ZoneType.Hand);
        final SpellAbility sa = bolt.getFirstSpellAbility();
        sa.setActivatingPlayer(opp);
        final Card onStack = game.getAction().moveToStack(bolt, sa);
        sa.setHostCard(onStack);
        sa.getTargets().add(bear);
        game.getStack().add(sa);
        AssertJUnit.assertEquals(1, opp.getSpellsCastThisTurn());

        final GameCopier copier = new GameCopier(game).withStack(true);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertEquals("once, not by the stack and again by the history", 1, copy.getPlayers().get(0).getSpellsCastThisTurn());
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());
    }

    @Test
    public void cardsDrawnThisTurnSurviveTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        addCardToZone("Island", ai, ZoneType.Library);
        addCardToZone("Swamp", ai, ZoneType.Library);
        ai.drawCards(1);
        AssertJUnit.assertEquals(1, ai.getNumDrawnThisTurn());

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertEquals(1, copy.getPlayers().get(1).getNumDrawnThisTurn());
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());
    }

    @Test
    public void theSpeedEffectKeepsBothFaces() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        ai.setSpeed(4);
        ai.createSpeedEffect();

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());
    }

    @Test
    public void theRingBearerStaysLegendaryInTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card bear = addCard("Grizzly Bears", ai);
        ai.createTheRing(null);
        ai.setRingLevel(1);
        ai.setNumRingTemptedYou(1);
        ai.setRingBearer(bear);
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertTrue(bear.getType().isLegendary());

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertTrue("the ring bearer is legendary in the copy too", copier.find(bear).getType().isLegendary());
        AssertJUnit.assertNotNull("tempting again must not make a second ring", copy.getPlayers().get(1).getTheRing());
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());
    }

    @Test
    public void aPlayersHexproofFromAPermanentIsNotDoubled() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        addCard("Leyline of Sanctity", ai);
        game.getAction().checkStateEffects(true);

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());
    }

    @Test
    public void aClassKeepsItsLevelInTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card cleric = addCard("Cleric Class", ai);
        cleric.setClassLevel(2);
        game.getAction().checkStateEffects(true);

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertEquals(2, copier.find(cleric).getClassLevel());
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());
    }

    @Test
    public void countersOnAnExiledCardSurviveTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card exiled = addCardToZone("Island", ai, ZoneType.Exile);
        final Multiset<CounterType> counters = HashMultiset.create();
        counters.add(CounterEnumType.TIME, 2);
        exiled.setCounters(counters);

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertEquals(2, copier.find(exiled).getCounters(CounterEnumType.TIME));
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());
    }

    @Test
    public void aStackAbilityIsNamedAsUnsupportedNotLostSilently() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card bear = addCard("Grizzly Bears", ai);
        game.getStack().add(new SpellAbility.EmptySa(forge.game.ability.ApiType.Draw, bear, ai));

        final GameCopier copier = new GameCopier(game).withStack(true);
        copier.makeCopy();
        AssertJUnit.assertTrue(copier.getIssues().contains("unsupported-stack-ability"));
    }
}
