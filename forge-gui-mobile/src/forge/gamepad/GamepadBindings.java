package forge.gamepad;

import java.util.EnumMap;
import java.util.Map;

/**
 * Maps every {@link GamepadInput} to at most one {@link GamepadAction}. Only the differences from the
 * defaults are serialized, so a user who never customized anything keeps picking up improved defaults.
 */
public final class GamepadBindings {
    private static final String NONE = "NONE";

    private final EnumMap<GamepadInput, GamepadAction> map = new EnumMap<>(GamepadInput.class);

    private GamepadBindings() {
    }

    private static EnumMap<GamepadInput, GamepadAction> defaultMap() {
        final EnumMap<GamepadInput, GamepadAction> d = new EnumMap<>(GamepadInput.class);
        d.put(GamepadInput.DPAD_UP, GamepadAction.NAV_UP);
        d.put(GamepadInput.DPAD_DOWN, GamepadAction.NAV_DOWN);
        d.put(GamepadInput.DPAD_LEFT, GamepadAction.NAV_LEFT);
        d.put(GamepadInput.DPAD_RIGHT, GamepadAction.NAV_RIGHT);
        d.put(GamepadInput.LSTICK_UP, GamepadAction.NAV_UP);
        d.put(GamepadInput.LSTICK_DOWN, GamepadAction.NAV_DOWN);
        d.put(GamepadInput.LSTICK_LEFT, GamepadAction.NAV_LEFT);
        d.put(GamepadInput.LSTICK_RIGHT, GamepadAction.NAV_RIGHT);
        d.put(GamepadInput.RSTICK_UP, GamepadAction.SCROLL_UP);
        d.put(GamepadInput.RSTICK_DOWN, GamepadAction.SCROLL_DOWN);
        d.put(GamepadInput.RSTICK_LEFT, GamepadAction.PREV_ZONE_TAB);
        d.put(GamepadInput.RSTICK_RIGHT, GamepadAction.NEXT_ZONE_TAB);
        d.put(GamepadInput.A, GamepadAction.SELECT);
        d.put(GamepadInput.B, GamepadAction.BACK);
        d.put(GamepadInput.X, GamepadAction.UNDO);
        d.put(GamepadInput.Y, GamepadAction.ZOOM);
        d.put(GamepadInput.L1, GamepadAction.PREV_PANEL);
        d.put(GamepadInput.R1, GamepadAction.NEXT_ZONE_TAB);
        d.put(GamepadInput.L2, GamepadAction.OK);
        d.put(GamepadInput.R2, GamepadAction.CANCEL);
        d.put(GamepadInput.L3, GamepadAction.AUTO_PASS);
        d.put(GamepadInput.R3, GamepadAction.ALPHA_STRIKE);
        d.put(GamepadInput.SELECT, GamepadAction.MENU);
        d.put(GamepadInput.START, GamepadAction.END_TURN);
        return d;
    }

    public static GamepadBindings defaults() {
        final GamepadBindings b = new GamepadBindings();
        b.map.putAll(defaultMap());
        return b;
    }

    /** Parses the output of {@link #serialize()}; unknown or malformed entries are ignored. */
    public static GamepadBindings parse(final String text) {
        final GamepadBindings b = defaults();
        if (text == null || text.isBlank()) {
            return b;
        }
        for (final String token : text.split(",")) {
            final String[] kv = token.trim().split(":");
            if (kv.length != 2) {
                continue;
            }
            try {
                final GamepadInput input = GamepadInput.valueOf(kv[0].trim());
                final String value = kv[1].trim();
                b.set(input, NONE.equals(value) ? null : GamepadAction.valueOf(value));
            } catch (final IllegalArgumentException ignored) {
                // an input or action that no longer exists
            }
        }
        return b;
    }

    /** Writes only the entries that differ from the defaults; an unbound control is written as NONE. */
    public String serialize() {
        final Map<GamepadInput, GamepadAction> d = defaultMap();
        final StringBuilder sb = new StringBuilder();
        for (final GamepadInput input : GamepadInput.values()) {
            final GamepadAction mine = map.get(input);
            if (mine != d.get(input)) {
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(input.name()).append(':').append(mine == null ? NONE : mine.name());
            }
        }
        return sb.toString();
    }

    public GamepadAction get(final GamepadInput input) {
        return map.get(input);
    }

    /** Binds the control to the action, or unbinds it when the action is null. */
    public void set(final GamepadInput input, final GamepadAction action) {
        if (action == null) {
            map.remove(input);
        } else {
            map.put(input, action);
        }
    }

    public void reset() {
        map.clear();
        map.putAll(defaultMap());
    }

    public boolean isCustomized() {
        return !serialize().isEmpty();
    }

    public boolean isBound(final GamepadAction action) {
        return map.containsValue(action);
    }
}
