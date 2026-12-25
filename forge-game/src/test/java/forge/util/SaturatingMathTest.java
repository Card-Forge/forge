package forge.util;

import java.util.Arrays;
import java.util.Collections;

import org.testng.Assert;
import org.testng.annotations.Test;

/**
 * Saturating int math: every operation is computed exactly and normalized once. Values of 100,000,000 and more
 * (or -100,000,000 and less) are "infinite": they are stored as +-200,000,000, never wrapped around.
 */
public class SaturatingMathTest {
    private static final int MAX = Integer.MAX_VALUE;
    private static final int MIN = Integer.MIN_VALUE;
    private static final int THRESHOLD = SaturatingMath.INFINITY_THRESHOLD;
    private static final int INF = SaturatingMath.INFINITY;

    @Test
    public void constantsLeaveHeadroomBelowTheIntLimits() {
        Assert.assertEquals(THRESHOLD, 100_000_000);
        Assert.assertEquals(INF, 200_000_000);
        // a stored infinite value can take several more doublings/triplings of plain int math without wrapping
        Assert.assertTrue((long) INF * 10 < MAX);
    }

    @Test
    public void toIntNormalizesLong() {
        Assert.assertEquals(SaturatingMath.toInt(0L), 0);
        Assert.assertEquals(SaturatingMath.toInt(-5L), -5);
        Assert.assertEquals(SaturatingMath.toInt(THRESHOLD - 1L), THRESHOLD - 1);
        Assert.assertEquals(SaturatingMath.toInt((long) THRESHOLD), INF);
        Assert.assertEquals(SaturatingMath.toInt(150_000_000L), INF);
        Assert.assertEquals(SaturatingMath.toInt((long) INF), INF);
        Assert.assertEquals(SaturatingMath.toInt((long) MAX), INF);
        Assert.assertEquals(SaturatingMath.toInt((long) MAX + 1), INF);
        Assert.assertEquals(SaturatingMath.toInt(-THRESHOLD + 1L), -THRESHOLD + 1);
        Assert.assertEquals(SaturatingMath.toInt((long) -THRESHOLD), -INF);
        Assert.assertEquals(SaturatingMath.toInt((long) MIN), -INF);
        Assert.assertEquals(SaturatingMath.toInt((long) MIN - 1), -INF);
        Assert.assertEquals(SaturatingMath.toInt(Long.MAX_VALUE), INF);
        Assert.assertEquals(SaturatingMath.toInt(Long.MIN_VALUE), -INF);
    }

    @Test
    public void toIntNormalizesDouble() {
        Assert.assertEquals(SaturatingMath.toInt(12.9), 12);
        Assert.assertEquals(SaturatingMath.toInt(-12.9), -12);
        Assert.assertEquals(SaturatingMath.toInt(99_999_999.5), 99_999_999);
        Assert.assertEquals(SaturatingMath.toInt(1e8), INF);
        Assert.assertEquals(SaturatingMath.toInt(-1e8), -INF);
        Assert.assertEquals(SaturatingMath.toInt(1e20), INF);
        Assert.assertEquals(SaturatingMath.toInt(-1e20), -INF);
        Assert.assertEquals(SaturatingMath.toInt(Double.POSITIVE_INFINITY), INF);
        Assert.assertEquals(SaturatingMath.toInt(Double.NEGATIVE_INFINITY), -INF);
        Assert.assertEquals(SaturatingMath.toInt(Double.NaN), 0);
    }

    @Test
    public void infiniteValuesAreRecognizedAndDisplayed() {
        Assert.assertFalse(SaturatingMath.isInfinite(0));
        Assert.assertFalse(SaturatingMath.isInfinite(THRESHOLD - 1));
        Assert.assertFalse(SaturatingMath.isInfinite(-THRESHOLD + 1));
        Assert.assertTrue(SaturatingMath.isInfinite(THRESHOLD));
        Assert.assertTrue(SaturatingMath.isInfinite(INF));
        Assert.assertTrue(SaturatingMath.isInfinite(MAX));
        Assert.assertTrue(SaturatingMath.isInfinite(-THRESHOLD));
        Assert.assertTrue(SaturatingMath.isInfinite(MIN));

        Assert.assertEquals(SaturatingMath.toDisplayString(42), "42");
        Assert.assertEquals(SaturatingMath.toDisplayString(-42), "-42");
        Assert.assertEquals(SaturatingMath.toDisplayString(THRESHOLD - 1), "99999999");
        Assert.assertEquals(SaturatingMath.toDisplayString(THRESHOLD), "∞");
        Assert.assertEquals(SaturatingMath.toDisplayString(INF), "∞");
        Assert.assertEquals(SaturatingMath.toDisplayString(-THRESHOLD), "-∞");
        Assert.assertEquals(SaturatingMath.toDisplayString(-INF), "-∞");
    }

    @Test
    public void addNormalizesBothWays() {
        Assert.assertEquals(SaturatingMath.add(2, 3), 5);
        Assert.assertEquals(SaturatingMath.add(THRESHOLD - 1, 1), INF);
        Assert.assertEquals(SaturatingMath.add(MAX, 1), INF);
        Assert.assertEquals(SaturatingMath.add(MAX, MAX), INF);
        Assert.assertEquals(SaturatingMath.add(MIN, -1), -INF);
        Assert.assertEquals(SaturatingMath.add(MIN, MIN), -INF);
        Assert.assertEquals(SaturatingMath.add(MAX, MIN), -1);
        // infinity stays infinity
        Assert.assertEquals(SaturatingMath.add(INF, 1), INF);
        Assert.assertEquals(SaturatingMath.add(INF, INF), INF);
        Assert.assertEquals(SaturatingMath.add(-INF, -1), -INF);
    }

    @Test
    public void subtractNormalizesBothWays() {
        Assert.assertEquals(SaturatingMath.subtract(2, 3), -1);
        Assert.assertEquals(SaturatingMath.subtract(MIN, 1), -INF);
        Assert.assertEquals(SaturatingMath.subtract(MAX, -1), INF);
        Assert.assertEquals(SaturatingMath.subtract(0, MIN), INF);
        Assert.assertEquals(SaturatingMath.subtract(MAX, MIN), INF);
        Assert.assertEquals(SaturatingMath.subtract(MIN, MAX), -INF);
        Assert.assertEquals(SaturatingMath.subtract(MIN, MIN), 0);
        // a small amount can't bring infinity back down to a finite number
        Assert.assertEquals(SaturatingMath.subtract(INF, 1), INF);
        Assert.assertEquals(SaturatingMath.subtract(INF, 100), INF);
        Assert.assertEquals(SaturatingMath.subtract(-INF, -1), -INF);
        // the documented exception: both sides are the same constant
        Assert.assertEquals(SaturatingMath.subtract(INF, INF), 0);
    }

    @Test
    public void multiplyNormalizesAndKeepsSign() {
        Assert.assertEquals(SaturatingMath.multiply(6, 7), 42);
        Assert.assertEquals(SaturatingMath.multiply(1_500_000_000, 2), INF);
        Assert.assertEquals(SaturatingMath.multiply(-1_500_000_000, 2), -INF);
        Assert.assertEquals(SaturatingMath.multiply(-1_500_000_000, -2), INF);
        Assert.assertEquals(SaturatingMath.multiply(MAX, MAX), INF);
        Assert.assertEquals(SaturatingMath.multiply(MIN, MIN), INF);
        Assert.assertEquals(SaturatingMath.multiply(MIN, -1), INF);
        Assert.assertEquals(SaturatingMath.multiply(MAX, 0), 0);
        Assert.assertEquals(SaturatingMath.multiply(INF, 2), INF);
        Assert.assertEquals(SaturatingMath.multiply(INF, 3), INF);
        Assert.assertEquals(SaturatingMath.multiply(INF, INF), INF);
        Assert.assertEquals(SaturatingMath.multiply(INF, -1), -INF);
    }

    @Test
    public void negateAndAbsHandleTheExtremes() {
        Assert.assertEquals(SaturatingMath.negate(5), -5);
        Assert.assertEquals(SaturatingMath.negate(-5), 5);
        Assert.assertEquals(SaturatingMath.negate(0), 0);
        Assert.assertEquals(SaturatingMath.negate(MAX), -INF);
        Assert.assertEquals(SaturatingMath.negate(MIN), INF); // plain -MIN is MIN again
        Assert.assertEquals(SaturatingMath.negate(INF), -INF);
        Assert.assertEquals(SaturatingMath.negate(-INF), INF);
        Assert.assertEquals(SaturatingMath.abs(-7), 7);
        Assert.assertEquals(SaturatingMath.abs(7), 7);
        Assert.assertEquals(SaturatingMath.abs(MIN), INF); // plain Math.abs(MIN) is negative
        Assert.assertEquals(SaturatingMath.abs(-INF), INF);
    }

    @Test
    public void powNormalizes() {
        Assert.assertEquals(SaturatingMath.pow(2, 0), 1);
        Assert.assertEquals(SaturatingMath.pow(2, 10), 1024);
        Assert.assertEquals(SaturatingMath.pow(2, 26), 1 << 26); // 67,108,864: still finite
        Assert.assertEquals(SaturatingMath.pow(2, 27), INF); // 134,217,728
        Assert.assertEquals(SaturatingMath.pow(2, 31), INF);
        Assert.assertEquals(SaturatingMath.pow(2, 1000), INF);
        Assert.assertEquals(SaturatingMath.pow(-2, 27), -INF);
        Assert.assertEquals(SaturatingMath.pow(-2, 28), INF);
        Assert.assertEquals(SaturatingMath.pow(-2, 1000), INF);
        Assert.assertEquals(SaturatingMath.pow(-2, 1001), -INF);
        Assert.assertEquals(SaturatingMath.pow(10, 7), 10_000_000);
        Assert.assertEquals(SaturatingMath.pow(10, 8), INF); // exactly the threshold
        Assert.assertEquals(SaturatingMath.pow(0, 5), 0);
        Assert.assertEquals(SaturatingMath.pow(1, 1_000_000), 1);
        Assert.assertEquals(SaturatingMath.pow(-1, 1_000_000), 1);
        Assert.assertEquals(SaturatingMath.pow(-1, 1_000_001), -1);
        Assert.assertEquals(SaturatingMath.pow(MAX, 2), INF);
        Assert.assertEquals(SaturatingMath.pow(MIN, 3), -INF);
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
        Assert.assertEquals(SaturatingMath.pow(2, MAX), INF);
        Assert.assertEquals(SaturatingMath.pow(-2, MAX), -INF); // odd exponent
        Assert.assertEquals(SaturatingMath.pow(-2, MAX - 1), INF);
    }

    @Test
    public void powMatchesMathPowForSmallInputs() {
        for (int base = -4; base <= 4; base++) {
            for (int exp = 0; exp <= 12; exp++) {
                Assert.assertEquals(SaturatingMath.pow(base, exp), (int) Math.pow(base, exp), base + "^" + exp);
            }
            // 4^12 is 16,777,216: all of these results are well below the threshold
            for (int exp = -4; exp < 0; exp++) {
                if (base == 0) {
                    continue; // 0^negative is infinity, checked below
                }
                Assert.assertEquals(SaturatingMath.pow(base, exp), (int) Math.pow(base, exp), base + "^" + exp);
            }
        }
        Assert.assertEquals(SaturatingMath.pow(0, -1), INF); // infinity, as with Math.pow
        Assert.assertEquals(SaturatingMath.pow(0, 0), 1);
    }

    @Test
    public void sumIsExactUntilTheEnd() {
        Assert.assertEquals(SaturatingMath.sum(), 0);
        Assert.assertEquals(SaturatingMath.sum(1, 2, 3), 6);
        Assert.assertEquals(SaturatingMath.sum(MAX, MAX, MIN, MIN), -2); // exact: normalizing MAX+MAX first would give a very different result
        Assert.assertEquals(SaturatingMath.sum(MAX, MAX, 1), INF);
        Assert.assertEquals(SaturatingMath.sum(MIN, MIN, -1), -INF);
        // many infinite values added up still can't wrap, because the sum is exact until the end
        final int[] many = new int[100];
        Arrays.fill(many, INF);
        Assert.assertEquals(SaturatingMath.sum(many), INF);
    }

    @Test
    public void aggregatesSumLongIsExact() {
        // exact totals for callers that compare against a limit: no normalizing, no order dependence
        Assert.assertEquals(Aggregates.sumLong(Arrays.asList(MAX, MAX), i -> i), 2L * MAX);
        Assert.assertEquals(Aggregates.sumLong(Arrays.asList(MAX, MAX, -MAX), i -> i), (long) MAX);
        Assert.assertEquals(Aggregates.sumLong(Arrays.asList(-MAX, MAX, MAX), i -> i), (long) MAX);
        Assert.assertEquals(Aggregates.sumLong(Arrays.asList(MAX, 1, MIN), i -> i), 0L);
        Assert.assertEquals(Aggregates.sumLong((Iterable<Integer>) null, i -> i), 0L);
    }

    @Test
    public void aggregatesSumDoesNotWrap() {
        Assert.assertEquals(Aggregates.sum(Arrays.asList(MAX, MAX)), INF);
        Assert.assertEquals(Aggregates.sum(Arrays.asList(MIN, MIN)), -INF);
        Assert.assertEquals(Aggregates.sum(Arrays.asList(MAX, MAX, MIN, MIN)), -2);
        Assert.assertEquals(Aggregates.sum(Arrays.asList(1, 2, 3)), 6);
        Assert.assertEquals(Aggregates.sum(Collections.<Integer>emptyList()), 0);
        Assert.assertEquals(Aggregates.sum((Iterable<Integer>) null), 0);
        Assert.assertEquals(Aggregates.sum(Arrays.asList("a", "b"), s -> MAX), INF);
    }
}
