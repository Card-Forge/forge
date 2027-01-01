package forge.web.campaign;

import forge.gui.UiCommand;
import forge.gui.interfaces.IButton;
import forge.gui.interfaces.IWinLoseView;
import forge.localinstance.skin.FSkinProp;
import forge.util.Localizer;

/** A result view that is never shown. It keeps the text a mode's controller sets on its buttons, and which of them it hides. What the controller shows is recorded by each mode. */
public abstract class RecordedWinLoseView implements IWinLoseView<RecordedWinLoseView.Button> {
    public static final class Button implements IButton {
        private String text;
        private boolean visible = true;

        private Button(final String text) {
            this.text = text;
        }

        @Override public String getText() { return text; }
        @Override public void setText(final String text0) { text = text0; }
        @Override public boolean isVisible() { return visible; }
        @Override public void setVisible(final boolean b0) { visible = b0; }
        @Override public boolean isEnabled() { return true; }
        @Override public void setEnabled(final boolean b0) { }
        @Override public boolean isSelected() { return false; }
        @Override public void setSelected(final boolean b0) { }
        @Override public boolean requestFocusInWindow() { return false; }
        @Override public void setCommand(final UiCommand command0) { }
        @Override public void setImage(final FSkinProp color) { }
        @Override public void setTextColor(final int r, final int g, final int b) { }
        @Override public String getToolTipText() { return null; }
        @Override public void setToolTipText(final String s0) { }
    }

    private final Button continueButton = new Button(Localizer.getInstance().getMessage("btnContinue"));
    private final Button restartButton = new Button(Localizer.getInstance().getMessage("btnRestart"));
    private final Button quitButton = new Button(Localizer.getInstance().getMessage("lblQuit"));
    private Runnable script;

    /** Runs the rest of the controller's work, which gives the rewards and may ask the player questions. */
    public final void runScript() {
        if (script != null) {
            script.run();
        }
    }

    @Override public final Button getBtnContinue() { return continueButton; }
    @Override public final Button getBtnRestart() { return restartButton; }
    @Override public final Button getBtnQuit() { return quitButton; }
    @Override public final void hide() { }
    @Override public final void showRewards(final Runnable runnable) { script = runnable; }
}
