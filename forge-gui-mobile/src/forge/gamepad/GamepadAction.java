package forge.gamepad;

import com.badlogic.gdx.Input.Keys;

/**
 * What a gamepad control does in a classic mode match. Each action is delivered to the match screen as
 * the key code returned by {@link #getKeyCode()}, so the screen needs no knowledge of the physical layout.
 */
public enum GamepadAction {
    NAV_UP("lblGamepadNavUp", Keys.DPAD_UP),
    NAV_DOWN("lblGamepadNavDown", Keys.DPAD_DOWN),
    NAV_LEFT("lblGamepadNavLeft", Keys.DPAD_LEFT),
    NAV_RIGHT("lblGamepadNavRight", Keys.DPAD_RIGHT),
    SELECT("lblGamepadSelect", Keys.BUTTON_A),
    BACK("lblGamepadBack", Keys.BUTTON_B),
    ZOOM("lblGamepadZoom", Keys.BUTTON_Y),
    OK("lblGamepadOk", Keys.ENTER),
    CANCEL("lblGamepadCancel", Keys.ESCAPE),
    PREV_PANEL("lblGamepadPrevPanel", Keys.BUTTON_L1),
    NEXT_PANEL("lblGamepadNextPanel", Keys.BUTTON_C),
    NEXT_ZONE_TAB("lblGamepadNextZoneTab", Keys.BUTTON_R1),
    PREV_ZONE_TAB("lblGamepadPrevZoneTab", Keys.BUTTON_Z),
    END_TURN("lblGamepadEndTurn", Keys.BUTTON_START),
    AUTO_PASS("lblGamepadAutoPass", Keys.BUTTON_THUMBL),
    ALPHA_STRIKE("lblGamepadAlphaStrike", Keys.BUTTON_THUMBR),
    UNDO("lblGamepadUndo", Keys.BUTTON_MODE),
    MENU("lblGamepadMenu", Keys.BUTTON_SELECT),
    SCROLL_UP("lblGamepadScrollUp", Keys.PAGE_UP),
    SCROLL_DOWN("lblGamepadScrollDown", Keys.PAGE_DOWN);

    private final String labelKey;
    private final int keyCode;

    GamepadAction(final String labelKey0, final int keyCode0) {
        labelKey = labelKey0;
        keyCode = keyCode0;
    }

    public String getLabelKey() {
        return labelKey;
    }

    public int getKeyCode() {
        return keyCode;
    }
}
