package forge.util;

/**
 * Int arithmetic that clamps to {@link Integer#MIN_VALUE} / {@link Integer#MAX_VALUE} instead of wrapping around.
 * <p>
 * Game values like power, toughness, damage, life and counter amounts are stored as {@code int}, but effects can
 * push them arbitrarily far (repeated doubling, huge X values). Plain {@code int} math on such values silently wraps
 * (e.g. doubling 1,500,000,000 gives a negative number), so any arithmetic on them should go through these helpers:
 * the intermediate result is computed exactly in {@code long} and only clamped once, when it has to become an int again.
 */
public final class SaturatingMath {

    private SaturatingMath() {
    }

    /** Clamp a long to the int range. */
    public static int toInt(final long value) {
        if (value > Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        if (value < Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        return (int) value;
    }

    /** Clamp a double to the int range (NaN becomes 0). */
    public static int toInt(final double value) {
        if (Double.isNaN(value)) {
            return 0;
        }
        if (value >= Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        if (value <= Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        return (int) value;
    }

    public static int add(final int a, final int b) {
        return toInt((long) a + b);
    }

    public static int subtract(final int a, final int b) {
        return toInt((long) a - b);
    }

    public static int multiply(final int a, final int b) {
        return toInt((long) a * b);
    }

    /** {@code -Integer.MIN_VALUE} is {@code Integer.MIN_VALUE} again in int math, this gives {@code Integer.MAX_VALUE}. */
    public static int negate(final int a) {
        return toInt(-(long) a);
    }

    public static int abs(final int a) {
        return toInt(Math.abs((long) a));
    }

    /**
     * {@code base ^ exponent}, clamped. Matches {@code (int) Math.pow(base, exponent)}: negative exponents truncate
     * to 0 (so do not give fractions), except that {@code 0^negative} is infinity and therefore {@link Integer#MAX_VALUE}.
     */
    public static int pow(final int base, final int exponent) {
        if (exponent == 0) {
            return 1;
        }
        // |base| <= 1 never grows, so answer directly: looping would take up to 2^31 iterations for a trivial result
        if (base == 0) {
            return exponent < 0 ? Integer.MAX_VALUE : 0;
        }
        if (base == 1) {
            return 1;
        }
        if (base == -1) {
            return (exponent & 1) == 0 ? 1 : -1;
        }
        if (exponent < 0) {
            return 0;
        }
        // |base| >= 2: the magnitude leaves the int range within 32 steps, so this loop is short
        long result = 1;
        for (int i = 0; i < exponent; i++) {
            result *= base;
            if (result > Integer.MAX_VALUE || result < Integer.MIN_VALUE) {
                // the magnitude only grows from now on; the final sign is known up front
                return base < 0 && (exponent & 1) == 1 ? Integer.MIN_VALUE : Integer.MAX_VALUE;
            }
        }
        return (int) result;
    }

    /** Sum of several ints, computed exactly and clamped once. */
    public static int sum(final int... values) {
        long total = 0;
        for (final int v : values) {
            total += v;
        }
        return toInt(total);
    }
}
