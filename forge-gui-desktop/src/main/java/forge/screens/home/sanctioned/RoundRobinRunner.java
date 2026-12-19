package forge.screens.home.sanctioned;

import java.awt.Rectangle;

import javax.swing.JPanel;
import javax.swing.SwingUtilities;

import forge.deck.Deck;
import forge.game.GameType;
import forge.gamemodes.limited.LimitedMatch;
import forge.gui.FThreads;
import forge.gui.SOverlayUtils;
import forge.localinstance.skin.FSkinProp;
import forge.model.FModel;
import forge.toolbox.FLabel;
import forge.toolbox.FOptionPane;
import forge.toolbox.FOverlay;
import forge.toolbox.FPanel;
import forge.toolbox.FSkin;
import forge.util.Localizer;
import net.miginfocom.swing.MigLayout;

/**
 * Runs the rounds of a draft or sealed round robin on the desktop: simulates the AI matches in a background thread
 * behind an overlay that shows their progress, then starts the human's next match.
 */
public final class RoundRobinRunner {
    private RoundRobinRunner() { }

    /** Starts (or resumes) the round robin of {@code humanDeck} from the home screen. Call it from the GUI thread. */
    public static void start(final GameType gameType, final Deck humanDeck) {
        final Localizer localizer = Localizer.getInstance();
        final LimitedMatch limitedMatch = FModel.getLimitedMatch();
        if (!limitedMatch.tryBeginRoundRobinRun()) {
            return; // a round is being simulated already
        }
        boolean running = false;
        try {
            final Boolean resume = limitedMatch.askRoundRobinStart(gameType, humanDeck);
            if (resume == null) {
                return;
            }
            if (limitedMatch.beginRoundRobin(gameType, humanDeck, resume) == null) {
                FOptionPane.showErrorDialog(localizer.getMessage("lblRoundRobinNoOpponents"), localizer.getMessage("lblRoundRobin"));
                return;
            }
            runClaimed(limitedMatch);
            running = true;
        } finally {
            if (!running) {
                limitedMatch.endRoundRobinRun();
            }
        }
    }

    /** Simulates the AI matches before the human's next match, then starts that match. Call it from the GUI thread. */
    public static void runRound(final LimitedMatch limitedMatch) {
        if (limitedMatch.tryBeginRoundRobinRun()) {
            runClaimed(limitedMatch);
        }
    }

    private static void runClaimed(final LimitedMatch limitedMatch) {
        final FLabel lblProgress = showOverlay(Localizer.getInstance().getMessage("lblRoundRobinStarting"));
        FThreads.invokeInBackgroundThread(() -> {
            try {
                limitedMatch.simulateRoundRobinAiMatches(message -> SwingUtilities.invokeLater(() -> lblProgress.setText(message)));
            } catch (final Throwable e) { // whatever happens, the overlay must go and the round go on
                e.printStackTrace();
            } finally {
                SwingUtilities.invokeLater(() -> finishRound(limitedMatch, lblProgress));
            }
        });
    }

    private static void finishRound(final LimitedMatch limitedMatch, final FLabel lblProgress) {
        boolean hosted = false;
        try {
            lblProgress.setText(Localizer.getInstance().getMessage("lblLoadingNewGame"));
            hosted = limitedMatch.hostRoundRobinMatch();
        } catch (final Throwable e) {
            e.printStackTrace();
        } finally {
            limitedMatch.endRoundRobinRun();
            SOverlayUtils.hideOverlay();
        }
        if (!hosted && limitedMatch.getRoundRobin() != null) {
            LimitedMatch.showRoundRobinStandings(limitedMatch.getRoundRobin());
        }
    }

    /** An overlay like the "loading new game" one, without a close button: it goes away when the round starts. */
    private static FLabel showOverlay(final String message) {
        final JPanel overlay = FOverlay.SINGLETON_INSTANCE.getPanel();
        overlay.removeAll();
        overlay.setLayout(null);
        final int pnlW = 640, pnlH = 300, labelHeight = 50, logoSize = pnlH - labelHeight;
        final FPanel pnl = new FPanel();
        pnl.setLayout(new MigLayout("insets 0, gap 0, ax center, wrap"));
        pnl.setBackground(FSkin.getColor(FSkin.Colors.CLR_ACTIVE).alphaColor(191));
        pnl.setBounds(new Rectangle((overlay.getWidth() - pnlW) / 2, (overlay.getHeight() - pnlH) / 2, pnlW, pnlH));
        pnl.add(new FLabel.Builder().icon(FSkin.getIcon(FSkinProp.ICO_LOGO))
                .iconScaleFactor(1d).iconInBackground().build(),
                "w " + logoSize + "px!, h " + logoSize + "px!, align center");
        final FLabel lblProgress = new FLabel.Builder().text(message).fontSize(16).build();
        pnl.add(lblProgress, "w " + (pnlW - 20) + "px!, h " + labelHeight + "px!, align center");
        overlay.add(pnl);
        SOverlayUtils.showOverlay();
        return lblProgress;
    }
}
