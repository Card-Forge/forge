package forge.gamepad;

import org.testng.Assert;
import org.testng.annotations.Test;

public class GamepadBindingsTest {
    @Test
    public void defaultsAreNotCustomized() {
        final GamepadBindings b = GamepadBindings.defaults();
        Assert.assertFalse(b.isCustomized());
        Assert.assertEquals(b.serialize(), "");
    }

    @Test
    public void defaultsMakeAMatchPlayable() {
        final GamepadBindings b = GamepadBindings.defaults();
        Assert.assertEquals(b.get(GamepadInput.LSTICK_UP), GamepadAction.NAV_UP);
        Assert.assertEquals(b.get(GamepadInput.DPAD_LEFT), GamepadAction.NAV_LEFT);
        Assert.assertEquals(b.get(GamepadInput.A), GamepadAction.SELECT);
        Assert.assertEquals(b.get(GamepadInput.L2), GamepadAction.OK);
        Assert.assertEquals(b.get(GamepadInput.R2), GamepadAction.CANCEL);
        Assert.assertEquals(b.get(GamepadInput.RSTICK_DOWN), GamepadAction.SCROLL_DOWN);
        Assert.assertEquals(b.get(GamepadInput.L1), GamepadAction.PREV_PANEL);
        Assert.assertEquals(b.get(GamepadInput.R1), GamepadAction.NEXT_ZONE_TAB);
        Assert.assertEquals(b.get(GamepadInput.RSTICK_LEFT), GamepadAction.PREV_ZONE_TAB);
        Assert.assertEquals(b.get(GamepadInput.RSTICK_RIGHT), GamepadAction.NEXT_ZONE_TAB);
        for (final GamepadAction action : GamepadAction.values()) {
            if (action != GamepadAction.NEXT_PANEL) { //left unbound, with two players it does the same as the previous panel
                Assert.assertTrue(b.isBound(action), action + " has no default control");
            }
        }
    }

    @Test
    public void customBindingsRoundTrip() {
        final GamepadBindings b = GamepadBindings.defaults();
        b.set(GamepadInput.X, GamepadAction.ALPHA_STRIKE);
        b.set(GamepadInput.R3, null);
        final String text = b.serialize();
        final GamepadBindings loaded = GamepadBindings.parse(text);
        Assert.assertEquals(loaded.get(GamepadInput.X), GamepadAction.ALPHA_STRIKE);
        Assert.assertNull(loaded.get(GamepadInput.R3));
        Assert.assertEquals(loaded.get(GamepadInput.A), GamepadAction.SELECT);
        Assert.assertEquals(loaded.serialize(), text);
    }

    @Test
    public void resetRestoresDefaults() {
        final GamepadBindings b = GamepadBindings.defaults();
        b.set(GamepadInput.A, GamepadAction.UNDO);
        Assert.assertTrue(b.isCustomized());
        b.reset();
        Assert.assertFalse(b.isCustomized());
        Assert.assertEquals(b.get(GamepadInput.A), GamepadAction.SELECT);
    }

    @Test
    public void garbageIsIgnored() {
        final GamepadBindings b = GamepadBindings.parse("nonsense,A:NOT_AN_ACTION,NOPE:UNDO,B,Y:ZOOM:EXTRA,X:NONE");
        Assert.assertEquals(b.get(GamepadInput.A), GamepadAction.SELECT);
        Assert.assertEquals(b.get(GamepadInput.B), GamepadAction.BACK);
        Assert.assertNull(b.get(GamepadInput.X));
    }

    @Test
    public void nullAndBlankMeanDefaults() {
        Assert.assertFalse(GamepadBindings.parse(null).isCustomized());
        Assert.assertFalse(GamepadBindings.parse("  ").isCustomized());
    }
}
