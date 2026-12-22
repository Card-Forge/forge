package forge.gamepad;

import java.util.ArrayList;
import java.util.List;

import org.testng.Assert;
import org.testng.annotations.Test;

public class GamepadInputTrackerTest {
    private static final GamepadInput UP = GamepadInput.LSTICK_UP;
    private static final GamepadInput DOWN = GamepadInput.LSTICK_DOWN;

    @Test
    public void stickPressesOnceUntilReleased() {
        final GamepadInputTracker t = new GamepadInputTracker();
        final List<GamepadInput> out = new ArrayList<>();
        t.axis(UP, DOWN, -0.7f, 0, out);
        t.axis(UP, DOWN, -0.9f, 10, out);
        Assert.assertEquals(out, List.of(UP));
        t.axis(UP, DOWN, 0f, 20, out);
        t.axis(UP, DOWN, -0.8f, 30, out);
        Assert.assertEquals(out, List.of(UP, UP));
    }

    @Test
    public void hysteresisStopsFlutterAroundTheThreshold() {
        final GamepadInputTracker t = new GamepadInputTracker();
        final List<GamepadInput> out = new ArrayList<>();
        t.axis(UP, DOWN, -0.65f, 0, out);
        t.axis(UP, DOWN, -0.55f, 1, out); //below press threshold but above release
        t.axis(UP, DOWN, -0.65f, 2, out);
        Assert.assertEquals(out.size(), 1);
        Assert.assertTrue(t.isDown(UP));
        t.axis(UP, DOWN, -0.3f, 3, out);
        Assert.assertFalse(t.isDown(UP));
    }

    @Test
    public void reversingTheStickReleasesTheOtherDirection() {
        final GamepadInputTracker t = new GamepadInputTracker();
        final List<GamepadInput> out = new ArrayList<>();
        t.axis(UP, DOWN, -1f, 0, out);
        t.axis(UP, DOWN, 1f, 5, out);
        Assert.assertFalse(t.isDown(UP));
        Assert.assertTrue(t.isDown(DOWN));
        Assert.assertEquals(out, List.of(UP, DOWN));
    }

    @Test
    public void restingTriggerAtMinusOneIsReleased() {
        final GamepadInputTracker t = new GamepadInputTracker();
        final List<GamepadInput> out = new ArrayList<>();
        t.trigger(GamepadInput.L2, -1f, 0, out);
        Assert.assertTrue(out.isEmpty());
        t.trigger(GamepadInput.L2, 1f, 1, out);
        t.trigger(GamepadInput.L2, 1f, 2, out);
        Assert.assertEquals(out, List.of(GamepadInput.L2));
        t.trigger(GamepadInput.L2, -1f, 3, out);
        Assert.assertFalse(t.isDown(GamepadInput.L2));
    }

    @Test
    public void heldDirectionRepeatsAfterDelayThenAtInterval() {
        final GamepadInputTracker t = new GamepadInputTracker();
        final List<GamepadInput> out = new ArrayList<>();
        t.setDown(GamepadInput.DPAD_RIGHT, true, 1000);
        t.tick(1000 + GamepadInputTracker.REPEAT_DELAY_MS - 1, out);
        Assert.assertTrue(out.isEmpty());
        t.tick(1000 + GamepadInputTracker.REPEAT_DELAY_MS, out);
        Assert.assertEquals(out.size(), 1);
        t.tick(1000 + GamepadInputTracker.REPEAT_DELAY_MS + 1, out);
        Assert.assertEquals(out.size(), 1);
        t.tick(1000 + GamepadInputTracker.REPEAT_DELAY_MS + GamepadInputTracker.REPEAT_INTERVAL_MS, out);
        Assert.assertEquals(out.size(), 2);
    }

    @Test
    public void buttonsAndTriggersDoNotRepeat() {
        final GamepadInputTracker t = new GamepadInputTracker();
        final List<GamepadInput> out = new ArrayList<>();
        t.setDown(GamepadInput.A, true, 0);
        t.setDown(GamepadInput.R2, true, 0);
        t.tick(10_000, out);
        Assert.assertTrue(out.isEmpty());
    }

    @Test
    public void releasedDirectionStopsRepeating() {
        final GamepadInputTracker t = new GamepadInputTracker();
        final List<GamepadInput> out = new ArrayList<>();
        t.setDown(GamepadInput.DPAD_UP, true, 0);
        t.setDown(GamepadInput.DPAD_UP, false, 100);
        t.tick(10_000, out);
        Assert.assertTrue(out.isEmpty());
    }
}
