package forge.ai;

import java.util.List;

import com.google.common.collect.HashMultiset;
import com.google.common.collect.Lists;
import com.google.common.collect.Multiset;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.ai.simulation.CopyEquivalence;
import forge.ai.simulation.FlatMonteCarloPicker;
import forge.ai.simulation.GameCopier;
import forge.game.Game;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.mana.Mana;
import forge.game.card.CounterEnumType;
import forge.game.card.CounterType;
import forge.card.GamePieceType;
import forge.game.spellability.AbilityManaPart;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.Trigger;
import forge.game.trigger.WrappedAbility;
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

    @Test
    public void aCopyThatTheCopierCannotMakeWholeIsDeclinedForSimulation() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card bear = addCard("Grizzly Bears", ai);

        final GameCopier clean = new GameCopier(game);
        clean.makeCopy();
        AssertJUnit.assertNull("nothing to decline", FlatMonteCarloPicker.unsoundCopy(clean));

        game.getStack().add(new SpellAbility.EmptySa(forge.game.ability.ApiType.Draw, bear, ai));
        final GameCopier unsound = new GameCopier(game).withStack(true);
        unsound.makeCopy();
        final String problem = FlatMonteCarloPicker.unsoundCopy(unsound);
        AssertJUnit.assertNotNull("declined", problem);
        AssertJUnit.assertTrue(problem, problem.contains("unsupported-stack-ability"));
    }

    @Test
    public void aDelayedTriggerThatIsWaitingIsReportedBecauseTheCopyDoesNotHaveIt() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card bear = addCard("Grizzly Bears", ai);

        final GameCopier clean = new GameCopier(game);
        clean.makeCopy();
        AssertJUnit.assertFalse(clean.getIssues().contains("unsupported-delayed-trigger"));

        final Trigger delayed = forge.game.trigger.TriggerHandler.parseTrigger(
                "Mode$ Phase | Phase$ End Of Turn | TriggerDescription$ Test", bear, true);
        game.getTriggerHandler().registerDelayedTrigger(delayed);
        final GameCopier copier = new GameCopier(game);
        copier.makeCopy();
        AssertJUnit.assertTrue(copier.getIssues().contains("unsupported-delayed-trigger"));
        AssertJUnit.assertNotNull(FlatMonteCarloPicker.unsoundCopy(copier));
    }

    @Test
    public void aDelayedTriggerThatAnEffectSetUpIsInTheCopyAndGoesOffThere() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Player opp = game.getPlayers().get(0);
        for (int i = 0; i < 5; i++) {
            addCard("Mountain", ai);
        }
        final Card dinosaur = addCard("Gigantosaurus", opp);
        // "when that creature dies this turn, exile all cards from its controller's graveyard"
        final Card burnAway = addCardToZone("Burn Away", ai, ZoneType.Hand);
        final SpellAbility cast = burnAway.getFirstSpellAbility();
        cast.setActivatingPlayer(ai);
        cast.getTargets().add(dinosaur);
        AssertJUnit.assertTrue(ComputerUtil.playStack(cast, ai, game));
        game.getStack().resolveStack();
        AssertJUnit.assertEquals("setup: the delayed trigger waits", 1, game.getTriggerHandler().getPendingDelayedTriggers().size());
        AssertJUnit.assertTrue("setup: the dinosaur survived", dinosaur.isInPlay());

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertFalse(copier.getIssues().toString(), copier.getIssues().contains("unsupported-delayed-trigger"));
        AssertJUnit.assertNull(FlatMonteCarloPicker.unsoundCopy(copier));
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertEquals(differences.toString(), 0, differences.size());

        final Card copyDinosaur = copier.find(dinosaur);
        final Trigger waiting = copy.getTriggerHandler().getPendingDelayedTriggers().get(0);
        AssertJUnit.assertSame("it remembers the copy's creature", copyDinosaur, waiting.getTriggerRemembered().get(0));

        // it goes off in the copy: the creature dies and the graveyard of its controller is exiled
        copy.getAction().moveToGraveyard(copyDinosaur, null);
        copy.getTriggerHandler().runWaitingTriggers();
        copy.getStack().addAllTriggeredAbilitiesToStack();
        copy.getStack().resolveStack();
        AssertJUnit.assertEquals("its controller's graveyard was exiled in the copy", 0, copy.getPlayers().get(0).getCardsIn(ZoneType.Graveyard).size());
        AssertJUnit.assertEquals("and the trigger is used up", 0, copy.getTriggerHandler().getPendingDelayedTriggers().size());
        AssertJUnit.assertEquals("the game itself is untouched", 1, game.getTriggerHandler().getPendingDelayedTriggers().size());
    }

    @Test
    public void aCreatureThatHasDealtDamageKeepsThatInTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Player opp = game.getPlayers().get(0);
        // "has hexproof if it hasn't dealt damage to any player"
        final Card palladia = addCard("Palladia-Mors, the Ruiner", ai);
        palladia.getDamageHistory().registerDamage(3, true, palladia, opp, new java.util.HashMap<>());
        game.getAction().checkStaticAbilities();
        AssertJUnit.assertFalse("setup: no hexproof once it has dealt damage", palladia.hasKeyword("Hexproof"));

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertFalse("and none in the copy", copier.find(palladia).hasKeyword("Hexproof"));
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertEquals(differences.toString(), 0, differences.size());
    }

    @Test
    public void anActivatedAbilityOnTheStackIsInTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card avizoa = addCard("Avizoa", ai);
        final SpellAbility pump = activatedAbility(avizoa);
        pump.setActivatingPlayer(ai);
        AssertJUnit.assertTrue(ComputerUtil.playStack(pump, ai, game));
        AssertJUnit.assertFalse(game.getStack().isEmpty());

        final GameCopier copier = new GameCopier(game).withStack(true);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertFalse("not named as unsupported", copier.getIssues().contains("unsupported-stack-ability"));
        AssertJUnit.assertEquals(1, copy.getStack().size());
        final SpellAbility onStack = copy.getStack().peekAbility();
        AssertJUnit.assertSame(copier.find(avizoa), onStack.getHostCard());
        AssertJUnit.assertSame(copy.getPlayers().get(1), onStack.getActivatingPlayer());
        AssertJUnit.assertNotSame("its own object, not the card's", activatedAbility(copier.find(avizoa)), onStack);
    }

    @Test
    public void anEffectUntilItsHostUntapsEndsWhenTheHostPhasesOutInTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card host = addCard("Grizzly Bears", ai);
        // the effect only starts while its host is tapped
        host.tap(false, null, null);
        host.setSVar("STTest", "Mode$ Continuous | EffectZone$ Command | Affected$ Creature | AddPower$ 1");
        final SpellAbility effect = AbilityFactory.getAbility(
                "DB$ Effect | Name$ Test | Duration$ UntilUntaps | StaticAbilities$ STTest", host);
        effect.setActivatingPlayer(ai);
        AbilityUtils.resolve(effect);
        AssertJUnit.assertEquals("the effect is in the game", 1, ai.getCardsIn(ZoneType.Command).size());

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final Player copyAi = copy.getPlayers().get(1);
        AssertJUnit.assertEquals("and in the copy", 1, copyAi.getCardsIn(ZoneType.Command).size());
        AssertJUnit.assertFalse(copier.getIssues().contains("unsupported-effect-duration"));

        copier.find(host).phase(false);
        AssertJUnit.assertEquals("it ends when its host phases out", 0, copyAi.getCardsIn(ZoneType.Command).size());
    }

    @Test
    public void anUnearthEffectEndsWhenItsCreatureLeavesPlayInTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card zombie = addCardToZone("Dregscape Zombie", ai, ZoneType.Graveyard);
        SpellAbility unearth = null;
        for (final SpellAbility sa : zombie.getSpellAbilities()) {
            if (sa.isKeyword(forge.game.keyword.Keyword.UNEARTH)) {
                unearth = sa;
            }
        }
        AssertJUnit.assertNotNull(unearth);
        unearth.setActivatingPlayer(ai);
        AbilityUtils.resolve(unearth);
        final Card unearthed = ai.getCardsIn(ZoneType.Battlefield).get(0);
        AssertJUnit.assertEquals("its effect is in the game", 1, ai.getCardsIn(ZoneType.Command).size());

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final Player copyAi = copy.getPlayers().get(1);
        AssertJUnit.assertEquals("and in the copy", 1, copyAi.getCardsIn(ZoneType.Command).size());
        AssertJUnit.assertFalse(copier.getIssues().contains("unsupported-effect-duration"));

        copy.getAction().exile(copier.find(unearthed), null, null);
        AssertJUnit.assertEquals("it goes with the creature", 0, copyAi.getCardsIn(ZoneType.Command).size());
    }

    private static WrappedAbility triggerOnTheStack(final Game game, final Card host, final Card triggerHost, final Player ai,
            final Card entered) {
        final Trigger trigger = triggerHost.getTriggers().get(0);
        final SpellAbility inner = trigger.ensureAbility().copy(host, ai, false, true);
        inner.setTrigger(trigger);
        inner.setActivatingPlayer(ai);
        final java.util.Map<AbilityKey, Object> objects = AbilityKey.newMap();
        objects.put(AbilityKey.Card, entered);
        inner.setTriggeringObjects(objects);
        final WrappedAbility wrapped = new WrappedAbility(trigger, inner, ai);
        wrapped.setActivatingPlayer(ai);
        game.getStack().add(wrapped);
        return wrapped;
    }

    @Test
    public void aTriggeredAbilityOnTheStackIsInTheCopyWithItsObjects() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card warden = addCard("Soul Warden", ai);
        final Card bears = addCard("Grizzly Bears", ai);
        triggerOnTheStack(game, warden, warden, ai, bears);
        AssertJUnit.assertEquals(1, game.getStack().size());

        final GameCopier copier = new GameCopier(game).withStack(true);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertFalse("not named as unsupported", copier.getIssues().contains("unsupported-stack-ability"));
        AssertJUnit.assertEquals(1, copy.getStack().size());
        final SpellAbility onStack = copy.getStack().peekAbility();
        AssertJUnit.assertTrue(onStack instanceof WrappedAbility);
        AssertJUnit.assertSame(copier.find(warden), onStack.getHostCard());
        AssertJUnit.assertSame(copy.getPlayers().get(1), onStack.getActivatingPlayer());
        AssertJUnit.assertSame("the card that entered is the copy's", copier.find(bears),
                onStack.getTriggeringObject(AbilityKey.Card));
        AssertJUnit.assertNotSame(bears, onStack.getTriggeringObject(AbilityKey.Card));
    }

    @Test
    public void aSagaOnItsLastChapterIsKeptByItsChapterAbilityOnTheStackInTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card saga = addCard("History of Benalia", ai);
        saga.addCounterInternal(CounterType.getType("LORE"), 3, ai, false, null, null);
        Trigger chapterThree = null;
        for (final Trigger t : saga.getTriggers()) {
            if (t.isChapter() && t.getChapter() == 3) {
                chapterThree = t;
            }
        }
        AssertJUnit.assertNotNull("setup: the third chapter", chapterThree);
        final SpellAbility inner = chapterThree.ensureAbility().copy(saga, ai, false, true);
        inner.setTrigger(chapterThree);
        inner.setActivatingPlayer(ai);
        final WrappedAbility wrapped = new WrappedAbility(chapterThree, inner, ai);
        wrapped.setActivatingPlayer(ai);
        game.getStack().add(wrapped);
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertTrue("setup: the game keeps it", saga.isInZone(ZoneType.Battlefield));

        final GameCopier copier = new GameCopier(game).withStack(true);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertTrue(copier.getIssues().toString(), copier.getIssues().isEmpty());
        AssertJUnit.assertEquals("its chapter ability is on the copy's stack", 1, copy.getStack().size());
        AssertJUnit.assertTrue("and the saga is still in play", copier.find(saga).isInZone(ZoneType.Battlefield));
    }

    @Test
    public void aTriggerThatTheCardDoesNotHaveIsReportedUnsupportedOnTheStack() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card warden = addCard("Soul Warden", ai);
        final Card bears = addCard("Grizzly Bears", ai);
        // the trigger of one card, as an ability of another: nothing on that card can be matched to it
        triggerOnTheStack(game, bears, warden, ai, bears);

        final GameCopier copier = new GameCopier(game).withStack(true);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertTrue(copier.getIssues().contains("unsupported-stack-ability"));
        AssertJUnit.assertEquals("and it is not in the copy", 0, copy.getStack().size());
    }

    @Test
    public void theModeAPermanentChoseIsKeptInTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card siege = addCard("Mirrodin Besieged", ai);
        siege.setChosenMode("Mirran");
        // the statics that key on the mode apply to the game as they do to the copy
        game.getAction().checkStaticAbilities();

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertEquals("Mirran", copier.find(siege).getChosenMode());
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertEquals(differences.toString(), 0, differences.size());
    }

    // the effect cards that end with the turn, in every command zone
    private static int effectsEndingWithTheTurn(final Game game) {
        int count = 0;
        for (final Player p : game.getPlayers()) {
            for (final Card c : p.getCardsIn(ZoneType.Command)) {
                if (!c.getSVar("EffectDuration").isEmpty()) {
                    count++;
                }
            }
        }
        return count;
    }

    @Test
    public void anEffectThatEndsWithTheTurnEndsWithItInTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        addCard("Forest", ai);
        final Card fog = addCardToZone("Fog", ai, ZoneType.Hand);
        final SpellAbility cast = fog.getFirstSpellAbility();
        cast.setActivatingPlayer(ai);
        AssertJUnit.assertTrue(ComputerUtil.playStack(cast, ai, game));
        game.getStack().resolveStack();
        AssertJUnit.assertEquals(1, effectsEndingWithTheTurn(game));

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertEquals(1, effectsEndingWithTheTurn(copy));
        copy.getEndOfTurn().executeUntil();
        AssertJUnit.assertEquals("Fog must not stop the next turn's combat damage", 0, effectsEndingWithTheTurn(copy));
    }

    @Test
    public void radiationIsCopiedOnce() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Multiset<CounterType> counters = HashMultiset.create();
        counters.add(CounterEnumType.RAD, 2);
        ai.setCounters(counters);

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        int radiationCards = 0;
        for (final Card c : copy.getPlayers().get(1).getCardsIn(ZoneType.Command)) {
            if ("Radiation".equals(c.getName())) {
                radiationCards++;
            }
        }
        AssertJUnit.assertEquals("a second Radiation card would mill twice", 1, radiationCards);
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());
    }

    @Test
    public void aPlayersProtectionEndsWithItsSourceInTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card halo = addCard("Runed Halo", ai);
        halo.addNamedCard("Grizzly Bears");
        addCard("Leyline of Sanctity", ai);
        game.getAction().checkStateEffects(true);

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());

        copy.getAction().exile(copier.find(halo), null, null);
        copy.getAction().checkStateEffects(true);
        AssertJUnit.assertTrue("the prevention of Runed Halo must go with it",
                copy.getPlayers().get(1).getKeywordCard().getReplacementEffects().isEmpty());
    }

    @Test
    public void aRingBearerThatLeftPlayIsNotCopiedAndACopyOfTheCopyWorks() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card bear = addCard("Grizzly Bears", ai);
        ai.createTheRing(null);
        ai.setRingLevel(1);
        ai.setRingBearer(bear);
        game.getAction().exile(bear, null, null);

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertNull(copy.getPlayers().get(1).getRingBearer());
        AssertJUnit.assertNotNull(new GameCopier(copy).makeCopy());
    }

    @Test
    public void floatingManaSurvivesACopyOfACopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        addCard("Swamp", ai);
        final Card ritual = addCardToZone("Dark Ritual", ai, ZoneType.Hand);
        final SpellAbility cast = ritual.getFirstSpellAbility();
        cast.setActivatingPlayer(ai);
        AssertJUnit.assertTrue(ComputerUtil.playStack(cast, ai, game));
        game.getStack().resolveStack();
        AssertJUnit.assertEquals(3, ai.getManaPool().totalMana());

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertEquals(3, copy.getPlayers().get(1).getManaPool().totalMana());
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());

        final Game copyOfCopy = new GameCopier(copy).makeCopy();
        AssertJUnit.assertEquals("the mana of the copy is copied too", 3, copyOfCopy.getPlayers().get(1).getManaPool().totalMana());
    }

    @Test
    public void aManaPartKeepsTheRestrictionAddedWhilePlaying() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card ritual = addCardToZone("Dark Ritual", ai, ZoneType.Hand);
        final AbilityManaPart part = ritual.getFirstSpellAbility().getManaPart();
        part.setExtraManaRestriction("Spell.Creature");

        final Card other = addCard("Grizzly Bears", ai);
        final AbilityManaPart copied = part.copyForGameCopy(other);
        AssertJUnit.assertEquals("Spell.Creature", copied.getExtraManaRestriction());
        AssertJUnit.assertSame(other, copied.getSourceCard());
    }

    @Test
    public void anAbilityLimitedToOnceEachTurnCannotRunAgainInTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card avizoa = addCard("Avizoa", ai);
        final SpellAbility pump = activatedAbility(avizoa);
        pump.setActivatingPlayer(ai);
        AssertJUnit.assertTrue(ComputerUtil.playStack(pump, ai, game));
        game.getStack().resolveStack();
        pump.setActivatingPlayer(ai);
        AssertJUnit.assertFalse("the limit holds in the game", pump.canPlay());

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final SpellAbility copiedPump = activatedAbility(copier.find(avizoa));
        copiedPump.setActivatingPlayer(copy.getPlayers().get(1));
        AssertJUnit.assertFalse("and in the copy", copiedPump.canPlay());
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());
    }

    @Test
    public void anEffectEndsWhenItsHostLeavesPlayInTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card host = addCard("Grizzly Bears", ai);
        final Card effect = new Card(game.nextCardId(), null, game);
        effect.setGamePieceType(GamePieceType.EFFECT);
        effect.setOwner(ai);
        effect.setName("Test Effect");
        effect.setEffectSource(host);
        effect.setSVar("EffectDuration", "UntilHostLeavesPlayOrEOT");
        ai.getZone(ZoneType.Command).add(effect);

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final Player copyAi = copy.getPlayers().get(1);
        AssertJUnit.assertEquals(1, copyAi.getCardsIn(ZoneType.Command).size());
        copy.getAction().exile(copier.find(host), null, null);
        AssertJUnit.assertEquals("the effect goes with its host", 0, copyAi.getCardsIn(ZoneType.Command).size());
    }

    // the first spell ability of a creature is casting it: the ability to activate is the one with a cost
    private static SpellAbility activatedAbility(final Card card) {
        for (final SpellAbility sa : card.getAllSpellAbilities()) {
            if (sa.isActivatedAbility() && !sa.isManaAbility()) {
                return sa;
            }
        }
        throw new AssertionError("no activated ability on " + card);
    }

    private static SpellAbility manaAbilityOf(final Card card) {
        for (final SpellAbility sa : card.getManaAbilities()) {
            return sa;
        }
        throw new AssertionError("no mana ability on " + card);
    }

    @Test
    public void floatingManaOfASacrificedTreasureSurvivesTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card treasure = addToken("c_a_treasure_sac", ai);
        final SpellAbility mana = manaAbilityOf(treasure);
        mana.setActivatingPlayer(ai);
        AssertJUnit.assertTrue(ComputerUtil.playNoStack(ai, mana, game, true));
        AssertJUnit.assertEquals("the Treasure is gone", 0, ai.getCardsIn(ZoneType.Battlefield).size());
        AssertJUnit.assertEquals(1, ai.getManaPool().totalMana());

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final Player copyAi = copy.getPlayers().get(1);
        AssertJUnit.assertEquals("the mana is still there", 1, copyAi.getManaPool().totalMana());
        AssertJUnit.assertFalse("and not left out of the copy", copier.getIssues().contains("unmapped-mana"));
        final Mana origMana = ai.getManaPool().iterator().next();
        final Mana copiedMana = copyAi.getManaPool().iterator().next();
        AssertJUnit.assertEquals("its color", origMana.getColor(), copiedMana.getColor());
        AssertJUnit.assertEquals("it comes from the same card", origMana.getSourceCard().getId(), copiedMana.getSourceCard().getId());
        AssertJUnit.assertSame("a card of the copied game", copy, copiedMana.getSourceCard().getGame());
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());
    }

    @Test
    public void aDamagePreventionShieldEndsWithTheTurnInTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card host = addCard("Grizzly Bears", ai);
        final SpellAbility shield = AbilityFactory.getAbility("DB$ PreventDamage | Defined$ You | Amount$ 3", host);
        shield.setActivatingPlayer(ai);
        AbilityUtils.resolve(shield);
        AssertJUnit.assertEquals("the shield is in the game", 1, ai.getCardsIn(ZoneType.Command).size());
        AssertJUnit.assertEquals(3, ai.getPreventNextDamageTotalShields());

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final Player copyAi = copy.getPlayers().get(1);
        AssertJUnit.assertEquals("and in the copy", 1, copyAi.getCardsIn(ZoneType.Command).size());
        AssertJUnit.assertEquals(3, copyAi.getPreventNextDamageTotalShields());

        copy.getEndOfTurn().executeUntil();
        AssertJUnit.assertEquals("the shield goes with the turn", 0, copyAi.getCardsIn(ZoneType.Command).size());
        AssertJUnit.assertEquals(0, copyAi.getPreventNextDamageTotalShields());
    }

    @Test
    public void manaMadeByAnAbilityKeepsThatAbilityAsTheOneThatTriggersWhenSpent() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card gilanra = addCard("Gilanra, Caller of Wirewood", ai);
        gilanra.setSickness(false);
        final SpellAbility mana = manaAbilityOf(gilanra);
        mana.setActivatingPlayer(ai);
        AssertJUnit.assertTrue(ComputerUtil.playNoStack(ai, mana, game, true));
        AssertJUnit.assertEquals(1, ai.getManaPool().totalMana());
        AssertJUnit.assertSame("the game's mana knows its ability", mana, ai.getManaPool().iterator().next().getManaAbility().getSourceSA());

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final Card copiedGilanra = copier.find(gilanra);
        final Mana copiedMana = copy.getPlayers().get(1).getManaPool().iterator().next();
        AssertJUnit.assertTrue(copiedMana.getManaAbility().getTriggersWhenSpent());
        AssertJUnit.assertSame("the copy's mana knows the ability of the copied card",
                manaAbilityOf(copiedGilanra), copiedMana.getManaAbility().getSourceSA());
        AssertJUnit.assertSame(copiedGilanra, copiedMana.getManaAbility().getSourceCard());
    }

    @Test
    public void manaOfASourceThatIsGoneKeepsTheAbilityThatMadeIt() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card gilanra = addCard("Gilanra, Caller of Wirewood", ai);
        // a token copy of it, so that it ceases to exist when it leaves
        final Card token = new forge.game.card.token.TokenInfo(gilanra).makeOneToken(ai, game.nextCardId());
        new forge.game.card.CardCopyService(gilanra).copyCopiableCharacteristics(token, null, null);
        // a new timestamp, or its abilities might collide with those of the card
        token.setGameTimestamp(game.getNextTimestamp());
        ai.getZone(ZoneType.Battlefield).add(token);
        // after it came to the battlefield, which makes it summoning sick
        token.setSickness(false);
        final SpellAbility mana = manaAbilityOf(token);
        mana.setActivatingPlayer(ai);
        AssertJUnit.assertTrue(ComputerUtil.playNoStack(ai, mana, game, true));
        game.getAction().exile(token, null, null);
        AssertJUnit.assertNull("the token is gone", game.findById(token.getId()));
        AssertJUnit.assertEquals(1, ai.getManaPool().totalMana());

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final Mana copiedMana = copy.getPlayers().get(1).getManaPool().iterator().next();
        AssertJUnit.assertFalse(copier.getIssues().contains("unmapped-mana"));
        AssertJUnit.assertTrue(copiedMana.getManaAbility().getTriggersWhenSpent());
        final SpellAbility copiedSA = copiedMana.getManaAbility().getSourceSA();
        AssertJUnit.assertNotNull("the ability that made the mana is still known", copiedSA);
        AssertJUnit.assertSame("and it belongs to the copied source", copiedMana.getManaAbility().getSourceCard(), copiedSA.getHostCard());
        AssertJUnit.assertEquals(copiedMana.getManaAbility().getTriggerWhenSpentScript(),
                ai.getManaPool().iterator().next().getManaAbility().getTriggerWhenSpentScript());
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());
    }

    @Test
    public void aCreatureTakenUntilEndOfTurnGoesBackInTheCopy() {
        final Game game = initAndCreateGame();
        final Player human = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card bears = addCard("Grizzly Bears", human);
        final Card host = addCard("Grizzly Bears", ai);
        final SpellAbility steal = AbilityFactory.getAbility(
                "DB$ GainControl | AllValid$ Creature.OppCtrl | NewController$ You | LoseControl$ EOT", host);
        steal.setActivatingPlayer(ai);
        AbilityUtils.resolve(steal);
        // the ability made up for this test is not one of the card's: its run is not what is looked at here
        host.getAbilityResolvedThisTurn().clear();
        host.getAbilityActivatedThisTurn().clear();
        host.getAbilityActivatedThisGame().clear();
        AssertJUnit.assertSame("taken in the game", ai, bears.getController());

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final Card copiedBears = copier.find(bears);
        AssertJUnit.assertSame("and in the copy", copy.getPlayers().get(1), copiedBears.getController());
        AssertJUnit.assertFalse(copier.getIssues().contains("unsupported-temp-controller"));
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());

        AssertJUnit.assertEquals("the copy has the marker while it is taken", "6", copiedBears.getSVar("SacMe"));
        game.getEndOfTurn().executeUntil();
        copy.getEndOfTurn().executeUntil();
        AssertJUnit.assertFalse("the marker for the sacrifice choice goes with the control", copiedBears.hasSVar("SacMe"));
        AssertJUnit.assertSame("back in the game", human, bears.getController());
        AssertJUnit.assertSame("and in the copy", copy.getPlayers().get(0), copiedBears.getController());
    }

    // a creature taken "until" every one of the ways in lose: the source leaves play, and the game and its copy give it back
    private void controlEndsWhenTheSourceLeavesPlay(final String lose) {
        final Game game = initAndCreateGame();
        final Player human = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card bears = addCard("Grizzly Bears", human);
        final Card host = addCard("Hill Giant", ai);
        final SpellAbility steal = AbilityFactory.getAbility(
                "DB$ GainControl | Defined$ Targeted | ValidTgts$ Creature.OppCtrl | NewController$ You | LoseControl$ " + lose, host);
        steal.setActivatingPlayer(ai);
        steal.getTargets().add(bears);
        AbilityUtils.resolve(steal);
        host.getAbilityResolvedThisTurn().clear();
        host.getAbilityActivatedThisTurn().clear();
        host.getAbilityActivatedThisGame().clear();
        AssertJUnit.assertSame("taken in the game", ai, bears.getController());

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final Card copiedBears = copier.find(bears);
        AssertJUnit.assertSame("and in the copy", copy.getPlayers().get(1), copiedBears.getController());
        AssertJUnit.assertFalse(copier.getIssues().contains("unsupported-temp-controller"));

        // the source goes before the turn ends
        game.getAction().exile(host, null, null);
        copy.getAction().exile(copier.find(host), null, null);
        AssertJUnit.assertSame("back in the game", human, bears.getController());
        AssertJUnit.assertSame("and in the copy", copy.getPlayers().get(0), copier.find(bears).getController());
    }

    @Test
    public void aCreatureTakenUntilTheSourceLeavesPlayOrTheEndOfTurnGoesBackWhenTheSourceLeavesInTheCopy() {
        controlEndsWhenTheSourceLeavesPlay("LeavesPlay,EOT");
    }

    @Test
    public void aCreatureTakenUntilTheSourceLeavesPlayOrTheEndOfCombatGoesBackWhenTheSourceLeavesInTheCopy() {
        controlEndsWhenTheSourceLeavesPlay("LeavesPlay,EndOfCombat");
    }

    @Test
    public void aCreatureTakenUntilTheSourceLeavesPlayOrTheEndOfTurnGoesBackAtTheEndOfTurnInTheCopy() {
        final Game game = initAndCreateGame();
        final Player human = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card bears = addCard("Grizzly Bears", human);
        final Card host = addCard("Hill Giant", ai);
        final SpellAbility steal = AbilityFactory.getAbility(
                "DB$ GainControl | Defined$ Targeted | ValidTgts$ Creature.OppCtrl | NewController$ You | LoseControl$ LeavesPlay,EOT", host);
        steal.setActivatingPlayer(ai);
        steal.getTargets().add(bears);
        AbilityUtils.resolve(steal);

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertFalse(copier.getIssues().contains("unsupported-temp-controller"));
        game.getEndOfTurn().executeUntil();
        copy.getEndOfTurn().executeUntil();
        AssertJUnit.assertSame("back in the game", human, bears.getController());
        AssertJUnit.assertSame("and in the copy", copy.getPlayers().get(0), copier.find(bears).getController());
    }

    @Test
    public void aCreatureThatTookTheStatsOfAnImprintedCardKeepsThemInTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card duplicant = addCard("Duplicant", ai);
        final Card giant = addCardToZone("Hill Giant", ai, ZoneType.Exile);
        duplicant.addImprintedCard(giant);
        game.getAction().checkStaticAbilities();
        AssertJUnit.assertEquals("setup: it has the giant's power", 3, duplicant.getNetPower());
        AssertJUnit.assertTrue("setup: and its types", duplicant.getType().hasSubtype("Giant"));

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final Card copied = copier.find(duplicant);
        AssertJUnit.assertEquals("the copy has the imprinted card", 1, copied.getImprintedCards().size());
        AssertJUnit.assertEquals("and so the power", 3, copied.getNetPower());
        AssertJUnit.assertEquals("and the toughness", 3, copied.getNetToughness());
        AssertJUnit.assertTrue("and the types", copied.getType().hasSubtype("Giant"));
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());
    }

    @Test
    public void aDashedCreatureStillHasHasteInTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        addCard("Mountain", ai);
        addCard("Mountain", ai);
        final Card ragavan = addCardToZone("Ragavan, Nimble Pilferer", ai, ZoneType.Hand);
        game.getPhaseHandler().devModeSet(forge.game.phase.PhaseType.MAIN1, ai, false);
        SpellAbility dash = null;
        for (final SpellAbility sa : ragavan.getAllPossibleAbilities(ai, true)) {
            if (sa.isDash()) {
                dash = sa;
            }
        }
        AssertJUnit.assertNotNull("setup: the dash cast is offered", dash);
        dash.setActivatingPlayer(ai);
        AssertJUnit.assertTrue(ComputerUtil.playStack(dash, ai, game));
        forge.ai.simulation.GameSimulator.resolveStack(game, game.getPlayers().get(0));
        Card dashed = null;
        for (final Card c : game.getCardsIn(ZoneType.Battlefield)) {
            if ("Ragavan, Nimble Pilferer".equals(c.getName())) {
                dashed = c;
            }
        }
        AssertJUnit.assertNotNull("setup: it is on the battlefield", dashed);
        AssertJUnit.assertTrue("setup: dashed, it has haste", dashed.hasKeyword("Haste"));

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final Card copied = copier.find(dashed);
        AssertJUnit.assertTrue("and so has the copy", copied.hasKeyword("Haste"));
        AssertJUnit.assertTrue("it was cast in the copy as well", copied.wasCast());
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());
    }

    @Test
    public void theCardsThatConvokedAreTheCopysOwnAndTheOriginalKeepsItsOwn() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card bears = addCard("Grizzly Bears", ai);
        final Card wurm = addCard("Siege Wurm", ai);
        final SpellAbility cast = wurm.getFirstSpellAbility().copy(wurm, ai, true);
        cast.addTappedForConvoke(bears);
        wurm.setCastSA(cast);

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final Card copiedWurm = copier.find(wurm);
        final Card copiedBears = copier.find(bears);
        final SpellAbility copiedCast = copiedWurm.getCastSA();
        AssertJUnit.assertEquals("the copy has the creature that convoked", 1, copiedCast.getTappedForConvoke().size());
        AssertJUnit.assertSame("and it is the copy's creature", copiedBears, copiedCast.getTappedForConvoke().get(0));
        copiedCast.clearTappedForConvoke();
        AssertJUnit.assertEquals("emptying the copy's list leaves the original's", 1, cast.getTappedForConvoke().size());
        copiedCast.addTappedForConvoke(copiedBears);
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());
    }

    @Test
    public void theCreatureSacrificedToEmergeIsTheCopysOwn() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card fiend = addCard("Elder Deep-Fiend", ai);
        final Card fodder = addCardToZone("Grizzly Bears", ai, ZoneType.Graveyard);
        final SpellAbility cast = fiend.getFirstSpellAbility().copy(fiend, ai, true);
        cast.setAlternativeCost(forge.game.spellability.AlternativeCost.Emerge);
        cast.setSacrificedAsEmerge(fodder);
        fiend.setCastSA(cast);

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final SpellAbility copiedCast = copier.find(fiend).getCastSA();
        AssertJUnit.assertTrue("it was emerged in the copy", copiedCast.isEmerge());
        AssertJUnit.assertSame("with the copy's creature", copier.find(fodder), copiedCast.getSacrificedAsEmerge());
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());
    }

    @Test
    public void aSacrificedTokenIsStillWhatEmergedAndPaidInTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card fiend = addCard("Elder Deep-Fiend", ai);
        // two tokens, as the game has it: a creature sacrificed to emerge and a Treasure sacrificed for the mana
        final Card soldier = addToken("w_1_1_soldier", ai);
        final Card treasure = addToken("c_a_treasure_sac", ai);
        final SpellAbility cast = fiend.getFirstSpellAbility().copy(fiend, ai, true);
        cast.setAlternativeCost(forge.game.spellability.AlternativeCost.Emerge);
        cast.setSacrificedAsEmerge(soldier);
        cast.getPayingMana().add(new forge.game.mana.Mana(forge.card.MagicColor.GREEN, treasure,
                treasure.getManaAbilities().get(0).getManaPart(), ai));
        fiend.setCastSA(cast);
        game.getAction().moveToGraveyard(soldier, null);
        game.getAction().moveToGraveyard(treasure, null);
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertNull("setup: the creature token is gone from the game", game.findById(soldier.getId()));
        AssertJUnit.assertNull("setup: the Treasure is gone from the game", game.findById(treasure.getId()));

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final SpellAbility copiedCast = copier.find(fiend).getCastSA();
        AssertJUnit.assertNotNull("the copy still knows what was sacrificed", copiedCast.getSacrificedAsEmerge());
        AssertJUnit.assertEquals("the creature token", soldier.getName(), copiedCast.getSacrificedAsEmerge().getName());
        AssertJUnit.assertEquals("with its stats", 1, copiedCast.getSacrificedAsEmerge().getNetToughness());
        AssertJUnit.assertEquals("one mana was spent", 1, copiedCast.getPayingMana().size());
        AssertJUnit.assertEquals("from the Treasure", "Treasure Token", copiedCast.getPayingMana().get(0).getSourceCard().getName());
        AssertJUnit.assertSame("by the copy's player", copy.getPlayers().get(1), copiedCast.getPayingMana().get(0).getPlayer());
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());
    }

    @Test
    public void snowManaAndManaAnotherPlayerSpentArePaidByTheCopysCards() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Player opp = game.getPlayers().get(0);
        final Card forest = addCard("Snow-Covered Forest", ai);
        final Card bears = addCard("Grizzly Bears", ai);
        final SpellAbility cast = bears.getFirstSpellAbility().copy(bears, ai, true);
        cast.getPayingMana().add(new forge.game.mana.Mana(forge.card.MagicColor.GREEN, forest,
                forest.getManaAbilities().get(0).getManaPart(), opp));
        bears.setCastSA(cast);

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final SpellAbility copiedCast = copier.find(bears).getCastSA();
        AssertJUnit.assertEquals("one mana was spent", 1, copiedCast.getPayingMana().size());
        final forge.game.mana.Mana spent = copiedCast.getPayingMana().get(0);
        AssertJUnit.assertTrue("snow mana", spent.isSnow());
        AssertJUnit.assertSame("spent by the other player, in the copy", copy.getPlayers().get(0), spent.getPlayer());
        AssertJUnit.assertEquals("made by the copy's Forest", copier.find(forest).getId(), spent.getSourceCard().getId());
        AssertJUnit.assertNotSame("not the original's mana ability", cast.getPayingMana().get(0).getManaAbility(), spent.getManaAbility());
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());
    }

    @Test
    public void aCharmOnTheStackKeepsItsChosenModesAndTargetsInTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card bears = addCard("Grizzly Bears", ai);
        final Card charm = addCardToZone("Boros Charm", ai, ZoneType.Hand);
        final SpellAbility sa = charm.getFirstSpellAbility();
        sa.setActivatingPlayer(ai);
        // the modes the game would chain behind the charm once they were chosen: indestructible for all, double strike for one
        final List<forge.game.spellability.AbilitySub> choices = sa.getAdditionalAbilityList("Choices");
        final List<forge.game.spellability.AbilitySub> chosen = new java.util.ArrayList<>();
        chosen.add(choices.get(1));
        chosen.add(choices.get(2));
        forge.game.ability.effects.CharmEffect.chainAbilities(sa, chosen);
        sa.getSubAbility().getSubAbility().getTargets().add(bears);
        final Card onStack = game.getAction().moveToStack(charm, sa);
        sa.setHostCard(onStack);
        game.getStack().add(sa);

        final GameCopier copier = new GameCopier(game).withStack(true);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertEquals("the copy has the spell", 1, copy.getStack().size());
        final SpellAbility copied = copy.getStack().peekAbility();
        AssertJUnit.assertNotNull("with its first mode", copied.getSubAbility());
        AssertJUnit.assertNotNull("and its second", copied.getSubAbility().getSubAbility());
        AssertJUnit.assertNull("and no more", copied.getSubAbility().getSubAbility().getSubAbility());
        AssertJUnit.assertSame("the second mode targets the copy's creature", copier.find(bears),
                copied.getSubAbility().getSubAbility().getTargets().getFirstTargetedCard());
        AssertJUnit.assertTrue("the spell is the copy's, with no failure: " + copier.getIssues(),
                !copier.getIssues().contains("failed-stack-spell"));
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());
    }

    @Test
    public void anEquipActivatedAtAReducedCostIsOnTheStackInTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card bears = addCard("Grizzly Bears", ai);
        final Card sword = addCard("Sword of Feast and Famine", ai);
        SpellAbility equip = null;
        for (final SpellAbility sa : sword.getSpellAbilities()) {
            if (sa.getApi() == forge.game.ability.ApiType.Attach) {
                equip = sa;
            }
        }
        AssertJUnit.assertNotNull("setup: the Sword has its equip ability", equip);
        // as the game activates it when a cost reduction applies: the ability is the card's, its cost is {0}
        final SpellAbility activated = equip.copy(sword, ai, false);
        activated.setPayCosts(new forge.game.cost.Cost("0", true));
        activated.setDescription("Equip {0} ");
        activated.getTargets().add(bears);
        game.getStack().add(activated);
        AssertJUnit.assertTrue("setup: its description follows the cost", !equip.getDescription().equals(activated.getDescription()));

        final GameCopier copier = new GameCopier(game).withStack(true);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertEquals("the copy has the activation", 1, copy.getStack().size());
        AssertJUnit.assertSame("aimed at the copy's creature", copier.find(bears),
                copy.getStack().peekAbility().getTargets().getFirstTargetedCard());
        AssertJUnit.assertTrue("and no failure: " + copier.getIssues(), !copier.getIssues().contains("unsupported-stack-ability"));
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());
    }

    @Test
    public void aSpellPaidWithWhenSpentManaDoesNotSetUpAnotherTriggerInTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card orb = addCard("Jade Orb of Dragonkind", ai);
        final Card spell = addCardToZone("Divination", ai, ZoneType.Hand);
        final SpellAbility sa = spell.getFirstSpellAbility();
        sa.setActivatingPlayer(ai);
        sa.getPayingMana().add(new forge.game.mana.Mana(forge.card.MagicColor.GREEN, orb, orb.getManaAbilities().get(0).getManaPart(), ai));
        orb.getManaAbilities().get(0).setActivatingPlayer(ai);
        final Card onStack = game.getAction().moveToStack(spell, sa);
        sa.setHostCard(onStack);
        // adding the spell applies what its mana does, as when it was cast: the trigger that waits for a Dragon spell
        game.getStack().add(sa);
        AssertJUnit.assertEquals("setup: the game has the one trigger", 1, game.getTriggerHandler().getPendingDelayedTriggers().size());

        final GameCopier copier = new GameCopier(game).withStack(true);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertEquals("the copy has the same one, not two", 1, copy.getTriggerHandler().getPendingDelayedTriggers().size());
        final forge.game.trigger.Trigger trigger = copy.getTriggerHandler().getPendingDelayedTriggers().get(0);
        AssertJUnit.assertSame("set up by the copy's player", copy.getPlayers().get(1), trigger.getSpawningAbility().getActivatingPlayer());
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue("the copy differs:\n" + describe(differences), differences.isEmpty());
    }

    @Test
    public void aSkipPhaseEffectEndsWithTheTurnInTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card host = addCard("Grizzly Bears", ai);
        final SpellAbility skip = AbilityFactory.getAbility(
                "DB$ SkipPhase | Defined$ You | Phase$ Combat | Duration$ EndOfTurn", host);
        skip.setActivatingPlayer(ai);
        AbilityUtils.resolve(skip);
        AssertJUnit.assertEquals("the effect is in the game", 1, ai.getCardsIn(ZoneType.Command).size());

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final Player copyAi = copy.getPlayers().get(1);
        AssertJUnit.assertEquals("and in the copy", 1, copyAi.getCardsIn(ZoneType.Command).size());
        AssertJUnit.assertFalse(copier.getIssues().contains("unsupported-effect-duration"));

        copy.getEndOfTurn().executeUntil();
        AssertJUnit.assertEquals("it ends with the turn", 0, copyAi.getCardsIn(ZoneType.Command).size());
    }

    @Test
    public void anAmassEffectEndsWhenItsCreatureLeavesPlayInTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card host = addCard("Grizzly Bears", ai);
        // an Army that is not a Zombie, then Amass Zombies: it becomes one by an effect
        final SpellAbility orc = AbilityFactory.getAbility("DB$ Amass | Type$ Orc | Num$ 1", host);
        orc.setActivatingPlayer(ai);
        AbilityUtils.resolve(orc);
        final SpellAbility zombie = AbilityFactory.getAbility("DB$ Amass | Type$ Zombie | Num$ 1", host);
        zombie.setActivatingPlayer(ai);
        AbilityUtils.resolve(zombie);
        Card army = null;
        for (final Card c : ai.getCardsIn(ZoneType.Battlefield)) {
            if (c.getType().hasCreatureType("Army")) {
                army = c;
            }
        }
        AssertJUnit.assertNotNull(army);
        AssertJUnit.assertTrue("it became a Zombie", army.getType().hasCreatureType("Zombie"));
        AssertJUnit.assertEquals("by an effect", 1, ai.getCardsIn(ZoneType.Command).size());

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final Player copyAi = copy.getPlayers().get(1);
        final Card copiedArmy = copier.find(army);
        AssertJUnit.assertEquals("the effect is in the copy", 1, copyAi.getCardsIn(ZoneType.Command).size());
        AssertJUnit.assertFalse(copier.getIssues().contains("unsupported-effect-duration"));

        game.getAction().exile(army, null, null);
        copy.getAction().exile(copiedArmy, null, null);
        AssertJUnit.assertEquals("gone with the creature in the game", 0, ai.getCardsIn(ZoneType.Command).size());
        AssertJUnit.assertEquals("and in the copy", 0, copyAi.getCardsIn(ZoneType.Command).size());
    }

    @Test
    public void aReconfigureEffectEndsWhenTheEquipmentLetsGoInTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card blades = addCard("Lizard Blades", ai);
        final Card bears = addCard("Grizzly Bears", ai);
        final SpellAbility attach = AbilityFactory.getAbility("DB$ Pump | Defined$ Self", blades);
        attach.setActivatingPlayer(ai);
        blades.attachToEntity(bears, attach);
        game.getAction().checkStaticAbilities();
        AssertJUnit.assertFalse("attached, it is not a creature", blades.isCreature());
        AssertJUnit.assertEquals("by an effect", 1, ai.getCardsIn(ZoneType.Command).size());

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final Card copiedBlades = copier.find(blades);
        final Card copiedBears = copier.find(bears);
        AssertJUnit.assertFalse(copiedBlades.isCreature());
        AssertJUnit.assertFalse(copier.getIssues().contains("unsupported-effect-duration"));

        blades.unattachFromEntity(bears);
        copiedBlades.unattachFromEntity(copiedBears);
        game.getAction().checkStaticAbilities();
        copy.getAction().checkStaticAbilities();
        AssertJUnit.assertTrue("a creature again in the game", blades.isCreature());
        AssertJUnit.assertTrue("and in the copy", copiedBlades.isCreature());
        AssertJUnit.assertEquals(0, copy.getPlayers().get(1).getCardsIn(ZoneType.Command).size());
    }

    @Test
    public void aDifferenceInACardSVarIsFound() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card bears = addCard("Grizzly Bears", ai);
        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertTrue("none to begin with", CopyEquivalence.diff(game, copy, copier).isEmpty());
        copier.find(bears).setSVar("SacMe", "6");
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertFalse("the SVar is noticed", differences.isEmpty());
        AssertJUnit.assertTrue(describe(differences), describe(differences).contains("svars"));
    }

    @Test
    public void aDifferenceInAChangedCardSVarIsFound() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card bears = addCard("Grizzly Bears", ai);
        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertTrue("none to begin with", CopyEquivalence.diff(game, copy, copier).isEmpty());
        // the way a control change sets it: over the card's own, with a timestamp
        final java.util.Map<String, String> changed = new java.util.HashMap<>();
        changed.put("SacMe", "6");
        copier.find(bears).addChangedSVars(changed, game.getNextTimestamp(), 0);
        AssertJUnit.assertEquals("6", copier.find(bears).getSVar("SacMe"));
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertFalse("the changed SVar is noticed", differences.isEmpty());
        AssertJUnit.assertTrue(describe(differences), describe(differences).contains("svars"));
    }

    @Test
    public void anEffectUntilItsControllersNextTurnEndsThenInTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card host = addCard("Grizzly Bears", ai);
        final SpellAbility effect = AbilityFactory.getAbility("DB$ Effect | Name$ Test Effect | Duration$ UntilYourNextTurn", host);
        effect.setActivatingPlayer(ai);
        AbilityUtils.resolve(effect);
        AssertJUnit.assertEquals("the effect is in the game", 1, ai.getCardsIn(ZoneType.Command).size());

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        final Player copyAi = copy.getPlayers().get(1);
        AssertJUnit.assertEquals("and in the copy", 1, copyAi.getCardsIn(ZoneType.Command).size());
        AssertJUnit.assertFalse(copier.getIssues().contains("unsupported-effect-duration"));

        copy.getCleanup().executeUntil(copy.getPlayers().get(0));
        AssertJUnit.assertEquals("not at the end of the other player's turn", 1, copyAi.getCardsIn(ZoneType.Command).size());
        copy.getCleanup().executeUntil(copyAi);
        AssertJUnit.assertEquals("its controller's turn ends it", 0, copyAi.getCardsIn(ZoneType.Command).size());
    }

    @Test
    public void aCloneThatLeftTheBattlefieldIsRememberedAsWhatItCopiedInTheCopy() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card bears = addCard("Grizzly Bears", ai);
        final Card clone = addCard("Clone", ai);
        clone.addRemembered(bears);
        final SpellAbility copyEffect = AbilityFactory.getAbility("DB$ Clone | Defined$ Remembered", clone);
        copyEffect.setActivatingPlayer(ai);
        AbilityUtils.resolve(copyEffect);
        AssertJUnit.assertEquals("it is a copy of the bears", "Grizzly Bears", clone.getName());
        game.getAction().destroy(clone, null, false, null);
        AssertJUnit.assertEquals("it left as the bears", "Grizzly Bears", game.getLeftBattlefieldThisTurn().get(0).getName());

        final GameCopier copier = new GameCopier(game);
        final Game copy = copier.makeCopy();
        AssertJUnit.assertEquals("and the copy remembers that", "Grizzly Bears", copy.getLeftBattlefieldThisTurn().get(0).getName());
        final List<String> differences = CopyEquivalence.diff(game, copy, copier);
        AssertJUnit.assertTrue(describe(differences), differences.isEmpty());
    }
}
