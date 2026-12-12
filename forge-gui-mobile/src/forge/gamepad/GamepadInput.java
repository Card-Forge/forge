package forge.gamepad;

import com.badlogic.gdx.Input.Keys;

/**
 * Logical physical controls of a standard gamepad. Sticks are split into four directions and triggers
 * are treated as buttons, so every control can be bound to a {@link GamepadAction} the same way.
 */
public enum GamepadInput {
    A("A"), B("B"), X("X"), Y("Y"),
    L1("LB"), R1("RB"), L2("LT"), R2("RT"),
    L3("L3"), R3("R3"),
    SELECT("Select"), START("Start"),
    DPAD_UP("D-Pad Up"), DPAD_DOWN("D-Pad Down"), DPAD_LEFT("D-Pad Left"), DPAD_RIGHT("D-Pad Right"),
    LSTICK_UP("L-Stick Up"), LSTICK_DOWN("L-Stick Down"), LSTICK_LEFT("L-Stick Left"), LSTICK_RIGHT("L-Stick Right"),
    RSTICK_UP("R-Stick Up"), RSTICK_DOWN("R-Stick Down"), RSTICK_LEFT("R-Stick Left"), RSTICK_RIGHT("R-Stick Right");

    private final String label;

    GamepadInput(final String label0) {
        label = label0;
    }

    public String getLabel() {
        return label;
    }

    public boolean isStickDirection() {
        return ordinal() >= LSTICK_UP.ordinal();
    }

    public boolean isDpad() {
        return this == DPAD_UP || this == DPAD_DOWN || this == DPAD_LEFT || this == DPAD_RIGHT;
    }

    /** The controller key code adventure mode uses for this control, or 0 when adventure mode cannot use it. */
    public int adventureKeyCode() {
        switch (this) {
            case A: return Keys.BUTTON_A;
            case B: return Keys.BUTTON_B;
            case X: return Keys.BUTTON_X;
            case Y: return Keys.BUTTON_Y;
            case L1: return Keys.BUTTON_L1;
            case R1: return Keys.BUTTON_R1;
            case L2: return Keys.BUTTON_L2;
            case R2: return Keys.BUTTON_R2;
            case SELECT: return Keys.BUTTON_SELECT;
            case START: return Keys.BUTTON_START;
            default: return 0;
        }
    }

    /** The control that produces the adventure controller key code, or null if there is none. */
    public static GamepadInput fromAdventureKeyCode(final int keyCode) {
        for (final GamepadInput input : values()) {
            if (input.adventureKeyCode() != 0 && input.adventureKeyCode() == keyCode) {
                return input;
            }
        }
        return null;
    }

    /** Directions keep firing while held, like a keyboard. */
    public boolean repeatsWhileHeld() {
        return isStickDirection() || isDpad();
    }
}
