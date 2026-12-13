package forge.gamepad;

import org.testng.Assert;
import org.testng.annotations.Test;

public class GamepadStickTest {
    private static final float EPS = 0.0001f;

    @Test
    public void driftInsideTheDeadzoneIsIgnored() {
        Assert.assertEquals(GamepadStick.curve(0.19f, GamepadStick.DEADZONE), 0f, EPS);
        Assert.assertEquals(GamepadStick.curve(-0.2f, GamepadStick.DEADZONE), 0f, EPS);
    }

    @Test
    public void fullTiltIsFullSpeedInEitherDirection() {
        Assert.assertEquals(GamepadStick.curve(1f, GamepadStick.DEADZONE), 1f, EPS);
        Assert.assertEquals(GamepadStick.curve(-1f, GamepadStick.DEADZONE), -1f, EPS);
        Assert.assertEquals(GamepadStick.curve(1.5f, GamepadStick.DEADZONE), 1f, EPS);
    }

    @Test
    public void responseGrowsWithTiltAndKeepsTheSign() {
        float last = 0f;
        for (float v = 0.25f; v <= 1f; v += 0.05f) {
            final float out = GamepadStick.curve(v, GamepadStick.DEADZONE);
            Assert.assertTrue(out > last, "not increasing at " + v);
            Assert.assertEquals(GamepadStick.curve(-v, GamepadStick.DEADZONE), -out, EPS);
            last = out;
        }
    }
}
