package forge.web.campaign.rogue;

import forge.gui.UiCommand;
import forge.gui.interfaces.IButton;
import forge.gui.interfaces.IWinLoseView;
import forge.item.PaperCard;
import forge.localinstance.skin.FSkinProp;
import forge.util.Localizer;
import forge.web.protocol.RogueProtocol.Spoil;

import java.util.ArrayList;
import java.util.List;

/** A result view that is never shown. It records what the controller shows as spoils, and the text the controller sets on its buttons. */
final class RogueResultView implements IWinLoseView<RogueResultView.Button> {
    static final class Button implements IButton {
        private String text;

        Button(final String text) {
            this.text = text;
        }

        @Override public String getText() { return text; }
        @Override public void setText(final String text0) { text = text0; }
        @Override public boolean isVisible() { return true; }
        @Override public void setVisible(final boolean b0) { }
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
    final List<Spoil> spoils = new ArrayList<>();
    /** The rest of the controller's work. */
    Runnable script;

    @Override public Button getBtnContinue() { return continueButton; }
    @Override public Button getBtnRestart() { return restartButton; }
    @Override public Button getBtnQuit() { return quitButton; }
    @Override public void hide() { }
    @Override public void showRewards(final Runnable runnable) { script = runnable; }
    @Override public void showCards(final String title, final List<PaperCard> cards) { }

    @Override
    public void showMessage(final String message, final String title, final FSkinProp icon) {
        spoils.add(new Spoil(title, message.replaceAll("\\s*\n\\s*", " ").trim(), icon == null ? null : icon.name()));
    }
}
