package forge.screens.settings;

import java.util.ArrayList;
import java.util.List;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.utils.Align;

import forge.Forge;
import forge.Graphics;
import forge.adventure.util.KeyBinding;
import forge.assets.FSkinColor;
import forge.assets.FSkinColor.Colors;
import forge.assets.FSkinFont;
import forge.gamepad.GamepadAction;
import forge.gamepad.GamepadBindings;
import forge.gamepad.GamepadHandler;
import forge.gamepad.GamepadInput;
import forge.screens.FScreen;
import forge.toolbox.FDisplayObject;
import forge.toolbox.FLabel;
import forge.toolbox.GuiChoose;
import forge.util.Utils;

/**
 * Shows a drawing of a gamepad with what every control does. Tap a control, or press it on the gamepad,
 * then choose what it should do. Classic matches and adventure mode each have their own mappings.
 */
public class GamepadSettingsScreen extends FScreen {
    private static final float PAD = Utils.scale(4);

    private boolean adventure;
    private GamepadInput selected;

    private final FLabel btnMode = add(new FLabel.ButtonBuilder().font(FSkinFont.get(12)).command(e -> toggleMode()).build());
    private final FLabel btnReset = add(new FLabel.ButtonBuilder().font(FSkinFont.get(12)).command(e -> resetAll()).build());
    private final FLabel btnChange = add(new FLabel.ButtonBuilder().font(FSkinFont.get(12)).command(e -> change()).build());
    private final FLabel btnUnbind = add(new FLabel.ButtonBuilder().font(FSkinFont.get(12)).command(e -> unbind()).build());
    private final FLabel lblInfo = add(new FLabel.Builder().font(FSkinFont.get(12)).align(Align.center).build());
    private final PadView padView = add(new PadView());

    public GamepadSettingsScreen() {
        super(Forge.getLocalizer().getMessage("lblGamepadSettings"));
        GamepadHandler.applyAdventureBindings();
        btnReset.setText(Forge.getLocalizer().getMessage("lblGamepadReset"));
        btnChange.setText(Forge.getLocalizer().getMessage("lblGamepadChange"));
        btnUnbind.setText(Forge.getLocalizer().getMessage("lblGamepadUnbind"));
        refresh();
    }

    @Override
    public void onActivate() {
        super.onActivate();
        startCapture();
    }

    @Override
    public void onSwitchAway(final java.util.function.Consumer<Boolean> canSwitchCallback) {
        GamepadHandler.setCapture(null);
        super.onSwitchAway(canSwitchCallback);
    }

    @Override
    public void onClose(final java.util.function.Consumer<Boolean> canCloseCallback) {
        GamepadHandler.setCapture(null);
        super.onClose(canCloseCallback);
    }

    /** Pressing a control on the gamepad selects it here instead of acting in the game. */
    private void startCapture() {
        GamepadHandler.setCapture(input -> {
            selected = input;
            refresh();
        });
    }

    private void toggleMode() {
        adventure = !adventure;
        selected = null;
        refresh();
    }

    private void resetAll() {
        if (adventure) {
            KeyBinding.resetControllerBindings();
            GamepadHandler.saveAdventureBindings();
        } else {
            GamepadHandler.getBindings().reset();
            GamepadHandler.saveBindings();
        }
        refresh();
    }

    private void unbind() {
        if (selected == null || adventure) {
            return; //adventure actions always keep a button, use Reset to restore the defaults
        }
        GamepadHandler.getBindings().set(selected, null);
        GamepadHandler.saveBindings();
        refresh();
    }

    private void change() {
        if (selected == null) {
            return;
        }
        final GamepadInput input = selected;
        final String title = Forge.getLocalizer().getMessage("lblGamepadChooseAction", input.getLabel());
        GamepadHandler.setCapture(null); //the chooser is driven by touch, so don't let pad presses change the selection
        if (adventure) {
            final List<AdventureChoice> choices = new ArrayList<>();
            for (final KeyBinding kb : KeyBinding.values()) {
                if (isAdventureRebindable(kb)) {
                    choices.add(new AdventureChoice(kb));
                }
            }
            GuiChoose.oneOrNone(title, choices, choice -> {
                if (choice != null && input.adventureKeyCode() != 0) {
                    choice.binding.setControllerButton(input.adventureKeyCode());
                    GamepadHandler.saveAdventureBindings();
                }
                finishChoosing();
            });
        } else {
            final List<ActionChoice> choices = new ArrayList<>();
            for (final GamepadAction action : GamepadAction.values()) {
                choices.add(new ActionChoice(action));
            }
            GuiChoose.oneOrNone(title, choices, choice -> {
                if (choice != null) {
                    GamepadHandler.getBindings().set(input, choice.action);
                    GamepadHandler.saveBindings();
                }
                finishChoosing();
            });
        }
    }

    private void finishChoosing() {
        startCapture();
        refresh();
    }

    /** Movement and the controls without a plain button code keep their fixed adventure behaviour. */
    private static boolean isAdventureRebindable(final KeyBinding kb) {
        return kb.hasControllerBinding() && GamepadInput.fromAdventureKeyCode(kb.getDefaultControllerButton()) != null;
    }

    private String actionText(final GamepadInput input) {
        if (adventure) {
            final int key = input.adventureKeyCode();
            if (key == 0) {
                return "";
            }
            final List<String> names = new ArrayList<>();
            for (final KeyBinding kb : KeyBinding.values()) {
                if (isAdventureRebindable(kb) && kb.getControllerButton() == key) {
                    names.add(kb.getBindingName());
                }
            }
            return String.join("/", names);
        }
        final GamepadAction action = GamepadHandler.getBindings().get(input);
        return action == null ? "" : Forge.getLocalizer().getMessage(action.getLabelKey());
    }

    private void refresh() {
        btnMode.setText(Forge.getLocalizer().getMessage(adventure ? "lblGamepadModeAdventure" : "lblGamepadModeClassic"));
        final boolean usable = selected != null && (!adventure || selected.adventureKeyCode() != 0);
        btnChange.setEnabled(usable);
        btnUnbind.setEnabled(usable && !adventure && GamepadHandler.getBindings().get(selected) != null);
        if (selected == null) {
            lblInfo.setText(Forge.getLocalizer().getMessage("lblGamepadPickControl"));
        } else if (adventure && selected.adventureKeyCode() == 0) {
            lblInfo.setText(selected.getLabel() + ": " + Forge.getLocalizer().getMessage("lblGamepadAdventureOnly"));
        } else {
            final String text = actionText(selected);
            lblInfo.setText(selected.getLabel() + " \u2192 "
                    + (text.isEmpty() ? Forge.getLocalizer().getMessage("lblGamepadNotBound") : text));
        }
    }

    @Override
    protected void doLayout(final float startY, final float width, final float height) {
        final float rowH = Utils.AVG_FINGER_HEIGHT * 0.7f;
        float y = startY + PAD;
        final float half = (width - 3 * PAD) / 2;
        btnMode.setBounds(PAD, y, half, rowH);
        btnReset.setBounds(2 * PAD + half, y, half, rowH);
        y += rowH + PAD;

        final float bottomH = rowH * 2 + 3 * PAD;
        padView.setBounds(PAD, y, width - 2 * PAD, height - y - bottomH);

        float by = height - bottomH + PAD;
        lblInfo.setBounds(PAD, by, width - 2 * PAD, rowH);
        by += rowH + PAD;
        btnChange.setBounds(PAD, by, half, rowH);
        btnUnbind.setBounds(2 * PAD + half, by, half, rowH);
    }

    private static final class ActionChoice {
        private final GamepadAction action;

        private ActionChoice(final GamepadAction action0) {
            action = action0;
        }

        @Override
        public String toString() {
            return Forge.getLocalizer().getMessage(action.getLabelKey());
        }
    }

    private static final class AdventureChoice {
        private final KeyBinding binding;

        private AdventureChoice(final KeyBinding binding0) {
            binding = binding0;
        }

        @Override
        public String toString() {
            final GamepadInput now = GamepadInput.fromAdventureKeyCode(binding.getControllerButton());
            return binding.getBindingName() + (now == null ? "" : " (" + now.getLabel() + ")");
        }
    }

    /** Where each control sits on the drawing, as fractions of a 2:1 box: centre x, centre y, width, height. */
    private static final class Chip {
        private final GamepadInput input;
        private final float cx, cy, w, h;

        private Chip(final GamepadInput input0, final float cx0, final float cy0, final float w0, final float h0) {
            input = input0;
            cx = cx0;
            cy = cy0;
            w = w0;
            h = h0;
        }
    }

    private static final Chip[] CHIPS = {
        new Chip(GamepadInput.L2, 0.16f, 0.07f, 0.18f, 0.12f),
        new Chip(GamepadInput.R2, 0.84f, 0.07f, 0.18f, 0.12f),
        new Chip(GamepadInput.L1, 0.16f, 0.21f, 0.18f, 0.12f),
        new Chip(GamepadInput.R1, 0.84f, 0.21f, 0.18f, 0.12f),
        new Chip(GamepadInput.SELECT, 0.40f, 0.30f, 0.14f, 0.12f),
        new Chip(GamepadInput.START, 0.60f, 0.30f, 0.14f, 0.12f),
        new Chip(GamepadInput.DPAD_UP, 0.20f, 0.40f, 0.12f, 0.12f),
        new Chip(GamepadInput.DPAD_LEFT, 0.12f, 0.54f, 0.12f, 0.12f),
        new Chip(GamepadInput.DPAD_RIGHT, 0.28f, 0.54f, 0.12f, 0.12f),
        new Chip(GamepadInput.DPAD_DOWN, 0.20f, 0.68f, 0.12f, 0.12f),
        new Chip(GamepadInput.Y, 0.80f, 0.40f, 0.12f, 0.12f),
        new Chip(GamepadInput.X, 0.72f, 0.54f, 0.12f, 0.12f),
        new Chip(GamepadInput.B, 0.88f, 0.54f, 0.12f, 0.12f),
        new Chip(GamepadInput.A, 0.80f, 0.68f, 0.12f, 0.12f),
        new Chip(GamepadInput.LSTICK_UP, 0.33f, 0.66f, 0.12f, 0.12f),
        new Chip(GamepadInput.LSTICK_LEFT, 0.23f, 0.80f, 0.12f, 0.12f),
        new Chip(GamepadInput.L3, 0.33f, 0.80f, 0.08f, 0.12f),
        new Chip(GamepadInput.LSTICK_RIGHT, 0.43f, 0.80f, 0.12f, 0.12f),
        new Chip(GamepadInput.LSTICK_DOWN, 0.33f, 0.94f, 0.12f, 0.12f),
        new Chip(GamepadInput.RSTICK_UP, 0.67f, 0.66f, 0.12f, 0.12f),
        new Chip(GamepadInput.RSTICK_LEFT, 0.57f, 0.80f, 0.12f, 0.12f),
        new Chip(GamepadInput.R3, 0.67f, 0.80f, 0.08f, 0.12f),
        new Chip(GamepadInput.RSTICK_RIGHT, 0.77f, 0.80f, 0.12f, 0.12f),
        new Chip(GamepadInput.RSTICK_DOWN, 0.67f, 0.94f, 0.12f, 0.12f),
    };

    private final class PadView extends FDisplayObject {
        private final FSkinFont font = FSkinFont.get(9);

        private float boxX, boxY, boxW, boxH;

        private void computeBox() {
            boxW = Math.min(getWidth(), getHeight() * 2f);
            boxH = boxW / 2f;
            boxX = (getWidth() - boxW) / 2f;
            boxY = (getHeight() - boxH) / 2f;
        }

        private float chipX(final Chip c) {
            return boxX + (c.cx - c.w / 2f) * boxW;
        }

        private float chipY(final Chip c) {
            return boxY + (c.cy - c.h / 2f) * boxH;
        }

        @Override
        public boolean tap(final float x, final float y, final int count) {
            computeBox();
            for (final Chip c : CHIPS) {
                final float cx = chipX(c);
                final float cy = chipY(c);
                if (x >= cx && x <= cx + c.w * boxW && y >= cy && y <= cy + c.h * boxH) {
                    selected = c.input;
                    refresh();
                    return true;
                }
            }
            return false;
        }

        @Override
        public void draw(final Graphics g) {
            computeBox();
            final FSkinColor fill = FSkinColor.get(Colors.CLR_ZEBRA);
            final FSkinColor border = FSkinColor.get(Colors.CLR_BORDERS);
            final FSkinColor text = FSkinColor.get(Colors.CLR_TEXT);
            final FSkinColor dim = text.alphaColor(0.4f);
            final float corner = Utils.scale(4);
            final GamepadBindings bindings = GamepadHandler.getBindings();
            for (final Chip c : CHIPS) {
                final boolean usable = !adventure || c.input.adventureKeyCode() != 0;
                final boolean isSelected = c.input == selected;
                final float x = chipX(c);
                final float y = chipY(c);
                final float w = c.w * boxW;
                final float h = c.h * boxH;
                g.fillRoundRect(fill, x, y, w, h, corner);
                if (isSelected) {
                    g.drawRoundRect(Utils.scale(3), Color.LIME, x, y, w, h, corner);
                } else {
                    g.drawRoundRect(Utils.scale(1), border, x, y, w, h, corner);
                }
                final String action = usable ? actionText(c.input) : "";
                final boolean bound = adventure ? !action.isEmpty() : bindings.get(c.input) != null;
                g.drawText(c.input.getLabel() + (action.isEmpty() ? "" : "\n" + action), font,
                        usable && (bound || isSelected) ? text : dim,
                        x + 1, y, w - 2, h, true, Align.center, true);
            }
        }
    }
}
