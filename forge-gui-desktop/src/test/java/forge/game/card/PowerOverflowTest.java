package forge.game.card;

import com.google.common.eventbus.Subscribe;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.event.GameEventCardStatsChanged;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;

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
}
