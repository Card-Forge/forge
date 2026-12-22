package forge.gamepad;

/** Analog stick response used to move the pointer; free of libGDX so it can be tested. */
public final class GamepadStick {
    public static final float DEADZONE = 0.2f;

    private GamepadStick() {
    }

    /** Ignores drift inside the deadzone, then ramps up quadratically so small tilts allow precise aim. */
    public static float curve(final float value, final float deadzone) {
        final float a = Math.abs(value);
        if (a <= deadzone) {
            return 0f;
        }
        final float n = Math.min(1f, (a - deadzone) / (1f - deadzone));
        return Math.signum(value) * n * n;
    }
}
