package forge.util;

/**
 * Int arithmetic for game values that can grow out of any sensible range, with an "infinity" instead of wrap-around.
 * <p>
 * Game values like power, toughness, damage, life and counter amounts are stored as {@code int}, but effects can
 * push them arbitrarily far (repeated doubling, huge X values). Plain {@code int} math on such values silently wraps
 * (e.g. doubling 1,500,000,000 gives a negative number), so any arithmetic on them should go through these helpers:
 * the intermediate result is computed exactly in {@code long} and only normalized once, when it has to become an int again.
 * <p>
 * Normalizing means: a value of {@link #INFINITY_THRESHOLD} or more becomes {@link #INFINITY}, a value of
 * {@code -INFINITY_THRESHOLD} or less becomes {@code -INFINITY}, anything in between is unchanged. Such a value is
 * treated as "some arbitrarily high number that can no longer be tracked precisely", not as a real amount:
 * <ul>
 * <li>{@code INFINITY} sits well below {@link Integer#MAX_VALUE}, so a stored value always has headroom and a few
 * more additions, doublings or triplings can't wrap it around.</li>
 * <li>adding to, subtracting from, multiplying or halving an infinite value gives an infinite value again, so no
 * further {@code -1} can bring it back down to a finite number.</li>
 * <li>the exception is {@code INFINITY - INFINITY}, which is 0, as it would be for any two equal amounts.</li>
 * </ul>
 */
public final class SaturatingMath {

    /** From this magnitude on a value is treated as infinite. */
    public static final int INFINITY_THRESHOLD = 100_000_000;
    /** What an infinite value is stored as (with the matching sign). Far enough from the int limits to leave headroom. */
    public static final int INFINITY = 200_000_000;

    private SaturatingMath() {
    }

    /** Normalize a long: see the class description. */
    public static int toInt(final long value) {
        if (value >= INFINITY_THRESHOLD) {
            return INFINITY;
        }
        if (value <= -INFINITY_THRESHOLD) {
            return -INFINITY;
        }
        return (int) value;
    }

    /** Normalize a double (NaN becomes 0, fractions are truncated towards 0). */
    public static int toInt(final double value) {
        if (Double.isNaN(value)) {
            return 0;
        }
        if (value >= INFINITY_THRESHOLD) {
            return INFINITY;
        }
        if (value <= -INFINITY_THRESHOLD) {
            return -INFINITY;
        }
        return (int) value;
    }

    /** Whether a value is in the infinite range (positive or negative). */
    public static boolean isInfinite(final int value) {
        return value >= INFINITY_THRESHOLD || value <= -INFINITY_THRESHOLD;
    }

    /** The text to show for a value: "∞" or "-∞" in the infinite range, the number otherwise. */
    public static String toDisplayString(final int value) {
        if (value >= INFINITY_THRESHOLD) {
            return "∞";
        }
        if (value <= -INFINITY_THRESHOLD) {
            return "-∞";
        }
        return Integer.toString(value);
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

    /** Negating infinity gives the opposite infinity; there is no int that can't be negated. */
    public static int negate(final int a) {
        return toInt(-(long) a);
    }

    public static int abs(final int a) {
        return toInt(Math.abs((long) a));
    }

    /**
     * {@code base ^ exponent}, normalized. Matches {@code (int) Math.pow(base, exponent)} below the threshold:
     * negative exponents truncate to 0 (so do not give fractions), except that {@code 0^negative} is infinity.
     */
    public static int pow(final int base, final int exponent) {
        if (exponent == 0) {
            return 1;
        }
        // |base| <= 1 never grows, so answer directly: looping would take up to 2^31 iterations for a trivial result
        if (base == 0) {
            return exponent < 0 ? INFINITY : 0;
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
        // |base| >= 2: the magnitude reaches the threshold within 27 steps, so this loop is short
        long result = 1;
        for (int i = 0; i < exponent; i++) {
            result *= base;
            if (result >= INFINITY_THRESHOLD || result <= -INFINITY_THRESHOLD) {
                // the magnitude only grows from now on; the final sign is known up front
                return base < 0 && (exponent & 1) == 1 ? -INFINITY : INFINITY;
            }
        }
        return (int) result;
    }

    /** Sum of several ints, computed exactly and normalized once. */
    public static int sum(final int... values) {
        long total = 0;
        for (final int v : values) {
            total += v;
        }
        return toInt(total);
    }
}
