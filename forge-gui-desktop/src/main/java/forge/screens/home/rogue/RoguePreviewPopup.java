package forge.screens.home.rogue;

import forge.gamemodes.rogue.KeywordHint;
import forge.gamemodes.rogue.PreviewReference;
import forge.gamemodes.rogue.PreviewReferenceType;
import forge.gamemodes.rogue.TextHelper;
import forge.gui.CardPicturePanel;
import forge.item.PaperCard;
import forge.toolbox.FLabel;
import forge.toolbox.FSkin;
import forge.toolbox.FTextArea;
import forge.toolbox.FSkin.SkinnedPanel;
import forge.view.arcane.CardPanel;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice.WindowTranslucency;
import java.awt.Insets;
import java.awt.MouseInfo;
import java.awt.Point;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import javax.swing.Box;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JWindow;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/**
 * Shared anchored preview popup for Rogue Commander.
 */
public class RoguePreviewPopup {
    private static final Color KEYWORD_TITLE_COLOR = new Color(0xEE, 0x8C, 0xDD);
    private static final int CARD_PREVIEW_WIDTH = 220;
    private static final int CARD_PREVIEW_HEIGHT = Math.round(CARD_PREVIEW_WIDTH * CardPanel.ASPECT_RATIO);
    private static final int KEYWORD_PREVIEW_WIDTH = 220;
    private static final int KEYWORD_PREVIEW_MIN_HEIGHT = 120;
    private static final int KEYWORD_TITLE_TOP = 10;
    private static final int KEYWORD_SIDE_PADDING = 12;
    private static final int KEYWORD_BODY_TOP = 14;
    private static final int KEYWORD_BODY_BOTTOM = 12;
    private static final int PREVIEW_GAP = 8;
    private static final int HIDE_DELAY_MS = 180;
    private static final int ZOOM_WATCH_DELAY_MS = 120;

    private final PreviewClusterPanel previewPanel = new PreviewClusterPanel();
    private final Timer hideTimer = new Timer(HIDE_DELAY_MS, e -> hideNow());
    private final Timer zoomWatchTimer = new Timer(ZOOM_WATCH_DELAY_MS, e -> handleZoomWatch());
    private final List<CardPreviewPanel> currentCardPanels = new ArrayList<>();
    private JWindow popup;
    private CardUtil zoomUtil;
    private CardUtil watchedZoom;
    private Window zoomWindow;
    private JComponent activeSourceComponent;
    private boolean hoveringSource;
    private boolean hoveringPreview;

    public RoguePreviewPopup() {
        previewPanel.setOpaque(false);
        previewPanel.setBackground(new Color(0, 0, 0, 0));
        registerHoverTracking(previewPanel);

        hideTimer.setRepeats(false);
        zoomWatchTimer.setRepeats(true);
    }

    public void attachTo(JComponent component, List<PreviewReference> references) {
        List<ResolvedPreviewItem> previewItems = resolvePreviewItems(references);
        if (component == null || previewItems.isEmpty()) {
            return;
        }

        PaperCard primaryCard = previewItems.stream()
                .filter(ResolvedPreviewItem::isCard)
                .map(ResolvedPreviewItem::card)
                .findFirst()
                .orElse(null);

        attachHover(component, () -> previewItems);
        component.addMouseWheelListener(e -> handleWheel(component, primaryCard, e.getWheelRotation()));
    }

    void attachCards(JComponent component, Supplier<List<PaperCard>> cards) {
        attachHover(component, () -> cards.get().stream().map(ResolvedPreviewItem::forCard).toList());
    }

    private void attachHover(JComponent component, Supplier<List<ResolvedPreviewItem>> items) {
        component.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent e) {
                if (!component.isShowing() || isZoomActive()) {
                    return;
                }
                List<ResolvedPreviewItem> previewItems = items.get();
                if (previewItems.isEmpty()) {
                    hide();
                    return;
                }
                hoveringSource = true;
                show(component, previewItems);
            }

            @Override
            public void mouseExited(MouseEvent e) {
                if (activeSourceComponent == component) {
                    hoveringSource = false;
                    scheduleHide();
                }
            }
        });
    }

    public void hide() {
        hoveringSource = false;
        hoveringPreview = false;
        cancelHide();
        hideNow();
    }

    private void show(JComponent component, List<ResolvedPreviewItem> previewItems) {
        cancelHide();
        hideNow();
        activeSourceComponent = component;

        Point anchor = component.getLocationOnScreen();
        GraphicsConfiguration gc = component.getGraphicsConfiguration();
        Insets insets = Toolkit.getDefaultToolkit().getScreenInsets(gc);

        int screenLeft = gc.getBounds().x + insets.left;
        int screenTop = gc.getBounds().y + insets.top;
        int screenRight = gc.getBounds().x + gc.getBounds().width - insets.right;
        int screenBottom = gc.getBounds().y + gc.getBounds().height - insets.bottom;

        int rightX = anchor.x + component.getWidth() + PREVIEW_GAP;
        int leftEdge = anchor.x - PREVIEW_GAP;
        int rightSpace = Math.max(0, screenRight - rightX);
        int leftSpace = Math.max(0, leftEdge - screenLeft);
        List<JComponent> panels = createPreviewPanels(previewItems);
        boolean showOnLeft = rightSpace < calculateWidth(panels) && leftSpace > rightSpace;
        buildPreviewPanels(panels, showOnLeft ? leftSpace : rightSpace);
        if (previewPanel.getComponentCount() == 0) {
            return;
        }

        Dimension size = previewPanel.getPreferredSize();
        int x = showOnLeft ? leftEdge - size.width : rightX;
        int y = anchor.y + (component.getHeight() - size.height) / 2;
        if (y + size.height > screenBottom) {
            y = Math.max(screenTop, screenBottom - size.height);
        }
        if (y < screenTop) {
            y = screenTop;
        }

        boolean translucent = gc.getDevice().isWindowTranslucencySupported(WindowTranslucency.PERPIXEL_TRANSLUCENT);
        previewPanel.setOpaque(!translucent);
        previewPanel.setBackground(translucent ? new Color(0, 0, 0, 0)
                : FSkin.getColor(FSkin.Colors.CLR_THEME2).getColor());

        popup = new JWindow(SwingUtilities.getWindowAncestor(component), gc);
        popup.setType(Window.Type.POPUP);
        popup.setFocusableWindowState(false);
        popup.setBackground(previewPanel.getBackground());
        popup.setContentPane(previewPanel);
        popup.getGlassPane().addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (watchedZoom != null) {
                    watchedZoom.closeZoom();
                }
            }
        });
        popup.getGlassPane().addMouseWheelListener(e -> {
            if (e.getWheelRotation() > 0 && watchedZoom != null) {
                watchedZoom.closeZoom();
            }
        });
        popup.pack();
        popup.setLocation(x, y);
        popup.setVisible(true);
    }

    private void buildPreviewPanels(List<JComponent> panels, int availableWidth) {
        previewPanel.removeAll();
        currentCardPanels.clear();

        List<JComponent> visiblePanels = capPreviewPanels(panels, availableWidth);

        boolean firstItem = true;
        for (JComponent panel : visiblePanels) {
            if (!firstItem) {
                previewPanel.add(Box.createHorizontalStrut(PREVIEW_GAP));
            }

            if (panel instanceof CardPreviewPanel cardPreviewPanel) {
                currentCardPanels.add(cardPreviewPanel);
            }
            previewPanel.add(panel);
            firstItem = false;
        }

        previewPanel.revalidate();
        previewPanel.repaint();
    }

    private void ensureZoomUtil(JComponent component) {
        Window window = SwingUtilities.getWindowAncestor(component);
        if (window == null || window == zoomWindow) {
            return;
        }

        zoomWindow = window;
        zoomUtil = new CardUtil(window);
        zoomUtil.setupZoomOverlay();
    }

    private void handleWheel(JComponent component, PaperCard previewCard, int wheelRotation) {
        if (previewCard == null) {
            return;
        }

        // Preview panels can live in a separate heavyweight popup, but the zoom overlay
        // must remain attached to the dialog containing the originating component.
        ensureZoomUtil(activeSourceComponent == null ? component : activeSourceComponent);
        if (zoomUtil == null) {
            return;
        }

        if (wheelRotation < 0) {
            zoomUtil.showZoom(previewCard);
            hideDuringZoom(zoomUtil);
        } else if (wheelRotation > 0 && zoomUtil.isZooming()) {
            zoomUtil.closeZoom();
        }
    }

    void hideDuringZoom(CardUtil zoom) {
        if (popup == null || !zoom.isZooming()) {
            return;
        }

        watchedZoom = zoom;
        hideTimer.stop();
        zoomWatchTimer.start();

        if (popup.getGraphicsConfiguration().getDevice()
                .isWindowTranslucencySupported(WindowTranslucency.TRANSLUCENT)) {
            // Zero opacity can disable mouse event handling on some platforms.
            popup.setOpacity(0.01f);
        }
        popup.getGlassPane().setVisible(true);
    }

    private void scheduleHide() {
        if (zoomWatchTimer.isRunning()) {
            return;
        }

        refreshHoverStateFromPointer();
        if (!hoveringSource && !hoveringPreview) {
            hideTimer.restart();
        }
    }

    private void cancelHide() {
        if (hideTimer.isRunning()) {
            hideTimer.stop();
        }
        if (zoomWatchTimer.isRunning()) {
            zoomWatchTimer.stop();
        }
        watchedZoom = null;
    }

    private void hideNow() {
        if (popup != null) {
            popup.dispose();
            popup = null;
        }
        activeSourceComponent = null;
        currentCardPanels.clear();
        previewPanel.removeAll();
        previewPanel.revalidate();
        previewPanel.repaint();
    }

    private void handleZoomWatch() {
        if (isZoomActive()) {
            return;
        }

        zoomWatchTimer.stop();
        watchedZoom = null;
        if (popup != null && activeSourceComponent != null
                && activeSourceComponent.isShowing()) {
            popup.getGlassPane().setVisible(false);
            if (popup.getOpacity() < 1.0f) {
                popup.setOpacity(1.0f);
            }
            scheduleHide();
        } else {
            hideNow();
        }
    }

    private boolean isZoomActive() {
        CardUtil currentZoom = watchedZoom == null ? zoomUtil : watchedZoom;
        return currentZoom != null && currentZoom.isZooming();
    }

    private void refreshHoverStateFromPointer() {
        hoveringSource = isPointerOver(activeSourceComponent);
        hoveringPreview = isPointerOver(previewPanel);
        currentCardPanels.forEach(panel -> panel.setHovered(isPointerOver(panel)));
    }

    private static boolean isPointerOver(JComponent component) {
        if (component == null || !component.isShowing()) {
            return false;
        }

        Point pointer = MouseInfo.getPointerInfo() == null ? null : MouseInfo.getPointerInfo().getLocation();
        if (pointer == null) {
            return false;
        }

        Point localPoint = new Point(pointer);
        SwingUtilities.convertPointFromScreen(localPoint, component);
        return component.contains(localPoint);
    }

    private List<JComponent> createPreviewPanels(List<ResolvedPreviewItem> previewItems) {
        List<JComponent> panels = new ArrayList<>(previewItems.size());
        for (ResolvedPreviewItem item : previewItems) {
            if (item.isCard()) {
                panels.add(new CardPreviewPanel(item.card()));
            } else if (item.isKeyword()) {
                panels.add(new KeywordPreviewPanel(item.keywordHint()));
            }
        }
        return panels;
    }

    private List<JComponent> capPreviewPanels(List<JComponent> panels, int availableWidth) {
        if (panels.isEmpty()) {
            return List.of();
        }

        if (availableWidth <= 0) {
            return List.of();
        }

        if (calculateWidth(panels) <= availableWidth) {
            return panels;
        }

        List<JComponent> visiblePanels = new ArrayList<>();
        for (JComponent panel : panels) {
            List<JComponent> candidatePanels = new ArrayList<>(visiblePanels);
            candidatePanels.add(panel);
            if (calculateWidth(candidatePanels) <= availableWidth) {
                visiblePanels.add(panel);
            } else {
                break;
            }
        }
        return visiblePanels;
    }

    private int calculateWidth(List<JComponent> panels) {
        int width = 0;
        boolean firstItem = true;
        for (JComponent panel : panels) {
            if (!firstItem) {
                width += PREVIEW_GAP;
            }
            width += panel.getPreferredSize().width;
            firstItem = false;
        }
        return width;
    }

    private List<ResolvedPreviewItem> resolvePreviewItems(List<PreviewReference> references) {
        if (references == null || references.isEmpty()) {
            return List.of();
        }

        List<ResolvedPreviewItem> cardItems = new ArrayList<>();
        List<ResolvedPreviewItem> keywordItems = new ArrayList<>();
        for (PreviewReference reference : references) {
            if (reference.type() == PreviewReferenceType.CARD) {
                PaperCard card = TextHelper.resolveCard(reference.token());
                if (card != null) {
                    cardItems.add(ResolvedPreviewItem.forCard(card));
                }
            } else if (reference.type() == PreviewReferenceType.KEYWORD) {
                KeywordHint hint = KeywordHint.fromToken(reference.token());
                if (hint != null) {
                    keywordItems.add(ResolvedPreviewItem.forKeyword(hint));
                }
            }
        }

        List<ResolvedPreviewItem> items = new ArrayList<>(cardItems.size() + keywordItems.size());
        items.addAll(cardItems);
        items.addAll(keywordItems);
        return items;
    }

    private void registerHoverTracking(JComponent component) {
        component.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent e) {
                SwingUtilities.invokeLater(() -> {
                    refreshHoverStateFromPointer();
                    hideTimer.stop();
                });
            }

            @Override
            public void mouseExited(MouseEvent e) {
                SwingUtilities.invokeLater(() -> {
                    refreshHoverStateFromPointer();
                    scheduleHide();
                });
            }
        });
    }

    private record ResolvedPreviewItem(PaperCard card, KeywordHint keywordHint) {
        private static ResolvedPreviewItem forCard(PaperCard card) {
            return new ResolvedPreviewItem(card, null);
        }

        private static ResolvedPreviewItem forKeyword(KeywordHint keywordHint) {
            return new ResolvedPreviewItem(null, keywordHint);
        }

        private boolean isCard() {
            return card != null;
        }

        private boolean isKeyword() {
            return keywordHint != null;
        }
    }

    private static class PreviewClusterPanel extends SkinnedPanel {
        private PreviewClusterPanel() {
            super(new FlowLayout(FlowLayout.LEFT, 0, 0));
            setOpaque(false);
            setBackground(new Color(0, 0, 0, 0));
        }

        @Override
        protected void paintComponent(Graphics g) {
            if (!isOpaque()) {
                Graphics2D g2d = (Graphics2D) g.create();
                g2d.setComposite(AlphaComposite.Clear);
                g2d.fillRect(0, 0, getWidth(), getHeight());
                g2d.dispose();
            }
            super.paintComponent(g);
        }
    }

    private class CardPreviewPanel extends SkinnedPanel {
        private final PaperCard card;
      private boolean hovered;

        private CardPreviewPanel(PaperCard card) {
            super(new BorderLayout());
            this.card = card;

            setOpaque(true);
            setBackground(FSkin.getColor(FSkin.Colors.CLR_THEME2));
            setBorder(new FSkin.LineSkinBorder(FSkin.getColor(FSkin.Colors.CLR_BORDERS)));
            setPreferredSize(new Dimension(CARD_PREVIEW_WIDTH, CARD_PREVIEW_HEIGHT));

          CardPicturePanel picturePanel = new CardPicturePanel();
          picturePanel.setOpaque(false);
            picturePanel.setPreferredSize(new Dimension(CARD_PREVIEW_WIDTH, CARD_PREVIEW_HEIGHT));
            picturePanel.setItem(card);
            add(picturePanel, BorderLayout.CENTER);

            registerHoverTracking(this);
            registerHoverTracking(picturePanel);
            addMouseWheelListener(e -> handleWheel(this, this.card, e.getWheelRotation()));
            picturePanel.addMouseWheelListener(e -> handleWheel(this, this.card, e.getWheelRotation()));
        }

        private void setHovered(boolean hovered) {
            this.hovered = hovered;
            repaint();
        }

        @Override
        public void paint(Graphics g) {
            super.paint(g);
            if (!hovered) {
                return;
            }

            Graphics2D g2d = (Graphics2D) g.create();
            g2d.setColor(new Color(255, 215, 0));
            g2d.setStroke(new BasicStroke(4));
            g2d.drawRect(3, 3, getWidth() - 6, getHeight() - 6);
            g2d.dispose();
        }
    }

    private class KeywordPreviewPanel extends SkinnedPanel {
        private KeywordPreviewPanel(KeywordHint hint) {
            super(new BorderLayout());
            setOpaque(true);
            setBackground(FSkin.getColor(FSkin.Colors.CLR_THEME2));
            setBorder(new FSkin.LineSkinBorder(FSkin.getColor(FSkin.Colors.CLR_BORDERS)));

            FLabel title = new FLabel.Builder()
                    .text(hint.getTitle())
                    .fontSize(16)
                    .fontStyle(Font.BOLD)
                    .fontAlign(SwingConstants.LEFT)
                    .build();
            title.setForeground(KEYWORD_TITLE_COLOR);
            title.setBorder(BorderFactory.createEmptyBorder(KEYWORD_TITLE_TOP, KEYWORD_SIDE_PADDING, 0, KEYWORD_SIDE_PADDING));

            FTextArea body = new PreviewTextArea(hint.getHintText());
            body.setFont(body.getFont().deriveFont(13.5f));
            body.setBorder(BorderFactory.createEmptyBorder(KEYWORD_BODY_TOP, KEYWORD_SIDE_PADDING, KEYWORD_BODY_BOTTOM, KEYWORD_SIDE_PADDING));

            int contentWidth = KEYWORD_PREVIEW_WIDTH - (KEYWORD_SIDE_PADDING * 2);
            body.setSize(new Dimension(contentWidth, Short.MAX_VALUE));

            int preferredHeight = title.getPreferredSize().height + body.getPreferredSize().height;
            setPreferredSize(new Dimension(KEYWORD_PREVIEW_WIDTH, Math.max(KEYWORD_PREVIEW_MIN_HEIGHT, preferredHeight)));

            add(title, BorderLayout.NORTH);
            add(body, BorderLayout.CENTER);

            registerHoverTracking(this);
            registerHoverTracking(title);
            registerHoverTracking(body);
        }
    }

    @SuppressWarnings("serial")
    private static class PreviewTextArea extends FTextArea {
        private PreviewTextArea(String text) {
            super(text);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2d = (Graphics2D) g.create();
            g2d.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2d.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g2d.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            super.paintComponent(g2d);
            g2d.dispose();
        }
    }
}
