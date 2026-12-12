package forge.gamepad;

import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.Test;

import com.badlogic.gdx.Input.Keys;

import forge.adventure.util.KeyBinding;

public class GamepadAdventureBindingsTest {
    @AfterMethod
    public void restoreDefaults() {
        KeyBinding.resetControllerBindings();
    }

    @Test
    public void defaultsHaveNoOverrides() {
        Assert.assertEquals(KeyBinding.serializeControllerOverrides(), "");
    }

    @Test
    public void overridesRoundTrip() {
        KeyBinding.Use.setControllerButton(Keys.BUTTON_Y);
        final String text = KeyBinding.serializeControllerOverrides();
        Assert.assertEquals(text, "Use:" + Keys.BUTTON_Y);

        KeyBinding.resetControllerBindings();
        Assert.assertEquals(KeyBinding.Use.getControllerButton(), Keys.BUTTON_A);

        KeyBinding.applyControllerOverrides(text);
        Assert.assertEquals(KeyBinding.Use.getControllerButton(), Keys.BUTTON_Y);
        Assert.assertEquals(KeyBinding.Use.getDefaultControllerButton(), Keys.BUTTON_A);
    }

    @Test
    public void applyingStartsFromDefaults() {
        KeyBinding.Menu.setControllerButton(Keys.BUTTON_B);
        KeyBinding.applyControllerOverrides("Use:" + Keys.BUTTON_X);
        Assert.assertEquals(KeyBinding.Menu.getControllerButton(), Keys.BUTTON_START);
        Assert.assertEquals(KeyBinding.Use.getControllerButton(), Keys.BUTTON_X);
    }

    @Test
    public void garbageIsIgnored() {
        KeyBinding.applyControllerOverrides("nope,Use,Use:abc,Missing:5,Use:1:2");
        Assert.assertEquals(KeyBinding.serializeControllerOverrides(), "");
        KeyBinding.applyControllerOverrides(null);
        KeyBinding.applyControllerOverrides("");
        Assert.assertEquals(KeyBinding.serializeControllerOverrides(), "");
    }

    @Test
    public void keyboardBindingsAreNeverTouched() {
        final int firstKey = KeyBinding.Use.isPressed(Keys.ENTER) ? Keys.ENTER : -1;
        KeyBinding.Use.setControllerButton(Keys.BUTTON_L1);
        Assert.assertEquals(firstKey, Keys.ENTER);
        Assert.assertTrue(KeyBinding.Use.isPressed(Keys.ENTER));
        Assert.assertTrue(KeyBinding.Use.isPressed(Keys.BUTTON_L1));
        Assert.assertFalse(KeyBinding.Use.isPressed(Keys.BUTTON_A));
    }

    @Test
    public void adventureKeyCodesMapBackToTheirControl() {
        for (final GamepadInput input : GamepadInput.values()) {
            final int key = input.adventureKeyCode();
            if (key != 0) {
                Assert.assertEquals(GamepadInput.fromAdventureKeyCode(key), input);
            }
        }
        Assert.assertNull(GamepadInput.fromAdventureKeyCode(Keys.DPAD_UP));
        Assert.assertEquals(GamepadInput.A.adventureKeyCode(), Keys.BUTTON_A);
        Assert.assertEquals(GamepadInput.LSTICK_UP.adventureKeyCode(), 0);
    }
}
