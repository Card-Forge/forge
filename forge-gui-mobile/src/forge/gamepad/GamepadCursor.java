package forge.gamepad;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input.Buttons;
import com.badlogic.gdx.InputProcessor;
import com.badlogic.gdx.graphics.Color;

import forge.Forge;
import forge.Graphics;
import forge.screens.match.MatchScreen;
import forge.util.Utils;

/**
 * A pointer driven by the gamepad so every classic mode screen, dialog and menu can be used without per
 * screen controller code. The left stick moves it, A taps (hold A to drag), the right stick scrolls under it.
 * It feeds the normal touch pipeline, so anything that works with a finger works with it.
 */
public final class GamepadCursor {
    private static final float SPEED_PER_SCREEN = 1.1f; //screen heights per second at full tilt
    private static final float SCROLL_FACTOR = 0.6f;

    private static float x = -1;
    private static float y = -1;
    private static boolean pressed;
    private static boolean scrolling;
    private static float scrollY;

    private GamepadCursor() {
    }

    /** Classic mode outside of matches; matches use the configurable bindings and adventure has its own controls. */
    public static boolean isActive() {
        return Forge.lastInputWasController() && !Forge.isMobileAdventureMode
                && !(Forge.getCurrentScreen() instanceof MatchScreen);
    }

    private static InputProcessor input() {
        return Forge.getInputProcessor();
    }

    private static void init() {
        if (x < 0 || y < 0) {
            x = Forge.getScreenWidth() / 2f;
            y = Forge.getScreenHeight() / 2f;
        }
    }

    private static void clamp() {
        x = Math.max(0, Math.min(Forge.getScreenWidth() - 1, x));
        y = Math.max(0, Math.min(Forge.getScreenHeight() - 1, y));
    }

    /** The touch pipeline marks input as not from a controller, which would hide the cursor again. */
    private static void keepControllerMode() {
        Forge.setLastInputWasController(true);
    }

    public static void press() {
        init();
        if (!pressed) {
            pressed = true;
            input().touchDown((int) x, (int) y, 0, Buttons.LEFT);
            keepControllerMode();
        }
    }

    public static void release() {
        if (pressed) {
            pressed = false;
            input().touchUp((int) x, (int) y, 0, Buttons.LEFT);
            keepControllerMode();
        }
    }

    /** Moves the cursor a fixed step, used by the d-pad. */
    public static void nudge(final int dx, final int dy) {
        init();
        final float step = Utils.AVG_FINGER_HEIGHT * 0.6f;
        x += dx * step;
        y += dy * step;
        clamp();
        if (pressed) {
            input().touchDragged((int) x, (int) y, 0);
            keepControllerMode();
        }
    }

    /** Called every frame with the raw stick values. */
    public static void update(final float dt, final float leftX, final float leftY,
                              final float rightX, final float rightY) {
        if (!isActive()) {
            release();
            stopScrolling();
            return;
        }
        init();
        final float speed = Forge.getScreenHeight() * SPEED_PER_SCREEN;
        final float dx = GamepadStick.curve(leftX, GamepadStick.DEADZONE) * speed * dt;
        final float dy = GamepadStick.curve(leftY, GamepadStick.DEADZONE) * speed * dt;
        if (dx != 0 || dy != 0) {
            x += dx;
            y += dy;
            clamp();
            if (pressed) {
                input().touchDragged((int) x, (int) y, 0);
                keepControllerMode();
            }
        }

        final float scroll = pressed ? 0 : GamepadStick.curve(rightY, GamepadStick.DEADZONE);
        if (scroll != 0) {
            float step = -scroll * speed * SCROLL_FACTOR * dt;
            if (!scrolling) {
                scrolling = true;
                scrollY = y;
                input().touchDown((int) x, (int) scrollY, 0, Buttons.LEFT);
                //move past the tap slop at once so finishing the scroll can never count as a tap on a button
                final float slop = Utils.AVG_FINGER_HEIGHT * 0.6f;
                if (Math.abs(step) < slop) {
                    step = Math.signum(step) * slop;
                }
            }
            scrollY += step;
            input().touchDragged((int) x, (int) scrollY, 0);
            keepControllerMode();
        } else {
            stopScrolling();
        }
    }

    private static void stopScrolling() {
        if (scrolling) {
            scrolling = false;
            input().touchUp((int) x, (int) scrollY, 0, Buttons.LEFT);
            keepControllerMode();
        }
    }

    public static void draw(final Graphics g) {
        if (!isActive() || x < 0) {
            return;
        }
        final float r = Utils.scale(9);
        g.fillCircle(Color.WHITE, x, y, r * 0.4f);
        g.drawCircle(Utils.scale(2), Color.BLACK, x, y, r * 0.4f);
        g.drawCircle(Utils.scale(2), pressed ? Color.LIME : Color.WHITE, x, y, r);
    }
}
