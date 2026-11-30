package forge.screens.match;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

import javax.swing.JEditorPane;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.Scrollable;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingConstants;
import javax.swing.text.StyleConstants;

import forge.CachedCardImage;
import forge.game.card.CardView;
import forge.game.player.PlayerView;
import forge.gamemodes.match.AffectedCardsGrid;
import forge.toolbox.FButton;
import forge.toolbox.FScrollPane;
import forge.toolbox.FSkin;
import forge.toolbox.FTextPane;
import forge.util.Localizer;
import forge.view.FDialog;

/**
 * Shows the host card and, in a grid, every card affected by a pending confirmation. Only the grid scrolls.
 * The player opens it from the prompt panel. It is not modal: hiding it (View Field, Escape or the close button)
 * leaves the match usable for inspection, and the prompt panel can open it again. Its buttons answer the same input as the prompt panel buttons.
 */
@SuppressWarnings("serial")
class AffectedCardsDialog extends FDialog {
    private static final double CARD_ASPECT = 3.5 / 2.5;
    private static final int GAP = 8;
    private static final int BUTTON_HEIGHT = 28;
    private static final int MIN_CARD_WIDTH = 120;

    AffectedCardsDialog(final CMatchUI matchUI, final CardView hostCard, final List<CardView> affected,
                        final String message, final String yesText, final String noText,
                        final Runnable onYes, final Runnable onNo) {
        super(false, true, "0");
        final Localizer localizer = Localizer.getInstance();
        setTitle(hostCard + " - " + localizer.getMessage("lblAffectedCards", String.valueOf(affected.size())));

        final CardThumb host = new CardThumb(matchUI, hostCard);

        final FTextPane question = new FTextPane();
        question.setContentType("text/html");
        question.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, Boolean.TRUE);
        question.setText(FSkin.encodeSymbols(message, false).replace("\n", "<br>"));
        question.setFont(FSkin.getFont(14));
        question.setTextAlignment(StyleConstants.ALIGN_CENTER);
        question.setToolTipText(message);

        final CardGridPanel grid = new CardGridPanel(matchUI, affected);
        final FScrollPane scroller = new FScrollPane(grid, true,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroller.getVerticalScrollBar().setUnitIncrement(24);

        final FButton btnYes = new FButton(yesText);
        btnYes.addActionListener(e -> onYes.run());
        final FButton btnNo = new FButton(noText);
        btnNo.addActionListener(e -> onNo.run());
        final FButton btnViewField = new FButton(localizer.getMessage("lblViewField"));
        btnViewField.addActionListener(e -> setVisible(false));

        // A wide window keeps the host in a left column; a tall one stacks it above the grid
        final JPanel body = new JPanel(null) {
            @Override
            public void doLayout() {
                final int w = getWidth(), h = getHeight();
                final int buttonTop = h - BUTTON_HEIGHT - GAP;
                final boolean wide = w >= h;
                final int hostWidth = (int) Math.max(1, wide
                        ? Math.min(w * 0.28, (buttonTop - 2 * GAP) / CARD_ASPECT)
                        : Math.min(w * 0.5, h * 0.3 / CARD_ASPECT));
                final int hostHeight = (int) (hostWidth * CARD_ASPECT);
                host.setBounds(wide ? GAP : (w - hostWidth) / 2, GAP, hostWidth, hostHeight);

                final int left = wide ? hostWidth + 2 * GAP : GAP;
                final int top = wide ? GAP : hostHeight + 2 * GAP;
                final int questionHeight = Math.max(40, h / 8);
                question.setBounds(left, top, w - left - GAP, questionHeight);
                final int gridTop = top + questionHeight + GAP;
                scroller.setBounds(left, gridTop, w - left - GAP, Math.max(0, buttonTop - GAP - gridTop));

                final int buttonWidth = Math.min(160, (w - 4 * GAP) / 3);
                int x = (w - 3 * buttonWidth - 2 * GAP) / 2;
                for (final FButton button : new FButton[] {btnYes, btnNo, btnViewField}) {
                    button.setBounds(x, buttonTop, buttonWidth, BUTTON_HEIGHT);
                    x += buttonWidth + GAP;
                }
            }
        };
        body.setOpaque(false);
        body.add(host);
        body.add(question);
        body.add(scroller);
        body.add(btnYes);
        body.add(btnNo);
        body.add(btnViewField);
        add(body, "w 100%!, h 100%!");

        final Dimension parent = JOptionPane.getRootFrame().getSize();
        setMinimumSize(new Dimension(360, 360));
        setSize(Math.max(360, Math.min(900, parent.width * 3 / 4)), Math.max(360, Math.min(640, parent.height * 3 / 4)));
        setDefaultFocus(btnYes);
    }

    /** A card image fitted to the component; hovering it shows the card in the detail panels. */
    private static final class CardThumb extends JPanel {
        private final CMatchUI matchUI;
        private final CardView card;
        private Dimension requested;

        private CardThumb(final CMatchUI matchUI0, final CardView card0) {
            matchUI = matchUI0;
            card = card0;
            setOpaque(false);
            setToolTipText(card.toString());
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(final MouseEvent e) {
                    matchUI.setCard(card);
                }
            });
        }

        @Override
        protected void paintComponent(final Graphics g) {
            super.paintComponent(g);
            final int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            final Iterable<PlayerView> viewers = matchUI.getLocalPlayers();
            if (!getSize().equals(requested)) { //fetches the image if it isn't downloaded yet
                requested = getSize();
                new CachedCardImage(card, viewers, w, h) {
                    @Override
                    public void onImageFetched() {
                        repaint();
                    }
                };
            }
            final BufferedImage image = forge.ImageCache.getImage(card, viewers, w, h);
            if (image != null) {
                final Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g2.drawImage(image, 0, 0, w, h, null);
                g2.dispose();
            }
            paintId(g, w, h);
        }

        /** Copies of a token look identical, so every card carries its ID, in the lower left corner. */
        private void paintId(final Graphics g, final int w, final int h) {
            final String label = AffectedCardsGrid.idLabel(card);
            if (label.isEmpty()) {
                return;
            }
            final Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setFont(g2.getFont().deriveFont(Font.BOLD, Math.max(11f, w / 10f)));
            final FontMetrics metrics = g2.getFontMetrics();
            final int boxWidth = metrics.stringWidth(label) + 8;
            final int boxHeight = metrics.getHeight() + 2;
            final int x = Math.max(2, w / 20);
            final int y = h - boxHeight - Math.max(2, h / 40);
            g2.setColor(new Color(0, 0, 0, 210));
            g2.fillRoundRect(x, y, boxWidth, boxHeight, 6, 6);
            g2.setColor(Color.WHITE);
            g2.drawString(label, x + 4, y + 1 + metrics.getAscent());
            g2.dispose();
        }
    }

    private static final class CardGridPanel extends JPanel implements Scrollable {
        private final List<CardThumb> thumbs = new ArrayList<>();

        private CardGridPanel(final CMatchUI matchUI, final List<CardView> cards) {
            super(null);
            setOpaque(false);
            for (final CardView card : cards) {
                final CardThumb thumb = new CardThumb(matchUI, card);
                thumbs.add(thumb);
                add(thumb);
            }
        }

        private AffectedCardsGrid layoutFor(final int width) {
            final int viewportHeight = getParent() == null ? 0 : getParent().getHeight();
            return AffectedCardsGrid.of(thumbs.size(), width, viewportHeight, MIN_CARD_WIDTH, GAP, (float) CARD_ASPECT);
        }

        @Override
        public void doLayout() {
            final AffectedCardsGrid layout = layoutFor(getWidth());
            for (int i = 0; i < thumbs.size(); i++) {
                thumbs.get(i).setBounds((int) layout.x(i), (int) layout.y(i),
                        (int) layout.cardWidth, (int) layout.cardHeight);
            }
        }

        @Override
        public Dimension getPreferredSize() {
            final int width = getParent() == null || getParent().getWidth() <= 0 ? 480 : getParent().getWidth();
            return new Dimension(width, (int) layoutFor(width).contentHeight);
        }

        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(final Rectangle visible, final int orientation, final int direction) {
            return 24;
        }

        @Override
        public int getScrollableBlockIncrement(final Rectangle visible, final int orientation, final int direction) {
            return orientation == SwingConstants.VERTICAL ? visible.height : visible.width;
        }

        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        @Override
        public boolean getScrollableTracksViewportHeight() {
            return false;
        }
    }
}
