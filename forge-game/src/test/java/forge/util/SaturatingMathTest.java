package forge.util;

import java.util.Arrays;
import java.util.Collections;

import org.testng.Assert;
import org.testng.annotations.Test;

/** Saturating int math: every operation is computed exactly and clamped once, never wrapped. */
public class SaturatingMathTest {
    private static final int MAX = Integer.MAX_VALUE;
    private static final int MIN = Integer.MIN_VALUE;

    @Test
    public void toIntClampsLong() {
        Assert.assertEquals(SaturatingMath.toInt(0L), 0);
        Assert.assertEquals(SaturatingMath.toInt(-5L), -5);
        Assert.assertEquals(SaturatingMath.toInt((long) MAX), MAX);
        Assert.assertEquals(SaturatingMath.toInt((long) MAX + 1), MAX);
        Assert.assertEquals(SaturatingMath.toInt((long) MIN), MIN);
        Assert.assertEquals(SaturatingMath.toInt((long) MIN - 1), MIN);
        Assert.assertEquals(SaturatingMath.toInt(Long.MAX_VALUE), MAX);
        Assert.assertEquals(SaturatingMath.toInt(Long.MIN_VALUE), MIN);
    }

    @Test
    public void toIntClampsDouble() {
        Assert.assertEquals(SaturatingMath.toInt(12.9), 12);
        Assert.assertEquals(SaturatingMath.toInt(-12.9), -12);
        Assert.assertEquals(SaturatingMath.toInt(1e20), MAX);
        Assert.assertEquals(SaturatingMath.toInt(-1e20), MIN);
        Assert.assertEquals(SaturatingMath.toInt(Double.POSITIVE_INFINITY), MAX);
        Assert.assertEquals(SaturatingMath.toInt(Double.NEGATIVE_INFINITY), MIN);
        Assert.assertEquals(SaturatingMath.toInt(Double.NaN), 0);
    }

    @Test
    public void addSaturatesBothWays() {
        Assert.assertEquals(SaturatingMath.add(2, 3), 5);
        Assert.assertEquals(SaturatingMath.add(MAX, 1), MAX);
        Assert.assertEquals(SaturatingMath.add(MAX, MAX), MAX);
        Assert.assertEquals(SaturatingMath.add(MIN, -1), MIN);
        Assert.assertEquals(SaturatingMath.add(MIN, MIN), MIN);
        Assert.assertEquals(SaturatingMath.add(MAX, MIN), -1);
    }

    @Test
    public void subtractSaturatesBothWays() {
        Assert.assertEquals(SaturatingMath.subtract(2, 3), -1);
        Assert.assertEquals(SaturatingMath.subtract(MIN, 1), MIN);
        Assert.assertEquals(SaturatingMath.subtract(MAX, -1), MAX);
        Assert.assertEquals(SaturatingMath.subtract(0, MIN), MAX);
        Assert.assertEquals(SaturatingMath.subtract(MAX, MIN), MAX);
        Assert.assertEquals(SaturatingMath.subtract(MIN, MAX), MIN);
        Assert.assertEquals(SaturatingMath.subtract(MIN, MIN), 0);
    }

    @Test
    public void multiplySaturatesAndKeepsSign() {
        Assert.assertEquals(SaturatingMath.multiply(6, 7), 42);
        Assert.assertEquals(SaturatingMath.multiply(1_500_000_000, 2), MAX);
        Assert.assertEquals(SaturatingMath.multiply(-1_500_000_000, 2), MIN);
        Assert.assertEquals(SaturatingMath.multiply(-1_500_000_000, -2), MAX);
        Assert.assertEquals(SaturatingMath.multiply(MAX, MAX), MAX);
        Assert.assertEquals(SaturatingMath.multiply(MIN, MIN), MAX);
        Assert.assertEquals(SaturatingMath.multiply(MIN, -1), MAX);
        Assert.assertEquals(SaturatingMath.multiply(MAX, 0), 0);
    }

    @Test
    public void negateAndAbsHandleMinValue() {
        Assert.assertEquals(SaturatingMath.negate(5), -5);
        Assert.assertEquals(SaturatingMath.negate(-5), 5);
        Assert.assertEquals(SaturatingMath.negate(0), 0);
        Assert.assertEquals(SaturatingMath.negate(MAX), -MAX);
        Assert.assertEquals(SaturatingMath.negate(MIN), MAX); // plain -MIN is MIN again
        Assert.assertEquals(SaturatingMath.abs(-7), 7);
        Assert.assertEquals(SaturatingMath.abs(7), 7);
        Assert.assertEquals(SaturatingMath.abs(MIN), MAX); // plain Math.abs(MIN) is negative
    }

    @Test
    public void powSaturates() {
        Assert.assertEquals(SaturatingMath.pow(2, 0), 1);
        Assert.assertEquals(SaturatingMath.pow(2, 10), 1024);
        Assert.assertEquals(SaturatingMath.pow(2, 30), 1 << 30);
        Assert.assertEquals(SaturatingMath.pow(2, 31), MAX);
        Assert.assertEquals(SaturatingMath.pow(2, 1000), MAX);
        Assert.assertEquals(SaturatingMath.pow(-2, 31), MIN);
        Assert.assertEquals(SaturatingMath.pow(-2, 32), MAX);
        Assert.assertEquals(SaturatingMath.pow(-2, 1000), MAX);
        Assert.assertEquals(SaturatingMath.pow(-2, 1001), MIN);
        Assert.assertEquals(SaturatingMath.pow(0, 5), 0);
        Assert.assertEquals(SaturatingMath.pow(1, 1_000_000), 1);
        Assert.assertEquals(SaturatingMath.pow(-1, 1_000_000), 1);
        Assert.assertEquals(SaturatingMath.pow(-1, 1_000_001), -1);
    }

    @Test
    public void powNegativeExponentFollowsIntegerSemantics() {
        Assert.assertEquals(SaturatingMath.pow(2, -1), 0);
        Assert.assertEquals(SaturatingMath.pow(1, -3), 1);
        Assert.assertEquals(SaturatingMath.pow(-1, -2), 1);
        Assert.assertEquals(SaturatingMath.pow(-1, -3), -1);
    }

    @Test(timeOut = 2000)
    public void powWithTrivialBasesIsInstantEvenForHugeExponents() {
        Assert.assertEquals(SaturatingMath.pow(1, MAX), 1);
        Assert.assertEquals(SaturatingMath.pow(0, MAX), 0);
        Assert.assertEquals(SaturatingMath.pow(-1, MAX), -1); // odd
        Assert.assertEquals(SaturatingMath.pow(-1, MAX - 1), 1); // even
        Assert.assertEquals(SaturatingMath.pow(2, MAX), MAX);
        Assert.assertEquals(SaturatingMath.pow(-2, MAX), MIN); // odd exponent
        Assert.assertEquals(SaturatingMath.pow(-2, MAX - 1), MAX);
    }

    @Test
    public void powMatchesMathPowForSmallInputs() {
        for (int base = -4; base <= 4; base++) {
            for (int exp = -4; exp <= 12; exp++) {
                Assert.assertEquals(SaturatingMath.pow(base, exp), (int) Math.pow(base, exp), base + "^" + exp);
            }
        }
        Assert.assertEquals(SaturatingMath.pow(0, -1), MAX); // infinity, as with Math.pow
        Assert.assertEquals(SaturatingMath.pow(0, 0), 1);
    }

    @Test
    public void sumIsExactUntilTheEnd() {
        Assert.assertEquals(SaturatingMath.sum(), 0);
        Assert.assertEquals(SaturatingMath.sum(1, 2, 3), 6);
        Assert.assertEquals(SaturatingMath.sum(MAX, MAX, MIN, MIN), -2); // exact: clamping MAX+MAX first would give -1 - 2^31
        Assert.assertEquals(SaturatingMath.sum(MAX, MAX, 1), MAX);
        Assert.assertEquals(SaturatingMath.sum(MIN, MIN, -1), MIN);
    }

    @Test
    public void aggregatesSumLongIsExact() {
        // exact totals for callers that compare against a limit: no clamping, no order dependence
        Assert.assertEquals(Aggregates.sumLong(Arrays.asList(MAX, MAX), i -> i), 2L * MAX);
        Assert.assertEquals(Aggregates.sumLong(Arrays.asList(MAX, MAX, -MAX), i -> i), (long) MAX);
        Assert.assertEquals(Aggregates.sumLong(Arrays.asList(-MAX, MAX, MAX), i -> i), (long) MAX);
        Assert.assertEquals(Aggregates.sumLong(Arrays.asList(MAX, 1, MIN), i -> i), 0L);
        Assert.assertEquals(Aggregates.sumLong((Iterable<Integer>) null, i -> i), 0L);
    }

    @Test
    public void aggregatesSumDoesNotWrap() {
        Assert.assertEquals(Aggregates.sum(Arrays.asList(MAX, MAX)), MAX);
        Assert.assertEquals(Aggregates.sum(Arrays.asList(MIN, MIN)), MIN);
        Assert.assertEquals(Aggregates.sum(Arrays.asList(MAX, MAX, MIN, MIN)), -2);
        Assert.assertEquals(Aggregates.sum(Arrays.asList(1, 2, 3)), 6);
        Assert.assertEquals(Aggregates.sum(Collections.<Integer>emptyList()), 0);
        Assert.assertEquals(Aggregates.sum((Iterable<Integer>) null), 0);
        Assert.assertEquals(Aggregates.sum(Arrays.asList("a", "b"), s -> MAX), MAX);
    }
}
