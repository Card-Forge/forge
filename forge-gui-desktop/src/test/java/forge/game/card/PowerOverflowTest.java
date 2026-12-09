package forge.game.card;

import com.google.common.eventbus.Subscribe;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.ai.AITest;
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

import java.util.Arrays;
import java.util.Map;

/**
 * Power, toughness and combat damage saturate at the int limits instead of wrapping around.
 * Doubling 260 power 120 times (Exponential Growth with X=120) used to leave the creature at 0 power.
 */
public class PowerOverflowTest extends AITest {

    /** More than Integer.MAX_VALUE / 2, so 2 * count overflows int. */
    private static final int HUGE = 1_500_000_000;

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

        AssertJUnit.assertEquals(Integer.MAX_VALUE, bears.getPowerBonusFromCounters());
        AssertJUnit.assertEquals(Integer.MAX_VALUE, bears.getToughnessBonusFromCounters());
        AssertJUnit.assertEquals(Integer.MAX_VALUE, bears.getNetPower());
        AssertJUnit.assertEquals(Integer.MAX_VALUE, bears.getNetToughness());
    }

    @Test
    public void largeNegativeCounterBonusSaturates() {
        Game game = initAndCreateGame();
        Card bears = bearsFor(game);
        bears.setCounters(CounterEnumType.M2M2, HUGE);

        AssertJUnit.assertEquals(Integer.MIN_VALUE, bears.getPowerBonusFromCounters());
        AssertJUnit.assertEquals(Integer.MIN_VALUE, bears.getToughnessBonusFromCounters());
        AssertJUnit.assertEquals(Integer.MIN_VALUE, bears.getNetPower());
        AssertJUnit.assertEquals(Integer.MIN_VALUE, bears.getNetToughness());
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
        AssertJUnit.assertEquals(Integer.MAX_VALUE, bears.getNetPower());
        AssertJUnit.assertEquals(Integer.MAX_VALUE, bears.getNetToughness());
    }

    @Test
    public void repeatedTriplingSaturates() {
        Game game = initAndCreateGame();
        Card bears = bearsFor(game);

        pump(bears, "Triple", 1);
        AssertJUnit.assertEquals(6, bears.getNetPower());

        pump(bears, "Triple", 40);
        AssertJUnit.assertEquals(Integer.MAX_VALUE, bears.getNetPower());
        AssertJUnit.assertEquals(Integer.MAX_VALUE, bears.getNetToughness());
    }

    @Test
    public void repeatedDoublingOfNegativePowerSaturatesAtMinimum() {
        Game game = initAndCreateGame();
        Card bears = bearsFor(game);
        bears.setCounters(CounterEnumType.M1M0, 7); // -5/2

        pump(bears, "Double", 1);
        AssertJUnit.assertEquals(-10, bears.getNetPower());

        pump(bears, "Double", 60);
        AssertJUnit.assertEquals(Integer.MIN_VALUE, bears.getNetPower());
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

        AssertJUnit.assertEquals(Integer.MIN_VALUE, zimone.getNetPower());
        // -Integer.MIN_VALUE in int arithmetic is Integer.MIN_VALUE again
        AssertJUnit.assertEquals(Integer.MAX_VALUE, zimone.getNetCombatDamage());
    }

    @Test
    public void negatedDoubledNegativePowerAssignsMaximumDamage() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card loot = addCard("Loot, the Anomaly", p); // -2/4
        game.getAction().checkStaticAbilities();

        pump(loot, "Double", 60);
        AssertJUnit.assertEquals(Integer.MIN_VALUE, loot.getNetPower());
        AssertJUnit.assertEquals(Integer.MAX_VALUE, loot.getNetCombatDamage());
    }

    // ===================================================================================== stats-changed event

    public static final class StatsChangedCounter {
        int events;

        @Subscribe
        public void onStatsChanged(final GameEventCardStatsChanged e) {
            events++;
        }
    }

    /** 2/2 with +3e9/+3e9 from counters (saturated getter: MAX) offset by a -2e9/-2e9 boost: net 1,000,000,002. */
    private Card offsetHugeCounters(Game game) {
        Card bears = bearsFor(game);
        bears.setCounters(CounterEnumType.P2P2, HUGE);
        bears.addPTBoost(-2_000_000_000, -2_000_000_000, game.getNextTimestamp(), 0);
        AssertJUnit.assertEquals(Integer.MAX_VALUE, bears.getPowerBonusFromCounters());
        AssertJUnit.assertEquals(1_000_000_002, bears.getNetPower());
        return bears;
    }

    @Test
    public void addingCounterBeyondIntRangeStillFiresStatsChanged() {
        Game game = initAndCreateGame();
        Card bears = offsetHugeCounters(game);
        StatsChangedCounter listener = new StatsChangedCounter();
        game.subscribeToEvents(listener);

        bears.addCounterInternal(CounterEnumType.M1M1, 1, bears.getController(), true, null, AbilityKey.newMap());

        AssertJUnit.assertEquals(1_000_000_001, bears.getNetPower());
        AssertJUnit.assertEquals(1_000_000_001, bears.getNetToughness());
        AssertJUnit.assertEquals(1, listener.events);
    }

    @Test
    public void removingCounterBeyondIntRangeStillFiresStatsChanged() {
        Game game = initAndCreateGame();
        Card bears = offsetHugeCounters(game);
        StatsChangedCounter listener = new StatsChangedCounter();
        game.subscribeToEvents(listener);

        bears.subtractCounter(CounterEnumType.P2P2, 1, bears.getController());

        AssertJUnit.assertEquals(1_000_000_000, bears.getNetPower());
        AssertJUnit.assertEquals(1_000_000_000, bears.getNetToughness());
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

        AssertJUnit.assertEquals(Integer.MAX_VALUE, bears.getNetToughness());
        AssertJUnit.assertEquals(Integer.MAX_VALUE, bears.getTempToughnessBoost());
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
        AssertJUnit.assertEquals(Integer.MAX_VALUE, math(Integer.MAX_VALUE, "Twice"));
        AssertJUnit.assertEquals(Integer.MIN_VALUE, math(Integer.MIN_VALUE, "Twice"));
        AssertJUnit.assertEquals(Integer.MAX_VALUE, math(Integer.MAX_VALUE, "Thrice"));
        AssertJUnit.assertEquals(Integer.MIN_VALUE, math(Integer.MIN_VALUE, "Thrice"));
        AssertJUnit.assertEquals(Integer.MAX_VALUE, math(Integer.MAX_VALUE, "Plus.1"));
        AssertJUnit.assertEquals(Integer.MIN_VALUE, math(Integer.MIN_VALUE, "Minus.1"));
        AssertJUnit.assertEquals(Integer.MAX_VALUE, math(HUGE, "Times.2"));
        AssertJUnit.assertEquals(Integer.MIN_VALUE, math(HUGE, "Times.-2"));
        AssertJUnit.assertEquals(Integer.MAX_VALUE, math(Integer.MIN_VALUE, "Negative"));
        AssertJUnit.assertEquals(Integer.MAX_VALUE, math(Integer.MIN_VALUE, "Abs"));
        AssertJUnit.assertEquals(Integer.MAX_VALUE, math(2, "Pow.40"));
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
        AssertJUnit.assertEquals(Integer.MIN_VALUE, bears.getNetToughness());

        bears.setDamage(5);
        // MIN - 5 would wrap to ~2.1e9 in int math, making a dead creature look impossible to kill
        AssertJUnit.assertTrue(bears.getLethalDamage() <= 0);
        AssertJUnit.assertEquals(Integer.MIN_VALUE, bears.getLethalDamage());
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
        AssertJUnit.assertEquals(Integer.MAX_VALUE, victim.getTotalAssignedDamage());

        // more from the same source must not wrap the per-source entry either
        victim.addAssignedDamage(5, a);
        AssertJUnit.assertEquals(Integer.MAX_VALUE, victim.getTotalAssignedDamage());
    }

    @Test
    public void lifeGainSaturatesInsteadOfGoingNegative() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card src = bearsFor(game);

        p.gainLife(Integer.MAX_VALUE, src, null);
        AssertJUnit.assertEquals(Integer.MAX_VALUE, p.getLife());

        // a second huge lifelink hit
        p.gainLife(Integer.MAX_VALUE, src, null);
        AssertJUnit.assertEquals(Integer.MAX_VALUE, p.getLife());
        AssertJUnit.assertTrue(p.getLifeGainedThisTurn() > 0);
    }

    @Test
    public void lifeLossSaturatesInsteadOfWrappingPositive() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);

        p.loseLife(Integer.MAX_VALUE, false, false, null);
        p.loseLife(Integer.MAX_VALUE, false, false, null);
        // 20 - MAX - MAX wraps to a positive number in int math, which would revive the player
        AssertJUnit.assertEquals(Integer.MIN_VALUE, p.getLife());
        AssertJUnit.assertTrue(p.getLifeLostThisTurn() > 0);
    }

    @Test
    public void settingLifeAcrossTheWholeIntRangeDoesNotWrapTheDifference() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);

        p.loseLife(Integer.MAX_VALUE, false, false, null);
        p.loseLife(Integer.MAX_VALUE, false, false, null);
        AssertJUnit.assertEquals(Integer.MIN_VALUE, p.getLife());

        // MAX - MIN is 2^32 - 1: it must be treated as a gain (not wrap to -1 and be applied as a loss),
        // and the requested total must be reached exactly (CR 119.5)
        AssertJUnit.assertTrue(p.setLife(Integer.MAX_VALUE, null));
        AssertJUnit.assertEquals(Integer.MAX_VALUE, p.getLife());
    }

    @Test
    public void settingLifeDownAcrossTheWholeIntRangeReachesTheRequestedTotal() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);

        p.gainLife(Integer.MAX_VALUE, bearsFor(game), null);
        AssertJUnit.assertEquals(Integer.MAX_VALUE, p.getLife());

        AssertJUnit.assertTrue(p.setLife(Integer.MIN_VALUE, null));
        AssertJUnit.assertEquals(Integer.MIN_VALUE, p.getLife());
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

        AssertJUnit.assertEquals(Integer.MAX_VALUE, (int) dmg.get(a, defender));
        // a wrapped negative total makes triggers and lifelink skip the damage entirely
        AssertJUnit.assertEquals(Integer.MAX_VALUE, dmg.totalAmount());
    }

    @Test
    public void commanderDamageSaturates() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card commander = bearsFor(game);

        p.addCommanderDamage(commander, Integer.MAX_VALUE);
        p.addCommanderDamage(commander, Integer.MAX_VALUE);
        AssertJUnit.assertEquals(Integer.MAX_VALUE, p.getCommanderDamage(commander));
    }

    @Test
    public void poisonCountersSaturateAndOnlyReportWhatWasStored() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(1);
        // start two below the limit: adding 5 stores only 2, without looping billions of times
        p.setCounters(CounterEnumType.POISON, Integer.MAX_VALUE - 2, p, false);
        GameEntityCounterTable table = new GameEntityCounterTable();

        p.addCounterInternal(CounterEnumType.POISON, 5, p, false, table, AbilityKey.newMap());

        AssertJUnit.assertEquals(Integer.MAX_VALUE, p.getPoisonCounters());
        // the table (used for "counters put" triggers) must report the real increase, not the requested 5
        AssertJUnit.assertEquals(2, table.get(java.util.Optional.of(p), p).count(CounterEnumType.POISON));

        // already full: nothing is added or reported
        GameEntityCounterTable full = new GameEntityCounterTable();
        p.addCounterInternal(CounterEnumType.POISON, 5, p, false, full, AbilityKey.newMap());
        AssertJUnit.assertEquals(Integer.MAX_VALUE, p.getPoisonCounters());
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

        AssertJUnit.assertEquals(Integer.MAX_VALUE, table.get(java.util.Optional.of(p), bears).count(CounterEnumType.P1P1));
        AssertJUnit.assertEquals(Integer.MAX_VALUE, table.totalValues());

        // a second counter type pushes the total past int range: saturate, don't wrap negative
        table.put(p, bears, CounterEnumType.M1M1, 5);
        AssertJUnit.assertEquals(Integer.MAX_VALUE, table.totalValues());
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
        AssertJUnit.assertEquals(Integer.MAX_VALUE, CardLists.getTotalPower(Arrays.asList(a, b), null));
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
        AssertJUnit.assertEquals(Integer.MAX_VALUE, CardLists.getTotalPower(Arrays.asList(big, small), null));
    }

    @Test
    public void lifeAndPowerCalculationsOnSaturatedValuesStaySane() {
        Game game = initAndCreateGame();
        Card bears = bearsFor(game);
        bears.setCounters(CounterEnumType.P2P2, HUGE);

        // "pump by the creature's own power": doubling MAX stays MAX, never negative
        int twice = AbilityUtils.doXMath(bears.getNetPower(), "Twice", bears, null);
        AssertJUnit.assertEquals(Integer.MAX_VALUE, twice);
        // power + toughness (SVar "CardPower + CardToughness" style) saturates too
        AssertJUnit.assertEquals(Integer.MAX_VALUE, AbilityUtils.doXMath(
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
        a.setCounters(CounterEnumType.P2P2, HUGE); // power Integer.MAX_VALUE
        b.setCounters(CounterEnumType.P2P2, HUGE);

        SpellAbility sa = AbilityFactory.getAbility("AB$ Pump | Cost$ 0 | ValidTgts$ Creature | TargetMin$ 0 | TargetMax$ 2"
                + " | MaxTotalTargetPower$ 2147483647 | NumAtt$ 1", host);
        sa.setActivatingPlayer(p);

        AssertJUnit.assertTrue(sa.canTarget(a)); // MAX alone is within the limit
        sa.getTargets().add(a);
        // MAX + MAX exceeds the limit; a clamped partial total would have let this through
        AssertJUnit.assertFalse(sa.canTarget(b));
    }

    @Test
    public void exactSumKeepsCancellationAndOverflowInformation() {
        java.util.List<Integer> powers = Arrays.asList(Integer.MAX_VALUE, Integer.MAX_VALUE, -Integer.MAX_VALUE);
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
        table.put(p, host, CounterEnumType.P1P1, Integer.MAX_VALUE);
        table.put(p, other, CounterEnumType.P1P1, Integer.MAX_VALUE);

        Map<GameEntity, Long> totals = table.filterTable(CounterEnumType.P1P1, "Card", null, host, null);
        long sum = 0;
        for (long v : totals.values()) {
            sum += v;
        }
        // a plain int total would wrap to -2 here
        AssertJUnit.assertEquals(2L * Integer.MAX_VALUE, sum);
        AssertJUnit.assertEquals(Integer.MAX_VALUE, forge.util.SaturatingMath.toInt(sum));
    }

    @Test
    public void setLifeAcrossTheWholeIntRangeIsASingleLifeChange() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        p.loseLife(Integer.MAX_VALUE, false, false, null);
        p.loseLife(Integer.MAX_VALUE, false, false, null);
        AssertJUnit.assertEquals(Integer.MIN_VALUE, p.getLife());

        LifeChangeCounter listener = new LifeChangeCounter();
        game.subscribeToEvents(listener);
        p.setLife(Integer.MAX_VALUE, null);

        AssertJUnit.assertEquals(Integer.MAX_VALUE, p.getLife());
        // one gain, not one per int-sized chunk, and it reports the real transition, not an intermediate total
        AssertJUnit.assertEquals(1, listener.events);
        AssertJUnit.assertEquals(Integer.MIN_VALUE, listener.lastOld);
        AssertJUnit.assertEquals(Integer.MAX_VALUE, listener.lastNew);
        // the life-gained statistic covers the whole change (capped at what an int can hold)
        AssertJUnit.assertEquals(Integer.MAX_VALUE, p.getLifeGainedThisTurn());
    }

    @Test
    public void setLifeDownAcrossTheWholeIntRangeIsASingleLifeChange() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        p.gainLife(Integer.MAX_VALUE, bearsFor(game), null);
        AssertJUnit.assertEquals(Integer.MAX_VALUE, p.getLife());
        p.setLifeLostThisTurn(0);

        LifeChangeCounter listener = new LifeChangeCounter();
        game.subscribeToEvents(listener);
        p.setLife(Integer.MIN_VALUE, null);

        AssertJUnit.assertEquals(Integer.MIN_VALUE, p.getLife());
        AssertJUnit.assertEquals(1, listener.events);
        AssertJUnit.assertEquals(Integer.MAX_VALUE, listener.lastOld);
        AssertJUnit.assertEquals(Integer.MIN_VALUE, listener.lastNew);
        AssertJUnit.assertEquals(Integer.MAX_VALUE, p.getLifeLostThisTurn());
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
        AssertJUnit.assertEquals(Integer.MAX_VALUE, defender.getLife());

        CardDamageTable dmg = new CardDamageTable();
        dmg.put(a, defender, Integer.MAX_VALUE);
        dmg.put(b, defender, Integer.MAX_VALUE);
        dealDamage(game, dmg);

        // the total damage (2^32 - 2) does not fit an int, but the resulting life total does:
        // MAX - (2 * MAX) = -MAX. A damage accumulator clamped at MAX would leave the player at 0 instead.
        AssertJUnit.assertEquals(-Integer.MAX_VALUE, defender.getLife());
        // what a statistic or trigger can carry is still capped at the int limit
        AssertJUnit.assertEquals(Integer.MAX_VALUE, defender.getLifeLostThisTurn());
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
        AssertJUnit.assertEquals(Integer.MIN_VALUE, owner.getLife());

        CardDamageTable dmg = new CardDamageTable();
        dmg.put(lifelinker, defender, Integer.MAX_VALUE);
        dmg.put(lifelinker, victim, Integer.MAX_VALUE);
        dealDamage(game, dmg);

        // the combined damage is 2^32 - 2: as an int it wraps to -2 (lifelink skipped) and clamped to MAX it
        // would only get the owner to -1. The whole amount gives MIN + (2^32 - 2) = MAX - 1.
        AssertJUnit.assertEquals(Integer.MAX_VALUE - 1, owner.getLife());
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
        AssertJUnit.assertEquals(Integer.MAX_VALUE, victim.getNetToughness());

        CardDamageTable dmg = new CardDamageTable();
        dmg.put(a, victim, Integer.MAX_VALUE);
        dmg.put(b, victim, Integer.MAX_VALUE);
        dealDamage(game, dmg);

        // lethal damage is MAX, the damage was 2 * MAX: the excess is MAX. Clamping the damage total to MAX first
        // would calculate an excess of 0 and suppress the excess damage trigger.
        AssertJUnit.assertTrue(victim.hasBeenDealtExcessDamageThisTurn());
        AssertJUnit.assertEquals(Integer.MAX_VALUE, victim.getExcessDamageThisTurn());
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
        AssertJUnit.assertEquals(Integer.MIN_VALUE, owner.getLife());

        CardDamageTable dmg = new CardDamageTable();
        dmg.put(lifelinker, defender, Integer.MAX_VALUE);
        dmg.put(lifelinker, victim, Integer.MAX_VALUE);
        dealDamage(game, dmg);

        // the gain is 2^32 - 2, doubled 2^33 - 4. Doubling the clamped int amount would saturate back to MAX, look
        // like "no replacement happened" and leave the owner at MAX - 1 instead of reaching the maximum.
        AssertJUnit.assertEquals(Integer.MAX_VALUE, owner.getLife());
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

        // power and toughness are 1,500,000,002 each: both fit an int, their total 3,000,000,004 does not.
        // 3,000,000,004 % 5 is 4, the clamped Integer.MAX_VALUE % 5 would be 2
        bears.setCounters(CounterEnumType.P1P1, 1_500_000_000);
        AssertJUnit.assertEquals(1_500_000_002, bears.getNetPower());
        AssertJUnit.assertEquals(1_500_000_002, bears.getNetToughness());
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
        AssertJUnit.assertEquals(Integer.MAX_VALUE, bears.getNetPower());
        AssertJUnit.assertEquals(Integer.MIN_VALUE, bears.getNetToughness());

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
        AssertJUnit.assertEquals(Integer.MIN_VALUE, bears.getNetPower());
        AssertJUnit.assertEquals(Integer.MAX_VALUE, bears.getNetToughness());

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

        AssertJUnit.assertEquals(Integer.MAX_VALUE, AbilityUtils.xCount(bears, "Count$CardSumPT", sa));
        AssertJUnit.assertEquals(Integer.MAX_VALUE, AbilityUtils.xCount(bears, "Count$CardSumPT/Twice", sa));
    }

    @Test
    public void totalPowerAndToughnessBeyondTheIntRangeIsComparedExactly() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Card bears = bearsFor(game);
        bears.setCounters(CounterEnumType.P2P2, HUGE);

        AssertJUnit.assertEquals(Integer.MAX_VALUE, bears.getNetPower());
        AssertJUnit.assertEquals(Integer.MAX_VALUE, bears.getNetToughness());

        // the real total is 2^32 - 2, which is more than Integer.MAX_VALUE
        AssertJUnit.assertFalse(bears.isValid("Creature.totalPT_LE2147483647", p, bears, null));
        AssertJUnit.assertFalse(bears.isValid("Creature.totalPT_EQ2147483647", p, bears, null));
        AssertJUnit.assertTrue(bears.isValid("Creature.totalPT_GT2147483647", p, bears, null));
        AssertJUnit.assertTrue(bears.isValid("Creature.totalPT_GE2147483647", p, bears, null));

        // ordinary totals are unchanged
        Card small = addCard("Grizzly Bears", p);
        AssertJUnit.assertTrue(small.isValid("Creature.totalPT_LE4", p, small, null));
        AssertJUnit.assertFalse(small.isValid("Creature.totalPT_LE3", p, small, null));
    }
}
