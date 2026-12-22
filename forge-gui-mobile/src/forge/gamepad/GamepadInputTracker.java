package forge.gamepad;

import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;

/**
 * Turns raw button and axis values into clean press events: analog sticks and triggers get hysteresis so
 * they cannot flutter around the threshold, and held directions repeat like a keyboard. It does not use
 * libGDX, so it can be tested without a controller.
 */
public final class GamepadInputTracker {
    static final float PRESS = 0.6f;
    static final float RELEASE = 0.4f;
    static final long REPEAT_DELAY_MS = 350;
    static final long REPEAT_INTERVAL_MS = 110;

    private final EnumSet<GamepadInput> down = EnumSet.noneOf(GamepadInput.class);
    private final EnumMap<GamepadInput, Long> nextRepeat = new EnumMap<>(GamepadInput.class);

    public boolean isDown(final GamepadInput input) {
        return down.contains(input);
    }

    /** Returns true only when the input went from released to pressed. */
    public boolean setDown(final GamepadInput input, final boolean isDown, final long nowMs) {
        if (isDown) {
            if (!down.add(input)) {
                return false;
            }
            if (input.repeatsWhileHeld()) {
                nextRepeat.put(input, nowMs + REPEAT_DELAY_MS);
            }
            return true;
        }
        down.remove(input);
        nextRepeat.remove(input);
        return false;
    }

    /** One analog axis driving two opposite inputs; new presses are added to {@code pressed}. */
    public void axis(final GamepadInput negative, final GamepadInput positive, final float value,
                     final long nowMs, final Collection<GamepadInput> pressed) {
        if (value <= -PRESS) {
            setDown(positive, false, nowMs);
            if (setDown(negative, true, nowMs)) {
                pressed.add(negative);
            }
        } else if (value >= PRESS) {
            setDown(negative, false, nowMs);
            if (setDown(positive, true, nowMs)) {
                pressed.add(positive);
            }
        } else {
            if (value > -RELEASE) {
                setDown(negative, false, nowMs);
            }
            if (value < RELEASE) {
                setDown(positive, false, nowMs);
            }
        }
    }

    /** A trigger that reports an axis; a resting value of -1 counts as released. */
    public void trigger(final GamepadInput trigger, final float value, final long nowMs,
                        final Collection<GamepadInput> pressed) {
        if (value >= PRESS) {
            if (setDown(trigger, true, nowMs)) {
                pressed.add(trigger);
            }
        } else if (value < RELEASE) {
            setDown(trigger, false, nowMs);
        }
    }

    /** Adds the held directions that are due to repeat. Call once per frame. */
    public void tick(final long nowMs, final Collection<GamepadInput> repeats) {
        for (final GamepadInput input : down) {
            final Long due = nextRepeat.get(input);
            if (due != null && nowMs >= due) {
                repeats.add(input);
                nextRepeat.put(input, nowMs + REPEAT_INTERVAL_MS);
            }
        }
    }

    public void clear() {
        down.clear();
        nextRepeat.clear();
    }
}
