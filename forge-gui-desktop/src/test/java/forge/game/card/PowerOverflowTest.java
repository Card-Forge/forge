package forge.game.card;

import com.google.common.eventbus.Subscribe;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.card.CardStateName;
import forge.game.Game;
import forge.game.GameEntityCounterTable;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.event.GameEventCardStatsChanged;
import forge.game.event.GameEventPlayerLivesChanged;
import forge.game.GameEntity;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerDamageDoneOnce;
import forge.game.trigger.TriggerHandler;
import forge.game.trigger.TriggerType;
import forge.util.SaturatingMath;

import java.util.*;

/**
 * Power, toughness, damage, life and counters never wrap around: from 100,000,000 on a value is "infinite" and is
 * stored as 200,000,000 (or -200,000,000), while intermediate sums stay exact until they are stored.
 * Doubling 260 power 120 times (Exponential Growth with X=120) used to leave the creature at 0 power.
 */
public class PowerOverflowTest extends AITest {

    /** More than Integer.MAX_VALUE / 2, so 2 * count overflows int. */
    private static final int HUGE = 1_500_000_000;
    /** What a value of 100,000,000 or more is stored as. */
    private static final int INF = SaturatingMath.INFINITY;

    private Card bearsFor(Game game) {
        Player p = game.getPlayers().get(0);
        return addCard("Grizzly Bears", p);
    }

    private void pump(Card c, String mode, int times) {
        SpellAbility sa = AbilityFactory.getAbility("DB$ Pump | Defined$ Self | NumAtt$ " + mode + " | NumDef$ " + mode, c);
        sa.setActivatingPlayer(c.getController());
        for (int i = 0; i < times; i++) {
            AbilityUtils.resolve(sa);
        }
    }

    // ===================================================================================== counter bonuses

    @Test
    public void largePositiveCounterBonusSaturates() {
        Game game = initAndCreateGame();
        Card bears = bearsFor(game);
        bears.setCounters(CounterEnumType.P2P2, HUGE);

        AssertJUnit.assertEquals(INF, bears.getPowerBonusFromCounters());
        AssertJUnit.assertEquals(INF, bears.getToughnessBonusFromCounters());
        AssertJUnit.assertEquals(INF, bears.getNetPower());
        AssertJUnit.assertEquals(INF, bears.getNetToughness());
    }

    @Test
    public void largeNegativeCounterBonusSaturates() {
        Game game = initAndCreateGame();
        Card bears = bearsFor(game);
        bears.setCounters(CounterEnumType.M2M2, HUGE);

        AssertJUnit.assertEquals(-INF, bears.getPowerBonusFromCounters());
        AssertJUnit.assertEquals(-INF, bears.getToughnessBonusFromCounters());
        AssertJUnit.assertEquals(-INF, bears.getNetPower());
        AssertJUnit.assertEquals(-INF, bears.getNetToughness());
    }

    @Test
    public void hugeOpposingCountersCancelWithoutClampingEachTerm() {
        Game game = initAndCreateGame();
        Card bears = bearsFor(game);
        bears.setCounters(CounterEnumType.P2P2, HUGE);
        bears.setCounters(CounterEnumType.M2M2, HUGE);

        // +3e9 and -3e9 must cancel exactly; clamping each term first would not give 0
        AssertJUnit.assertEquals(0, bears.getPowerBonusFromCounters());
        AssertJUnit.assertEquals(0, bears.getToughnessBonusFromCounters());
        AssertJUnit.assertEquals(2, bears.getNetPower());
        AssertJUnit.assertEquals(2, bears.getNetToughness());
    }

    // ===================================================================================== doubling / tripling

    @Test
    public void doublingStillDoublesExactlyBelowTheLimit() {
        Game game = initAndCreateGame();
        Card bears = bearsFor(game);
        bears.setCounters(CounterEnumType.P1P1, 258); // 260/260

        pump(bears, "Double", 1);
        AssertJUnit.assertEquals(520, bears.getNetPower());
        AssertJUnit.assertEquals(520, bears.getNetToughness());
    }

    @Test
    public void repeatedDoublingSaturatesInsteadOfWrappingToZero() {
        Game game = initAndCreateGame();
        Card bears = bearsFor(game);
        bears.setCounters(CounterEnumType.P1P1, 258); // 260/260, as in the original report

        pump(bears, "Double", 120);
        AssertJUnit.assertEquals(INF, bears.getNetPower());
        AssertJUnit.assertEquals(INF, bears.getNetToughness());
    }

    @Test
    public void repeatedTriplingSaturates() {
        Game game = initAndCreateGame();
        Card bears = bearsFor(game);

        pump(bears, "Triple", 1);
        AssertJUnit.assertEquals(6, bears.getNetPower());

        pump(bears, "Triple", 40);
        AssertJUnit.assertEquals(INF, bears.getNetPower());
        AssertJUnit.assertEquals(INF, bears.getNetToughness());
    }

    @Test
    public void repeatedDoublingOfNegativePowerSaturatesAtMinimum() {
        Game game = initAndCreateGame();
        Card bears = bearsFor(game);
        bears.setCounters(CounterEnumType.M1M0, 7); // -5/2

        pump(bears, "Double", 1);
        AssertJUnit.assertEquals(-10, bears.getNetPower());

        pump(bears, "Double", 60);
        AssertJUnit.assertEquals(-INF, bears.getNetPower());
    }

    // ===================================================================================== CombatDamageNegatePower

    @Test
    public void negatedPowerAssignsPositiveDamage() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card loot = addCard("Loot, the Anomaly", p); // -2/4
        game.getAction().checkStaticAbilities();

        AssertJUnit.assertEquals(-2, loot.getNetPower());
        AssertJUnit.assertEquals(2, loot.getNetCombatDamage());
    }

    @Test
    public void negatedMinimumPowerAssignsMaximumDamage() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card zimone = addCard("Zimone the Calculating", p); // -1/4
        zimone.setCounters(CounterEnumType.M2M2, HUGE);
        game.getAction().checkStaticAbilities();

        AssertJUnit.assertEquals(-INF, zimone.getNetPower());
        // negating -INF gives +INF
        AssertJUnit.assertEquals(INF, zimone.getNetCombatDamage());
    }

    @Test
    public void negatedDoubledNegativePowerAssignsMaximumDamage() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card loot = addCard("Loot, the Anomaly", p); // -2/4
        game.getAction().checkStaticAbilities();

        pump(loot, "Double", 60);
        AssertJUnit.assertEquals(-INF, loot.getNetPower());
        AssertJUnit.assertEquals(INF, loot.getNetCombatDamage());
    }

    // ===================================================================================== stats-changed event

    public static final class StatsChangedCounter {
        int events;

        @Subscribe
        public void onStatsChanged(final GameEventCardStatsChanged e) {
            events++;
        }
    }

    /** 2/2 with +3e9/+3e9 from counters (normalized getter: INF) offset by -3e9/-3e9 from boosts: net 2/2. */
    private Card offsetHugeCounters(Game game) {
        Card bears = bearsFor(game);
        bears.setCounters(CounterEnumType.P2P2, HUGE);
        bears.addPTBoost(-HUGE, -HUGE, game.getNextTimestamp(), 0);
        bears.addPTBoost(-HUGE, -HUGE, game.getNextTimestamp(), 0);
        AssertJUnit.assertEquals(INF, bears.getPowerBonusFromCounters());
        AssertJUnit.assertEquals(2, bears.getNetPower());
        return bears;
    }

    @Test
    public void addingCounterBeyondIntRangeStillFiresStatsChanged() {
        Game game = initAndCreateGame();
        Card bears = offsetHugeCounters(game);
        StatsChangedCounter listener = new StatsChangedCounter();
        game.subscribeToEvents(listener);

        bears.addCounterInternal(CounterEnumType.M1M1, 1, bears.getController(), true, null, AbilityKey.newMap());

        AssertJUnit.assertEquals(1, bears.getNetPower());
        AssertJUnit.assertEquals(1, bears.getNetToughness());
        AssertJUnit.assertEquals(1, listener.events);
    }

    @Test
    public void removingCounterBeyondIntRangeStillFiresStatsChanged() {
        Game game = initAndCreateGame();
        Card bears = offsetHugeCounters(game);
        StatsChangedCounter listener = new StatsChangedCounter();
        game.subscribeToEvents(listener);

        bears.subtractCounter(CounterEnumType.P2P2, 1, bears.getController());

        AssertJUnit.assertEquals(0, bears.getNetPower());
        AssertJUnit.assertEquals(0, bears.getNetToughness());
        AssertJUnit.assertEquals(1, listener.events);
    }

    // ===================================================================================== toughness without temp boosts (AI)

    @Test
    public void toughnessWithoutTempBoostIsExactWhenBoostIsOutsideIntRange() {
        Game game = initAndCreateGame();
        Card bears = bearsFor(game);
        // +3e9 toughness until end of turn, split over two boosts since each one is an int
        bears.addPTBoost(0, 1_500_000_000, game.getNextTimestamp(), 0);
        bears.addPTBoost(0, 1_500_000_000, game.getNextTimestamp(), 0);

        AssertJUnit.assertEquals(INF, bears.getNetToughness());
        AssertJUnit.assertEquals(INF, bears.getTempToughnessBoost());
        // the old AI formula: MAX - MAX = 0, which made a safe -1 toughness look lethal
        AssertJUnit.assertEquals(0, bears.getNetToughness() - bears.getTempToughnessBoost());
        AssertJUnit.assertEquals(2L, bears.getNetToughnessWithoutTempBoost());
    }

    @Test
    public void toughnessWithoutTempBoostKeepsHugeCounterBonus() {
        Game game = initAndCreateGame();
        Card bears = bearsFor(game);
        bears.setCounters(CounterEnumType.P2P2, HUGE);
        bears.addPTBoost(0, -2_000_000_000, game.getNextTimestamp(), 0);

        // 2 + 3e9 from counters, exact and not clamped
        AssertJUnit.assertEquals(3_000_000_002L, bears.getNetToughnessWithoutTempBoost());
    }

    // ===================================================================================== downstream arithmetic on saturated P/T

    private static int math(int num, String op) {
        return AbilityUtils.doXMath(num, op, null, null);
    }

    @Test
    public void xMathSaturatesInsteadOfWrapping() {
        // the saturated getter hands out MAX/MIN; script math on top of it must not wrap
        AssertJUnit.assertEquals(INF, math(Integer.MAX_VALUE, "Twice"));
        AssertJUnit.assertEquals(-INF, math(Integer.MIN_VALUE, "Twice"));
        AssertJUnit.assertEquals(INF, math(Integer.MAX_VALUE, "Thrice"));
        AssertJUnit.assertEquals(-INF, math(Integer.MIN_VALUE, "Thrice"));
        AssertJUnit.assertEquals(INF, math(Integer.MAX_VALUE, "Plus.1"));
        AssertJUnit.assertEquals(-INF, math(Integer.MIN_VALUE, "Minus.1"));
        AssertJUnit.assertEquals(INF, math(HUGE, "Times.2"));
        AssertJUnit.assertEquals(-INF, math(HUGE, "Times.-2"));
        AssertJUnit.assertEquals(INF, math(Integer.MIN_VALUE, "Negative"));
        AssertJUnit.assertEquals(INF, math(Integer.MIN_VALUE, "Abs"));
        AssertJUnit.assertEquals(INF, math(2, "Pow.40"));
    }

    @Test
    public void xMathStillExactBelowTheLimit() {
        AssertJUnit.assertEquals(14, math(7, "Twice"));
        AssertJUnit.assertEquals(21, math(7, "Thrice"));
        AssertJUnit.assertEquals(10, math(7, "Plus.3"));
        AssertJUnit.assertEquals(4, math(7, "Minus.3"));
        AssertJUnit.assertEquals(-7, math(7, "Negative"));
        AssertJUnit.assertEquals(7, math(-7, "Abs"));
        AssertJUnit.assertEquals(1024, math(2, "Pow.10"));
    }

    @Test
    public void lethalDamageOfMinimumToughnessDoesNotWrapToHugePositive() {
        Game game = initAndCreateGame();
        Card bears = bearsFor(game);
        bears.setCounters(CounterEnumType.M2M2, HUGE);
        AssertJUnit.assertEquals(-INF, bears.getNetToughness());

        bears.setDamage(5);
        // MIN - 5 would wrap to ~2.1e9 in int math, making a dead creature look impossible to kill
        AssertJUnit.assertTrue(bears.getLethalDamage() <= 0);
        AssertJUnit.assertEquals(-INF, bears.getLethalDamage());
    }

    @Test
    public void markedDamageFromSeveralSourcesSaturates() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card victim = bearsFor(game);
        Card a = addCard("Grizzly Bears", p);
        Card b = addCard("Runeclaw Bear", p);

        victim.addAssignedDamage(Integer.MAX_VALUE, a);
        victim.addAssignedDamage(Integer.MAX_VALUE, b);
        AssertJUnit.assertEquals(INF, victim.getTotalAssignedDamage());

        // more from the same source must not wrap the per-source entry either
        victim.addAssignedDamage(5, a);
        AssertJUnit.assertEquals(INF, victim.getTotalAssignedDamage());
    }

    @Test
    public void lifeGainSaturatesInsteadOfGoingNegative() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card src = bearsFor(game);

        p.gainLife(Integer.MAX_VALUE, src, null);
        AssertJUnit.assertEquals(INF, p.getLife());

        // a second huge lifelink hit
        p.gainLife(Integer.MAX_VALUE, src, null);
        AssertJUnit.assertEquals(INF, p.getLife());
        AssertJUnit.assertTrue(p.getLifeGainedThisTurn() > 0);
    }

    @Test
    public void lifeLossSaturatesInsteadOfWrappingPositive() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);

        p.loseLife(Integer.MAX_VALUE, false, false, null);
        p.loseLife(Integer.MAX_VALUE, false, false, null);
        // 20 - MAX - MAX wraps to a positive number in int math, which would revive the player
        AssertJUnit.assertEquals(-INF, p.getLife());
        AssertJUnit.assertTrue(p.getLifeLostThisTurn() > 0);
    }

    @Test
    public void settingLifeAcrossTheWholeIntRangeDoesNotWrapTheDifference() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);

        p.loseLife(Integer.MAX_VALUE, false, false, null);
        p.loseLife(Integer.MAX_VALUE, false, false, null);
        AssertJUnit.assertEquals(-INF, p.getLife());

        // MAX - MIN is 2^32 - 1: it must be treated as a gain (not wrap to -1 and be applied as a loss),
        // and the requested total must be reached exactly (CR 119.5)
        AssertJUnit.assertTrue(p.setLife(Integer.MAX_VALUE, null));
        AssertJUnit.assertEquals(INF, p.getLife());
    }

    @Test
    public void settingLifeDownAcrossTheWholeIntRangeReachesTheRequestedTotal() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);

        p.gainLife(Integer.MAX_VALUE, bearsFor(game), null);
        AssertJUnit.assertEquals(INF, p.getLife());

        AssertJUnit.assertTrue(p.setLife(Integer.MIN_VALUE, null));
        AssertJUnit.assertEquals(-INF, p.getLife());
    }

    @Test
    public void settingLifeWithinIntRangeIsUnchanged() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);

        p.setLife(7, null);
        AssertJUnit.assertEquals(7, p.getLife());
        p.setLife(50, null);
        AssertJUnit.assertEquals(50, p.getLife());
        AssertJUnit.assertFalse(p.setLife(50, null));
    }

    @Test
    public void damageTableSumsSaturateInsteadOfWrappingNegative() {
        Game game = initAndCreateGame();
        Player attackerOwner = game.getPlayers().get(0);
        Player defender = game.getPlayers().get(1);
        Card a = addCard("Grizzly Bears", attackerOwner);
        Card b = addCard("Runeclaw Bear", attackerOwner);

        CardDamageTable dmg = new CardDamageTable();
        dmg.put(a, defender, Integer.MAX_VALUE);
        dmg.put(b, defender, Integer.MAX_VALUE);
        // same source again (e.g. double strike) must saturate its own cell too
        dmg.put(a, defender, 10);

        AssertJUnit.assertEquals(INF, (int) dmg.get(a, defender));
        // a wrapped negative total makes triggers and lifelink skip the damage entirely
        AssertJUnit.assertEquals(INF, dmg.totalAmount());
    }

    @Test
    public void commanderDamageSaturates() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card commander = bearsFor(game);

        p.addCommanderDamage(commander, Integer.MAX_VALUE);
        p.addCommanderDamage(commander, Integer.MAX_VALUE);
        AssertJUnit.assertEquals(INF, p.getCommanderDamage(commander));
    }

    @Test
    public void poisonCountersSaturateAndOnlyReportWhatWasStored() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(1);
        // start two below the limit: adding 5 stores only 2, without looping billions of times
        p.setCounters(CounterEnumType.POISON, INF - 2, p, false);
        GameEntityCounterTable table = new GameEntityCounterTable();

        p.addCounterInternal(CounterEnumType.POISON, 5, p, false, table, AbilityKey.newMap());

        AssertJUnit.assertEquals(INF, p.getPoisonCounters());
        // the table (used for "counters put" triggers) must report the real increase, not the requested 5
        AssertJUnit.assertEquals(2, table.get(Optional.of(p), p).count(CounterEnumType.POISON));

        // already full: nothing is added or reported
        GameEntityCounterTable full = new GameEntityCounterTable();
        p.addCounterInternal(CounterEnumType.POISON, 5, p, false, full, AbilityKey.newMap());
        AssertJUnit.assertEquals(INF, p.getPoisonCounters());
        AssertJUnit.assertTrue(full.isEmpty());
    }

    @Test
    public void counterTableCapsInsteadOfThrowingAtTheIntLimit() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card bears = bearsFor(game);
        GameEntityCounterTable table = new GameEntityCounterTable();

        table.put(p, bears, CounterEnumType.P1P1, Integer.MAX_VALUE);
        // Guava's Multiset.add throws IllegalArgumentException here, which crashed the game after repeated doubling
        table.put(p, bears, CounterEnumType.P1P1, 5);
        table.put(p, bears, CounterEnumType.P1P1, Integer.MAX_VALUE);

        AssertJUnit.assertEquals(INF, table.get(Optional.of(p), bears).count(CounterEnumType.P1P1));
        AssertJUnit.assertEquals(INF, table.totalValues());

        // a second counter type pushes the total past int range: saturate, don't wrap negative
        table.put(p, bears, CounterEnumType.M1M1, 5);
        AssertJUnit.assertEquals(INF, table.totalValues());
    }

    @Test
    public void totalPowerOfSeveralHugeCreaturesDoesNotWrapNegative() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card a = addCard("Grizzly Bears", p);
        Card b = addCard("Runeclaw Bear", p);
        a.setCounters(CounterEnumType.P2P2, HUGE);
        b.setCounters(CounterEnumType.P2P2, HUGE);

        // used by "total power N or less" costs/targets; a wrapped negative sum would satisfy every limit
        AssertJUnit.assertEquals(INF, CardLists.getTotalPower(Arrays.asList(a, b), null));
    }

    @Test
    public void totalPowerOfOpposingExtremesStaysExact() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card big = addCard("Grizzly Bears", p);
        Card small = addCard("Runeclaw Bear", p);
        big.setCounters(CounterEnumType.P2P2, HUGE);
        small.setCounters(CounterEnumType.M2M2, HUGE);

        // negative power counts as 0 in the total, so a hugely negative creature can't cancel a hugely positive one
        AssertJUnit.assertEquals(INF, CardLists.getTotalPower(Arrays.asList(big, small), null));
    }

    @Test
    public void lifeAndPowerCalculationsOnSaturatedValuesStaySane() {
        Game game = initAndCreateGame();
        Card bears = bearsFor(game);
        bears.setCounters(CounterEnumType.P2P2, HUGE);

        // "pump by the creature's own power": doubling MAX stays MAX, never negative
        int twice = AbilityUtils.doXMath(bears.getNetPower(), "Twice", bears, null);
        AssertJUnit.assertEquals(INF, twice);
        // power + toughness (SVar "CardPower + CardToughness" style) saturates too
        AssertJUnit.assertEquals(INF, AbilityUtils.doXMath(
                forge.util.SaturatingMath.add(bears.getNetPower(), bears.getNetToughness()), "none", bears, null));
    }

    // ===================================================================================== review follow-ups

    public static final class LifeChangeCounter {
        int events;
        int lastOld;
        int lastNew;

        @Subscribe
        public void onLifeChanged(final GameEventPlayerLivesChanged e) {
            events++;
            lastOld = e.oldLives();
            lastNew = e.newLives();
        }
    }

    @Test
    public void totalTargetPowerLimitRejectsAnOverLimitSetAtTheIntLimit() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card host = bearsFor(game);
        Card a = addCard("Grizzly Bears", p);
        Card b = addCard("Runeclaw Bear", p);
        a.setCounters(CounterEnumType.P2P2, HUGE); // power INF
        b.setCounters(CounterEnumType.P2P2, HUGE);

        SpellAbility sa = AbilityFactory.getAbility("AB$ Pump | Cost$ 0 | ValidTgts$ Creature | TargetMin$ 0 | TargetMax$ 2"
                + " | MaxTotalTargetPower$ 200000000 | NumAtt$ 1", host);
        sa.setActivatingPlayer(p);

        AssertJUnit.assertTrue(sa.canTarget(a)); // INF alone is within the limit
        sa.getTargets().add(a);
        // INF + INF exceeds the limit; a clamped partial total would have let this through
        AssertJUnit.assertFalse(sa.canTarget(b));
    }

    @Test
    public void exactSumKeepsCancellationAndOverflowInformation() {
        List<Integer> powers = Arrays.asList(Integer.MAX_VALUE, Integer.MAX_VALUE, -Integer.MAX_VALUE);
        // clamping MAX + MAX first would give 0 here; the exact total is MAX
        AssertJUnit.assertEquals((long) Integer.MAX_VALUE, forge.util.Aggregates.sumLong(powers, i -> i));
        AssertJUnit.assertEquals(2L * Integer.MAX_VALUE,
                forge.util.Aggregates.sumLong(Arrays.asList(Integer.MAX_VALUE, Integer.MAX_VALUE), i -> i));
    }

    @Test
    public void rememberedNumbersSumExactlyBeforeClamping() {
        Game game = initAndCreateGame();
        Card bears = bearsFor(game);
        SpellAbility sa = AbilityFactory.getAbility("DB$ Pump | Defined$ Self | NumAtt$ 1", bears);

        bears.addRemembered(Integer.MAX_VALUE);
        bears.addRemembered(1);
        bears.addRemembered(Integer.MIN_VALUE);
        // exact: MAX + 1 + MIN = 0; clamping every step would give -1
        AssertJUnit.assertEquals(0, AbilityUtils.calculateAmount(bears, "Count$RememberedNumber", sa));
    }

    @Test
    public void counterAddedAllTotalsStayExactUntilTheFinalClamp() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card host = bearsFor(game);
        Card other = addCard("Runeclaw Bear", p);
        GameEntityCounterTable table = new GameEntityCounterTable();
        table.put(p, host, CounterEnumType.P1P1, INF);
        table.put(p, other, CounterEnumType.P1P1, INF);

        Map<GameEntity, Long> totals = table.filterTable(CounterEnumType.P1P1, "Card", null, host, null);
        long sum = 0;
        for (long v : totals.values()) {
            sum += v;
        }
        // the exact total of two infinite amounts is kept; only the final amount is normalized
        AssertJUnit.assertEquals(2L * INF, sum);
        AssertJUnit.assertEquals(INF, forge.util.SaturatingMath.toInt(sum));
    }

    @Test
    public void setLifeAcrossTheWholeIntRangeIsASingleLifeChange() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        p.loseLife(Integer.MAX_VALUE, false, false, null);
        p.loseLife(Integer.MAX_VALUE, false, false, null);
        AssertJUnit.assertEquals(-INF, p.getLife());

        LifeChangeCounter listener = new LifeChangeCounter();
        game.subscribeToEvents(listener);
        p.setLife(Integer.MAX_VALUE, null);

        AssertJUnit.assertEquals(INF, p.getLife());
        // one gain, not one per int-sized chunk, and it reports the real transition, not an intermediate total
        AssertJUnit.assertEquals(1, listener.events);
        AssertJUnit.assertEquals(-INF, listener.lastOld);
        AssertJUnit.assertEquals(INF, listener.lastNew);
        // the life-gained statistic covers the whole change (capped at what an int can hold)
        AssertJUnit.assertEquals(INF, p.getLifeGainedThisTurn());
    }

    @Test
    public void setLifeDownAcrossTheWholeIntRangeIsASingleLifeChange() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        p.gainLife(Integer.MAX_VALUE, bearsFor(game), null);
        AssertJUnit.assertEquals(INF, p.getLife());
        p.setLifeLostThisTurn(0);

        LifeChangeCounter listener = new LifeChangeCounter();
        game.subscribeToEvents(listener);
        p.setLife(Integer.MIN_VALUE, null);

        AssertJUnit.assertEquals(-INF, p.getLife());
        AssertJUnit.assertEquals(1, listener.events);
        AssertJUnit.assertEquals(INF, listener.lastOld);
        AssertJUnit.assertEquals(-INF, listener.lastNew);
        AssertJUnit.assertEquals(INF, p.getLifeLostThisTurn());
    }

    @Test
    public void setLifeStillGoesThroughReplacementOnceInTheNormalRange() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        addCard("Boon Reflection", p); // if you would gain life, you gain twice that much

        LifeChangeCounter listener = new LifeChangeCounter();
        game.subscribeToEvents(listener);
        p.setLife(30, null); // a gain of 10, doubled to 20: one replacement pass, as before this change

        AssertJUnit.assertEquals(40, p.getLife());
        AssertJUnit.assertEquals(1, listener.events);
    }

    // ===================================================================================== beyond the int range

    private void dealDamage(Game game, CardDamageTable dmg) {
        game.getAction().dealDamage(false, dmg, new CardDamageTable(), new GameEntityCounterTable(), null);
    }

    @Test
    public void simultaneousDamageBeyondTheIntRangeStillReducesLife() {
        Game game = initAndCreateGame();
        Player attackerOwner = game.getPlayers().get(0);
        Player defender = game.getPlayers().get(1);
        Card a = addCard("Grizzly Bears", attackerOwner);
        Card b = addCard("Runeclaw Bear", attackerOwner);

        defender.gainLife(Integer.MAX_VALUE, a, null);
        AssertJUnit.assertEquals(INF, defender.getLife());

        CardDamageTable dmg = new CardDamageTable();
        dmg.put(a, defender, Integer.MAX_VALUE);
        dmg.put(b, defender, Integer.MAX_VALUE);
        dealDamage(game, dmg);

        // the total damage (2^32 - 2) is far beyond infinity: INF - (2 * MAX) is -INF. A damage accumulator
        // that was normalized to INF before it is applied would leave the player at INF - INF = 0 instead.
        AssertJUnit.assertEquals(-INF, defender.getLife());
        // what a statistic or trigger can carry is still capped at the int limit
        AssertJUnit.assertEquals(INF, defender.getLifeLostThisTurn());
    }

    @Test
    public void lifelinkTotalOverSeveralRecipientsBeyondTheIntRangeIsGained() {
        Game game = initAndCreateGame();
        Player owner = game.getPlayers().get(0);
        Player defender = game.getPlayers().get(1);
        Card lifelinker = addCard("Grizzly Bears", owner);
        lifelinker.addIntrinsicKeyword("Lifelink");
        Card victim = addCard("Runeclaw Bear", defender);

        owner.setLife(Integer.MIN_VALUE, null);
        AssertJUnit.assertEquals(-INF, owner.getLife());

        CardDamageTable dmg = new CardDamageTable();
        dmg.put(lifelinker, defender, Integer.MAX_VALUE);
        dmg.put(lifelinker, victim, Integer.MAX_VALUE);
        dealDamage(game, dmg);

        // the combined damage is 2^32 - 2: as an int it wraps to -2 (lifelink skipped) and normalized to INF first it
        // would only get the owner from -INF to 0. The whole amount takes the owner back up to INF.
        AssertJUnit.assertEquals(INF, owner.getLife());
    }

    @Test
    public void excessDamageIsCalculatedFromTheExactDamageTotal() {
        Game game = initAndCreateGame();
        Player attackerOwner = game.getPlayers().get(0);
        Player defender = game.getPlayers().get(1);
        Card a = addCard("Grizzly Bears", attackerOwner);
        Card b = addCard("Runeclaw Bear", attackerOwner);
        Card victim = addCard("Grizzly Bears", defender);
        victim.setCounters(CounterEnumType.P2P2, HUGE);
        AssertJUnit.assertEquals(INF, victim.getNetToughness());

        CardDamageTable dmg = new CardDamageTable();
        dmg.put(a, victim, Integer.MAX_VALUE);
        dmg.put(b, victim, Integer.MAX_VALUE);
        dealDamage(game, dmg);

        // lethal damage is INF, the damage was 2 * MAX: the excess is far beyond infinity. Normalizing the damage
        // total to INF first would calculate an excess of 0 and suppress the excess damage trigger.
        AssertJUnit.assertTrue(victim.hasBeenDealtExcessDamageThisTurn());
        AssertJUnit.assertEquals(INF, victim.getExcessDamageThisTurn());
    }

    @Test
    public void lifelinkTotalBeyondTheIntRangeGoesThroughLifeGainReplacementExactly() {
        Game game = initAndCreateGame();
        Player owner = game.getPlayers().get(0);
        Player defender = game.getPlayers().get(1);
        Card lifelinker = addCard("Grizzly Bears", owner);
        lifelinker.addIntrinsicKeyword("Lifelink");
        Card victim = addCard("Runeclaw Bear", defender);
        addCard("Boon Reflection", owner); // if you would gain life, you gain twice that much

        owner.setLife(Integer.MIN_VALUE, null);
        AssertJUnit.assertEquals(-INF, owner.getLife());

        CardDamageTable dmg = new CardDamageTable();
        dmg.put(lifelinker, defender, Integer.MAX_VALUE);
        dmg.put(lifelinker, victim, Integer.MAX_VALUE);
        dealDamage(game, dmg);

        // the gain is 2^32 - 2, doubled 2^33 - 4: still infinite, and the life total ends at INF. Whether a
        // replacement changed the amount is never guessed from the normalized int amount.
        AssertJUnit.assertEquals(INF, owner.getLife());
    }

    @Test
    public void exactReplacementMathKeepsValuesBeyondTheIntRange() {
        final long beyond = 2L * Integer.MAX_VALUE;
        AssertJUnit.assertEquals(Long.valueOf(2 * beyond), AbilityUtils.doXMathExact(beyond, "Twice", null, null));
        AssertJUnit.assertEquals(Long.valueOf(beyond + 1), AbilityUtils.doXMathExact(beyond, "Plus.1", null, null));
        AssertJUnit.assertEquals(Long.valueOf(beyond / 2), AbilityUtils.doXMathExact(beyond, "HalfDown", null, null));
        AssertJUnit.assertEquals(Long.valueOf(beyond), AbilityUtils.doXMathExact(beyond, null, null, null));
        // operators that are not handled exactly report that, so the caller falls back to the int math
        AssertJUnit.assertNull(AbilityUtils.doXMathExact(beyond, "Pow.2", null, null));
    }

    @Test
    public void exactModuloUsesTheRealValueAndHandlesZero() {
        // 3,000,000,004 % 5 is 4, while the clamped Integer.MAX_VALUE % 5 is 2
        AssertJUnit.assertEquals(Long.valueOf(4), AbilityUtils.doXMathExact(3_000_000_004L, "Mod.5", null, null));
        AssertJUnit.assertEquals(2, Integer.MAX_VALUE % 5);
        // same as the int version: a remainder by zero is 0, and the sign follows the dividend
        AssertJUnit.assertEquals(Long.valueOf(0), AbilityUtils.doXMathExact(3_000_000_004L, "Mod.0", null, null));
        AssertJUnit.assertEquals(Long.valueOf(-4), AbilityUtils.doXMathExact(-3_000_000_004L, "Mod.5", null, null));
    }

    @Test
    public void cardSumPTModuloUsesTheExactTotal() {
        Game game = initAndCreateGame();
        Card bears = bearsFor(game);
        SpellAbility sa = AbilityFactory.getAbility("DB$ Pump | Defined$ Self | NumAtt$ 0", bears);
        sa.setActivatingPlayer(bears.getController());

        // power and toughness are 1,500,000,002 each, which the getters report as INF; the exact total is 3,000,000,004.
        // 3,000,000,004 % 5 is 4, while the normalized INF % 5 would be 0
        bears.setCounters(CounterEnumType.P1P1, 1_500_000_000);
        AssertJUnit.assertEquals(INF, bears.getNetPower());
        AssertJUnit.assertEquals(INF, bears.getNetToughness());
        AssertJUnit.assertEquals(4, AbilityUtils.xCount(bears, "Count$CardSumPT/Mod.5", sa));
    }

    @Test
    public void totalPowerAndToughnessUsesTheUnclampedStats() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card bears = bearsFor(game);
        // power 2 + 2 * 1.5e9 = 3,000,000,002 and toughness 2 - 2 * 1.5e9 = -2,999,999,998: the real total is 4,
        // while the clamped getters (MAX and MIN) would add up to -1
        bears.setCounters(CounterEnumType.P2P0, HUGE);
        bears.setCounters(CounterEnumType.M0M2, HUGE);
        AssertJUnit.assertEquals(INF, bears.getNetPower());
        AssertJUnit.assertEquals(-INF, bears.getNetToughness());

        AssertJUnit.assertFalse(bears.isValid("Creature.totalPT_LE0", p, bears, null));
        AssertJUnit.assertTrue(bears.isValid("Creature.totalPT_EQ4", p, bears, null));
        AssertJUnit.assertTrue(bears.isValid("Creature.totalPT_GE4", p, bears, null));
    }

    @Test
    public void cardSumPTUsesTheUnclampedStats() {
        Game game = initAndCreateGame();
        Card bears = bearsFor(game);
        SpellAbility sa = AbilityFactory.getAbility("DB$ Pump | Defined$ Self | NumAtt$ 0", bears);
        sa.setActivatingPlayer(bears.getController());

        // power 2 - 3e9 = -2,999,999,998 and toughness 2 + 3e9 = 3,000,000,002: the real total is 4,
        // while the clamped getters (MIN and MAX) would add up to -1
        bears.setCounters(CounterEnumType.M1M0, 2_000_000_000);
        bears.setCounters(CounterEnumType.M1M1, 1_000_000_000);
        bears.setCounters(CounterEnumType.P0P2, 2_000_000_000);
        AssertJUnit.assertEquals(-INF, bears.getNetPower());
        AssertJUnit.assertEquals(INF, bears.getNetToughness());

        AssertJUnit.assertEquals(4, AbilityUtils.xCount(bears, "Count$CardSumPT", sa));
        // the exact sum goes through the operators, only the final amount is clamped
        AssertJUnit.assertEquals(8, AbilityUtils.xCount(bears, "Count$CardSumPT/Twice", sa));
        AssertJUnit.assertEquals(5, AbilityUtils.xCount(bears, "Count$CardSumPT/Plus.1", sa));
    }

    @Test
    public void cardSumPTStillSaturatesWhenTheRealTotalIsBeyondTheIntRange() {
        Game game = initAndCreateGame();
        Card bears = bearsFor(game);
        SpellAbility sa = AbilityFactory.getAbility("DB$ Pump | Defined$ Self | NumAtt$ 0", bears);
        sa.setActivatingPlayer(bears.getController());
        bears.setCounters(CounterEnumType.P2P2, HUGE);

        AssertJUnit.assertEquals(INF, AbilityUtils.xCount(bears, "Count$CardSumPT", sa));
        AssertJUnit.assertEquals(INF, AbilityUtils.xCount(bears, "Count$CardSumPT/Twice", sa));
    }

    @Test
    public void totalPowerAndToughnessBeyondTheIntRangeIsComparedExactly() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card bears = bearsFor(game);
        bears.setCounters(CounterEnumType.P2P2, HUGE);

        AssertJUnit.assertEquals(INF, bears.getNetPower());
        AssertJUnit.assertEquals(INF, bears.getNetToughness());

        // the real total is 6,000,000,004, which is more than Integer.MAX_VALUE even though each stat is just INF
        AssertJUnit.assertFalse(bears.isValid("Creature.totalPT_LE2147483647", p, bears, null));
        AssertJUnit.assertFalse(bears.isValid("Creature.totalPT_EQ2147483647", p, bears, null));
        AssertJUnit.assertTrue(bears.isValid("Creature.totalPT_GT2147483647", p, bears, null));
        AssertJUnit.assertTrue(bears.isValid("Creature.totalPT_GE2147483647", p, bears, null));

        // ordinary totals are unchanged
        Card small = addCard("Grizzly Bears", p);
        AssertJUnit.assertTrue(small.isValid("Creature.totalPT_LE4", p, small, null));
        AssertJUnit.assertFalse(small.isValid("Creature.totalPT_LE3", p, small, null));
    }

    // ===================================================================================== infinity

    @Test
    public void valuesFromTheThresholdOnAreInfinite() {
        Game game = initAndCreateGame();
        Card bears = bearsFor(game);

        // 2 + 99,999,997 = 99,999,999: still an ordinary number
        bears.setCounters(CounterEnumType.P1P1, 99_999_997);
        AssertJUnit.assertEquals(99_999_999, bears.getNetPower());
        AssertJUnit.assertEquals(99_999_999, bears.getNetToughness());

        // 2 + 99,999,998 = 100,000,000: the threshold
        bears.setCounters(CounterEnumType.P1P1, 99_999_998);
        AssertJUnit.assertEquals(INF, bears.getNetPower());
        AssertJUnit.assertEquals(INF, bears.getNetToughness());
    }

    @Test
    public void infiniteValuesStayInfiniteUnderFiniteMath() {
        AssertJUnit.assertEquals(INF, math(INF, "Plus.1"));
        AssertJUnit.assertEquals(INF, math(INF, "Minus.1"));
        AssertJUnit.assertEquals(INF, math(INF, "Minus.1000"));
        AssertJUnit.assertEquals(INF, math(INF, "Twice"));
        AssertJUnit.assertEquals(INF, math(INF, "Thrice"));
        AssertJUnit.assertEquals(INF, math(INF, "HalfDown"));
        AssertJUnit.assertEquals(INF, math(INF, "HalfUp"));
        AssertJUnit.assertEquals(INF, math(INF, "ThirdDown"));
        AssertJUnit.assertEquals(INF, math(INF, "ThirdUp"));
        AssertJUnit.assertEquals(INF, math(INF, "DivideEvenlyDown.3"));
        AssertJUnit.assertEquals(INF, math(INF, "DivideEvenlyUp.3"));
        AssertJUnit.assertEquals(-INF, math(INF, "DivideEvenlyDown.-3"));
        AssertJUnit.assertEquals(-INF, math(-INF, "HalfDown"));
        AssertJUnit.assertEquals(-INF, math(-INF, "Plus.1"));
        AssertJUnit.assertEquals(INF, math(-INF, "DivideEvenlyDown.-3"));
        AssertJUnit.assertEquals(-INF, math(INF, "Negative"));
        // right below the threshold a number is still an ordinary number, one more makes it infinite
        AssertJUnit.assertEquals(99_999_998, math(99_999_999, "Minus.1"));
        AssertJUnit.assertEquals(INF, math(99_999_999, "Plus.1"));
    }

    @Test
    public void infinityMinusInfinityIsZero() {
        // not rules accurate, but easy to understand: both sides are the same constant
        AssertJUnit.assertEquals(0, math(INF, "Minus." + INF));
        AssertJUnit.assertEquals(0, math(-INF, "Plus." + INF));
    }

    @Test
    public void lifeAtInfinityIsNotChangedByFiniteAmounts() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card src = bearsFor(game);

        p.gainLife(Integer.MAX_VALUE, src, null);
        AssertJUnit.assertEquals(INF, p.getLife());

        p.loseLife(5, true, false, null);
        AssertJUnit.assertEquals(INF, p.getLife());
        p.gainLife(5, src, null);
        AssertJUnit.assertEquals(INF, p.getLife());

        // the documented exception: losing "infinite" life from "infinite" life leaves 0
        p.loseLife(INF, false, false, null);
        AssertJUnit.assertEquals(0, p.getLife());
    }

    @Test
    public void counterAmountsBeyondTheThresholdBecomeInfinite() {
        Game game = initAndCreateGame();
        Card bears = bearsFor(game);

        bears.addCounterInternal(CounterEnumType.P1P1, 99_999_999, bears.getController(), false, null, AbilityKey.newMap());
        AssertJUnit.assertEquals(99_999_999, bears.getCounters(CounterEnumType.P1P1));

        bears.addCounterInternal(CounterEnumType.P1P1, 1, bears.getController(), false, null, AbilityKey.newMap());
        AssertJUnit.assertEquals(INF, bears.getCounters(CounterEnumType.P1P1));

        // more counters can't push it further: nothing is added
        bears.addCounterInternal(CounterEnumType.P1P1, 1_000_000_000, bears.getController(), false, null, AbilityKey.newMap());
        AssertJUnit.assertEquals(INF, bears.getCounters(CounterEnumType.P1P1));
        AssertJUnit.assertEquals(INF, bears.getNetPower());
    }

    @Test(timeOut = 20000)
    public void hugeCounterAdditionsDoNotDispatchPerCounterWithoutListeners() {
        Game game = initAndCreateGame();
        Card bears = bearsFor(game);
        Player p = bears.getController();

        // nothing in this game reacts to counters being added, so even with events on this must not loop per counter
        AssertJUnit.assertFalse(game.getTriggerHandler().hasTriggerOfMode(TriggerType.CounterAdded));
        bears.addCounterInternal(CounterEnumType.P1P1, 1_000_000_000, p, true, null, AbilityKey.newMap());
        AssertJUnit.assertEquals(INF, bears.getCounters(CounterEnumType.P1P1));

        p.addCounterInternal(CounterEnumType.POISON, 1_000_000_000, p, true, null, AbilityKey.newMap());
        AssertJUnit.assertEquals(INF, p.getCounters(CounterEnumType.POISON));
    }

    @Test
    public void counterAddedListenersAreDetectedAndStillSeeNormalAmounts() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card bears = bearsFor(game);
        addCard("Bloodcrazed Hoplite", p); // has a "whenever a +1/+1 counter is put on" trigger
        // the test helper puts the card in play directly, so the handler's list of active triggers has to be rebuilt
        game.getTriggerHandler().resetActiveTriggers();

        AssertJUnit.assertTrue(game.getTriggerHandler().hasTriggerOfMode(TriggerType.CounterAdded));
        bears.addCounterInternal(CounterEnumType.P1P1, 5, p, true, null, AbilityKey.newMap());
        AssertJUnit.assertEquals(5, bears.getCounters(CounterEnumType.P1P1));
    }

    @Test
    public void setLifeToAnotherValueBeyondTheThresholdIsNoChangeAtInfinity() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card host = bearsFor(game);
        p.gainLife(Integer.MAX_VALUE, host, null);
        AssertJUnit.assertEquals(INF, p.getLife());

        final int gained = p.getLifeGainedThisTurn();
        final int gainedTimes = p.getLifeGainedTimesThisTurn();
        final int lost = p.getLifeLostThisTurn();
        LifeChangeCounter listener = new LifeChangeCounter();
        game.subscribeToEvents(listener);

        // 150,000,000 is normalized to INF, which already is the life total: no gain, no loss, no event
        AssertJUnit.assertFalse(p.setLife(150_000_000, null));
        AssertJUnit.assertEquals(INF, p.getLife());
        AssertJUnit.assertEquals(gained, p.getLifeGainedThisTurn());
        AssertJUnit.assertEquals(gainedTimes, p.getLifeGainedTimesThisTurn());
        AssertJUnit.assertEquals(lost, p.getLifeLostThisTurn());
        AssertJUnit.assertEquals(0, listener.events);

        // a target below the threshold is still a real change
        AssertJUnit.assertTrue(p.setLife(20, null));
        AssertJUnit.assertEquals(20, p.getLife());
        AssertJUnit.assertEquals(1, listener.events);
    }

    @Test(timeOut = 20000)
    public void counterListenersThatCannotMatchDoNotCauseTheLoop() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card bears = bearsFor(game);
        Card hoplite = addCard("Bloodcrazed Hoplite", p); // "whenever a +1/+1 counter is put on CARDNAME"
        game.getTriggerHandler().resetActiveTriggers();
        AssertJUnit.assertTrue(game.getTriggerHandler().hasTriggerOfMode(TriggerType.CounterAdded));

        // the only listener is about the Hoplite itself: for the bears nothing can match ...
        Map<AbilityKey, Object> probe = AbilityKey.mapFromCard(bears);
        probe.put(AbilityKey.Source, p);
        probe.put(AbilityKey.CounterType, CounterEnumType.P1P1);
        AssertJUnit.assertFalse(game.getTriggerHandler().hasTriggerOfMode(TriggerType.CounterAdded, probe));

        // ... for the Hoplite it can, but only for the right counter type
        probe = AbilityKey.mapFromCard(hoplite);
        probe.put(AbilityKey.Source, p);
        probe.put(AbilityKey.CounterType, CounterEnumType.P1P1);
        AssertJUnit.assertTrue(game.getTriggerHandler().hasTriggerOfMode(TriggerType.CounterAdded, probe));
        probe.put(AbilityKey.CounterType, CounterEnumType.M1M1);
        AssertJUnit.assertFalse(game.getTriggerHandler().hasTriggerOfMode(TriggerType.CounterAdded, probe));

        // so a huge addition to an unrelated creature is cheap even though a listener exists
        bears.addCounterInternal(CounterEnumType.P1P1, 1_000_000_000, p, true, null, AbilityKey.newMap());
        AssertJUnit.assertEquals(INF, bears.getCounters(CounterEnumType.P1P1));
    }

    @Test
    public void firstTimeDamageIsNotMistakenForRepeatedInfiniteDamage() {
        Game game = initAndCreateGame();
        Player attackerOwner = game.getPlayers().get(0);
        Player defender = game.getPlayers().get(1);
        Card a = addCard("Grizzly Bears", attackerOwner);
        defender.gainLife(Integer.MAX_VALUE, a, null);

        // a real "first time this turn" trigger: it must fire for the first damage event only
        a.setSVar("Foo", "DB$ PutCounter | Defined$ Self | CounterType$ P1P1 | CounterNum$ 1");
        a.addTrigger(TriggerHandler.parseTrigger(
                "Mode$ DamageDoneOnce | ValidTarget$ Player | FirstTime$ True | Execute$ Foo", a, true));
        game.getTriggerHandler().resetActiveTriggers();

        CardDamageTable first = new CardDamageTable();
        first.put(a, defender, 150_000_000);
        dealDamage(game, first);
        game.getStack().addAllTriggeredAbilitiesToStack();
        AssertJUnit.assertEquals(1, game.getStack().size());
        // the damage a player takes is normalized when it is dealt, so the event's total (INF) is exactly what the
        // target received so far: that is the first damage of the turn
        AssertJUnit.assertEquals((long) INF, defender.getAssignedDamageExact(null));

        CardDamageTable second = new CardDamageTable();
        second.put(a, defender, 150_000_000);
        dealDamage(game, second);
        game.getStack().addAllTriggeredAbilitiesToStack();
        // the normalized totals are both INF and would compare equal, but the exact total is twice the second
        // event's: that is not the first damage of the turn, so nothing more fires
        AssertJUnit.assertEquals(1, game.getStack().size());
        AssertJUnit.assertEquals(INF, defender.getAssignedDamage());
        AssertJUnit.assertEquals(2L * INF, defender.getAssignedDamageExact(null));
    }

    @Test
    public void lifeReplacementUsesTheExactAmountOfALargeSetLifeReduction() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card host = bearsFor(game);
        Card angel = addCard("Enduring Angel", p); // if you would lose life and your life total would be 0 or less ...
        game.getTriggerHandler().resetActiveTriggers();
        p.gainLife(Integer.MAX_VALUE, host, null);
        AssertJUnit.assertEquals(INF, p.getLife());

        // a loss of 150M from INF (200M) is represented as the normalized amount INF with the exact amount 150M:
        // comparing INF - INF = 0 would wrongly satisfy "Result$ LE0"
        AssertJUnit.assertTrue(p.setLife(50_000_000, null));
        AssertJUnit.assertEquals(50_000_000, p.getLife());
        AssertJUnit.assertEquals(CardStateName.Original, angel.getCurrentStateName());
        AssertJUnit.assertFalse(p.hasLost());
    }

    @Test(timeOut = 20000)
    public void amountSpecificCounterTriggerOnlyGetsTheMatchingEvent() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card clock = addCard("Midnight Clock", p); // "when the twelfth hour counter is put on" (CounterAmount$ EQ12)
        game.getTriggerHandler().resetActiveTriggers();

        clock.addCounterInternal(CounterEnumType.HOUR, 1_000_000_000, p, true, null, AbilityKey.newMap());
        game.getStack().addAllTriggeredAbilitiesToStack();
        // the twelfth counter's event only: no loop over 200M amounts
        AssertJUnit.assertEquals(1, game.getStack().size());
        game.getStack().clear();

        // already past twelve: no event can match
        clock.addCounterInternal(CounterEnumType.HOUR, 1_000, p, true, null, AbilityKey.newMap());
        game.getStack().addAllTriggeredAbilitiesToStack();
        AssertJUnit.assertEquals(0, game.getStack().size());
    }

    @Test(timeOut = 20000)
    public void amountSpecificCounterTriggerForPlayersOnlyGetsTheMatchingEvent() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card host = bearsFor(game);
        host.setSVar("Foo", "DB$ PutCounter | Defined$ Self | CounterType$ P1P1 | CounterNum$ 1");
        Trigger t = TriggerHandler.parseTrigger(
                "Mode$ CounterAdded | ValidPlayer$ You | CounterType$ POISON | CounterAmount$ EQ5 | Execute$ Foo", host, true);
        host.addTrigger(t);
        game.getTriggerHandler().resetActiveTriggers();

        p.addCounterInternal(CounterEnumType.POISON, 1_000_000_000, p, true, null, AbilityKey.newMap());
        game.getStack().addAllTriggeredAbilitiesToStack();
        AssertJUnit.assertEquals(1, game.getStack().size());
    }

    @Test
    public void counterAmountsToDispatchKeepMilestonesAndBoundBroadRanges() {
        final int budget = TriggerHandler.COUNTER_ADDED_EVENT_BUDGET;
        // small ranges are dispatched completely
        List<long[]> small = new ArrayList<>();
        small.add(new long[] { 1, 10 });
        AssertJUnit.assertEquals(10, TriggerHandler.counterAmountsToDispatch(small).size());

        // an unrestricted listener over 200M amounts is bounded, keeps both ends and is deterministic
        List<long[]> broad = new ArrayList<>();
        broad.add(new long[] { 1, INF });
        SortedSet<Long> picked = TriggerHandler.counterAmountsToDispatch(broad);
        AssertJUnit.assertTrue(picked.size() <= budget);
        AssertJUnit.assertTrue(picked.size() >= 2);
        AssertJUnit.assertEquals(1L, (long) picked.first());
        AssertJUnit.assertEquals((long) INF, (long) picked.last());
        AssertJUnit.assertEquals(picked, TriggerHandler.counterAmountsToDispatch(broad));

        // exact milestones are always kept on top of the budget, wherever they are
        List<long[]> mixed = new ArrayList<>();
        mixed.add(new long[] { 1, INF });
        mixed.add(new long[] { 12, 12 });
        mixed.add(new long[] { 123_456_789, 123_456_789 });
        picked = TriggerHandler.counterAmountsToDispatch(mixed);
        AssertJUnit.assertTrue(picked.contains(12L));
        AssertJUnit.assertTrue(picked.contains(123_456_789L));
        AssertJUnit.assertTrue(picked.size() <= budget + 2);

        // several overlapping broad ranges share one budget
        List<long[]> overlapping = new ArrayList<>();
        overlapping.add(new long[] { 1, INF });
        overlapping.add(new long[] { 100, INF - 100 });
        overlapping.add(new long[] { 5, 150_000_000 });
        AssertJUnit.assertTrue(TriggerHandler.counterAmountsToDispatch(overlapping).size() <= budget);
    }

    @Test(timeOut = 20000)
    public void unrestrictedCounterListenerGetsABoundedNumberOfEvents() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card host = bearsFor(game);
        Card target = addCard("Runeclaw Bear", p);
        host.setSVar("Foo", "DB$ PutCounter | Defined$ Self | CounterType$ P1P1 | CounterNum$ 1");
        host.addTrigger(TriggerHandler.parseTrigger(
                "Mode$ CounterAdded | ValidCard$ Card.Other | CounterType$ P1P1 | Execute$ Foo", host, true));
        game.getTriggerHandler().resetActiveTriggers();

        target.addCounterInternal(CounterEnumType.P1P1, 1_000_000_000, p, true, null, AbilityKey.newMap());
        AssertJUnit.assertEquals(INF, target.getCounters(CounterEnumType.P1P1));
        game.getStack().addAllTriggeredAbilitiesToStack();
        int events = game.getStack().size();
        AssertJUnit.assertTrue(events >= 2 && events <= TriggerHandler.COUNTER_ADDED_EVENT_BUDGET);
    }

    @Test
    public void damageDoneOnceAmountSumsManySourcesWithoutWrapping() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card host = bearsFor(game);
        host.setSVar("Foo", "DB$ GainLife | Defined$ You | LifeAmount$ 1");

        Map<Card, Integer> sources = new HashMap<>();
        for (int i = 0; i < 11; i++) { // 11 * 200M is beyond the int range
            sources.put(addCard("Grizzly Bears", p), INF);
        }
        TriggerDamageDoneOnce done = (TriggerDamageDoneOnce) TriggerHandler.parseTrigger(
                "Mode$ DamageDoneOnce | ValidTarget$ Card.Self | Execute$ Foo", host, true);
        AssertJUnit.assertEquals(INF, done.getDamageAmount(sources));
    }
}
