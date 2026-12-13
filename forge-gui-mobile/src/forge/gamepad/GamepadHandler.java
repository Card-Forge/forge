package forge.gamepad;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input.Keys;
import com.badlogic.gdx.controllers.Controller;
import com.badlogic.gdx.controllers.ControllerMapping;

import forge.Forge;
import forge.adventure.util.KeyBinding;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.screens.match.MatchScreen;
import forge.toolbox.FContainer;
import forge.toolbox.FOverlay;

/**
 * Receives raw controller events from the listener in {@link Forge}, turns them into {@link GamepadInput}
 * presses and delivers them as key codes. During a classic mode match the user's {@link GamepadBindings}
 * decide what each control does; dialogs and zoom overlays and all other screens keep the fixed legacy keys.
 */
public final class GamepadHandler {
    //some pads report the triggers as these axes instead of as buttons
    private static final int AXIS_L2 = 4;
    private static final int AXIS_R2 = 5;

    private static final GamepadInputTracker tracker = new GamepadInputTracker();
    private static final List<GamepadInput> scratch = new ArrayList<>();
    private static GamepadBindings bindings;
    private static Consumer<GamepadInput> capture;
    private static float leftX, leftY, rightX, rightY; //raw stick values, the cursor needs the analog amount

    private GamepadHandler() {
    }

    public static GamepadBindings getBindings() {
        if (bindings == null) {
            bindings = GamepadBindings.parse(FModel.getPreferences().getPref(FPref.UI_GAMEPAD_BINDINGS));
        }
        return bindings;
    }

    public static void saveBindings() {
        FModel.getPreferences().setPref(FPref.UI_GAMEPAD_BINDINGS, getBindings().serialize());
        FModel.getPreferences().save();
    }

    /** Applies the saved adventure controller buttons to {@link KeyBinding}. */
    public static void applyAdventureBindings() {
        KeyBinding.applyControllerOverrides(FModel.getPreferences().getPref(FPref.UI_GAMEPAD_ADVENTURE_BINDINGS));
    }

    public static void saveAdventureBindings() {
        FModel.getPreferences().setPref(FPref.UI_GAMEPAD_ADVENTURE_BINDINGS, KeyBinding.serializeControllerOverrides());
        FModel.getPreferences().save();
    }

    /** While set, presses go to the consumer instead of the game; used to pick a control on the layout screen. */
    public static void setCapture(final Consumer<GamepadInput> listener) {
        capture = listener;
    }

    public static void buttonDown(final Controller controller, final int button) {
        final GamepadInput input = fromButton(controller.getMapping(), button);
        if (input != null && tracker.setDown(input, true, now())) {
            dispatch(input);
        }
    }

    public static void buttonUp(final Controller controller, final int button) {
        final GamepadInput input = fromButton(controller.getMapping(), button);
        if (input != null) {
            tracker.setDown(input, false, now());
            if (input == GamepadInput.A) {
                GamepadCursor.release();
            }
        }
    }

    public static void axisMoved(final Controller controller, final int axis, final float value) {
        final ControllerMapping m = controller.getMapping();
        scratch.clear();
        if (axis == m.axisLeftX) {
            leftX = value;
            tracker.axis(GamepadInput.LSTICK_LEFT, GamepadInput.LSTICK_RIGHT, value, now(), scratch);
        } else if (axis == m.axisLeftY) { //libGDX reports up as negative
            leftY = value;
            tracker.axis(GamepadInput.LSTICK_UP, GamepadInput.LSTICK_DOWN, value, now(), scratch);
        } else if (axis == m.axisRightX) {
            rightX = value;
            tracker.axis(GamepadInput.RSTICK_LEFT, GamepadInput.RSTICK_RIGHT, value, now(), scratch);
        } else if (axis == m.axisRightY) {
            rightY = value;
            tracker.axis(GamepadInput.RSTICK_UP, GamepadInput.RSTICK_DOWN, value, now(), scratch);
        } else if (axis == AXIS_L2) {
            tracker.trigger(GamepadInput.L2, value, now(), scratch);
        } else if (axis == AXIS_R2) {
            tracker.trigger(GamepadInput.R2, value, now(), scratch);
        }
        for (final GamepadInput input : new ArrayList<>(scratch)) {
            dispatch(input);
        }
    }

    /** Fires repeats for held directions; called once per frame. */
    public static void update() {
        GamepadCursor.update(Gdx.graphics.getDeltaTime(), leftX, leftY, rightX, rightY);
        scratch.clear();
        tracker.tick(now(), scratch);
        for (final GamepadInput input : new ArrayList<>(scratch)) {
            dispatch(input);
        }
    }

    public static void releaseAll() {
        tracker.clear();
        leftX = leftY = rightX = rightY = 0;
        GamepadCursor.release();
    }

    private static long now() {
        return System.currentTimeMillis();
    }

    private static GamepadInput fromButton(final ControllerMapping m, final int b) {
        if (b == m.buttonA) return GamepadInput.A;
        if (b == m.buttonB) return GamepadInput.B;
        if (b == m.buttonX) return GamepadInput.X;
        if (b == m.buttonY) return GamepadInput.Y;
        if (b == m.buttonL1) return GamepadInput.L1;
        if (b == m.buttonR1) return GamepadInput.R1;
        if (b == m.buttonL2) return GamepadInput.L2;
        if (b == m.buttonR2) return GamepadInput.R2;
        if (b == m.buttonLeftStick) return GamepadInput.L3;
        if (b == m.buttonRightStick) return GamepadInput.R3;
        if (b == m.buttonBack) return GamepadInput.SELECT;
        if (b == m.buttonStart) return GamepadInput.START;
        if (b == m.buttonDpadUp) return GamepadInput.DPAD_UP;
        if (b == m.buttonDpadDown) return GamepadInput.DPAD_DOWN;
        if (b == m.buttonDpadLeft) return GamepadInput.DPAD_LEFT;
        if (b == m.buttonDpadRight) return GamepadInput.DPAD_RIGHT;
        return null;
    }

    private static void dispatch(final GamepadInput input) {
        if (capture != null) {
            capture.accept(input);
            return;
        }
        if (!Forge.hasGamepad()) {
            return; //landscape only
        }
        final boolean inMatch = Forge.getCurrentScreen() instanceof MatchScreen;
        FContainer container = FOverlay.getTopOverlay();
        final boolean overlay = container != null;
        if (container == null) {
            container = Forge.getCurrentScreen();
        }
        if (container == null) {
            //no screen yet, such as the mode selector on the splash screen: only the pointer can work
            if (!Forge.isMobileAdventureMode) {
                navigateWithCursor(input, null);
            }
            return;
        }
        if (inMatch && !overlay) {
            final GamepadAction action = getBindings().get(input);
            if (action != null) {
                container.keyDown(action.getKeyCode());
            }
            return;
        }
        if (!inMatch && !Forge.isMobileAdventureMode && navigateWithCursor(input, container)) {
            return;
        }
        final int key = legacyKey(input, inMatch);
        if (key != 0) {
            container.keyDown(key);
        }
    }

    /**
     * Classic screens outside matches have no controller code of their own, so the pad drives a pointer.
     * A screen or dialog that handles the legacy key itself (for example a dialog button) keeps priority.
     */
    private static boolean navigateWithCursor(final GamepadInput input, final FContainer container) {
        switch (input) {
            case A:
                if (!handles(container, Keys.BUTTON_A)) {
                    GamepadCursor.press();
                }
                return true;
            case B:
                if (!handles(container, Keys.BUTTON_B) && !Forge.onHomeScreen() && Forge.getCurrentScreen() != null) {
                    Forge.back();
                }
                return true;
            case DPAD_UP:
                return handles(container, Keys.DPAD_UP) || nudge(0, -1);
            case DPAD_DOWN:
                return handles(container, Keys.DPAD_DOWN) || nudge(0, 1);
            case DPAD_LEFT:
                return handles(container, Keys.DPAD_LEFT) || nudge(-1, 0);
            case DPAD_RIGHT:
                return handles(container, Keys.DPAD_RIGHT) || nudge(1, 0);
            case LSTICK_UP: case LSTICK_DOWN: case LSTICK_LEFT: case LSTICK_RIGHT:
            case RSTICK_UP: case RSTICK_DOWN: case RSTICK_LEFT: case RSTICK_RIGHT:
                return true; //analog, handled every frame by the cursor
            default:
                return false;
        }
    }

    private static boolean handles(final FContainer container, final int key) {
        return container != null && container.keyDown(key);
    }

    private static boolean nudge(final int dx, final int dy) {
        GamepadCursor.nudge(dx, dy);
        return true;
    }

    /** The fixed keys used by dialogs, zoom and non-match screens; 0 when the control does nothing there. */
    static int legacyKey(final GamepadInput input, final boolean inMatch) {
        switch (input) {
            case A: return Keys.BUTTON_A;
            case B: return Keys.BUTTON_B;
            case X: return Keys.BUTTON_X;
            case Y: return Keys.BUTTON_Y;
            case L1: return Keys.BUTTON_L1;
            case R1: return Keys.BUTTON_R1;
            case SELECT: return Keys.BUTTON_SELECT;
            case DPAD_UP: return Keys.DPAD_UP;
            case DPAD_DOWN: return Keys.DPAD_DOWN;
            case DPAD_LEFT: return Keys.DPAD_LEFT;
            case DPAD_RIGHT: return Keys.DPAD_RIGHT;
            case L2: return inMatch ? Keys.ENTER : 0;
            case R2: return inMatch ? Keys.ESCAPE : 0;
            case LSTICK_UP: return inMatch ? Keys.DPAD_UP : 0;
            case LSTICK_DOWN: return inMatch ? Keys.DPAD_DOWN : 0;
            case LSTICK_LEFT: return inMatch ? Keys.DPAD_LEFT : 0;
            case LSTICK_RIGHT: return inMatch ? Keys.DPAD_RIGHT : 0;
            default: return 0;
        }
    }
}
