package forge.screens.match.views;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import com.badlogic.gdx.Input.Keys;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.utils.Align;

import forge.Forge;
import forge.Graphics;
import forge.assets.FSkinFont;
import forge.assets.TextRenderer;
import forge.card.CardImageRenderer;
import forge.card.CardRenderer;
import forge.card.CardRenderer.CardStackPosition;
import forge.card.CardZoom;
import forge.game.card.CardView;
import forge.gamemodes.match.AffectedCardsGrid;
import forge.toolbox.FButton;
import forge.toolbox.FCardPanel;
import forge.toolbox.FDialog;
import forge.toolbox.FDisplayObject;
import forge.toolbox.FScrollPane;
import forge.toolbox.FTextArea;
import forge.util.Utils;

/**
 * Confirmation showing the host card and, in a grid, every affected card. Only the grid scrolls; the buttons
 * stay in the prompt bar at the bottom. The sheet can be hidden to inspect the field and reopened afterwards.
 * <p>
 * Portrait stacks host, question and grid. Landscape puts the host in a left column, since height is scarce.
 */
public class VAffectedCardsDialog extends FDialog {
    private static final float PADDING = Utils.scale(6);
    private static final float TOGGLE_HEIGHT = Utils.AVG_FINGER_HEIGHT * 0.6f;
    private static final FSkinFont FONT = FSkinFont.get(12);
    private static final Color ID_BACK_COLOR = new Color(0, 0, 0, 0.8f);

    private final CardDisplay host;
    private final Question question;
    private final CardGrid grid;
    private final FButton btnViewField;
    private final int defaultOption;
    private final Consumer<Integer> callback;

    public VAffectedCardsDialog(final CardView hostCard, final List<CardView> affected, final String message,
                                final List<String> options, final int defaultOption0, final Consumer<Integer> callback0) {
        super(hostCard.toString(), 2);
        defaultOption = defaultOption0;
        callback = callback0;

        host = add(new CardDisplay(hostCard, List.of(hostCard)));
        question = add(new Question(Forge.getLocalizer().getMessage("lblAffectedCards", String.valueOf(affected.size())) + "\n" + message));
        grid = add(new CardGrid(affected));
        btnViewField = add(new FButton(Forge.getLocalizer().getMessage("lblViewField"), e -> setPromptHidden(true)));
        btnViewField.setFont(FONT);

        for (int i = 0; i < 2; i++) {
            final int option = i;
            initButton(i, options.get(i), e -> choose(option));
        }
    }

    private void choose(final int option) {
        hide();
        callback.accept(option);
    }

    @Override
    protected float layoutAndGetHeight(final float width, final float maxHeight) {
        final boolean landscape = width > Forge.getScreenHeight();
        final float gridX, gridWidth, headerHeight;
        float y = PADDING;

        if (landscape) {
            final float hostWidth = Math.min(width * 0.24f, (maxHeight - 2 * PADDING) / FCardPanel.ASPECT_RATIO);
            gridX = hostWidth + 2 * PADDING;
            gridWidth = width - gridX - PADDING;
            host.setBounds(PADDING, PADDING, hostWidth, hostWidth * FCardPanel.ASPECT_RATIO);
            headerHeight = host.getHeight() + 2 * PADDING;

            final float buttonWidth = Math.min(gridWidth * 0.3f, Utils.AVG_FINGER_WIDTH * 2.5f);
            btnViewField.setBounds(width - PADDING - buttonWidth, y, buttonWidth, TOGGLE_HEIGHT);
            final float textWidth = gridWidth - buttonWidth - PADDING;
            final float textHeight = question.heightFor(textWidth, maxHeight * 0.3f);
            question.setBounds(gridX, y, textWidth, textHeight);
            y += Math.max(textHeight, TOGGLE_HEIGHT) + PADDING;
        }
        else {
            gridX = 0;
            gridWidth = width;
            final float hostHeight = Math.min(maxHeight * 0.3f, width * 0.4f * FCardPanel.ASPECT_RATIO);
            final float hostWidth = hostHeight / FCardPanel.ASPECT_RATIO;
            host.setBounds((width - hostWidth) / 2, y, hostWidth, hostHeight);
            headerHeight = 0;

            // the button sits in the free space beside the host
            final float buttonWidth = (width - hostWidth) / 2 - 2 * PADDING;
            btnViewField.setBounds(width - PADDING - buttonWidth, y, buttonWidth, TOGGLE_HEIGHT);
            y += hostHeight + PADDING;

            final float textHeight = question.heightFor(width - 2 * PADDING, maxHeight * 0.18f);
            question.setBounds(PADDING, y, width - 2 * PADDING, textHeight);
            y += textHeight + PADDING;
        }

        final float available = Math.max(0, maxHeight - y);
        final float gridHeight = Math.min(available, grid.layoutFor(gridWidth, available).contentHeight);
        grid.setBounds(gridX, y, gridWidth, gridHeight);
        return Math.max(y + gridHeight, headerHeight);
    }

    /* The button that reopens a hidden prompt, just above the swipe bar */
    private float reopenWidth() {
        return Math.min(getWidth() * 0.6f, Utils.AVG_FINGER_WIDTH * 4);
    }

    private float reopenTop() {
        return getHeight() - TOGGLE_HEIGHT - 3 * PADDING;
    }

    @Override
    protected void drawBackground(final Graphics g) {
        if (!isPromptHidden()) { //don't dim the field while it is being viewed
            super.drawBackground(g);
        }
    }

    @Override
    public void drawOverlay(final Graphics g) {
        super.drawOverlay(g);
        if (isPromptHidden()) {
            final float w = reopenWidth();
            final float x = (getWidth() - w) / 2;
            final float y = reopenTop();
            g.fillRect(VPrompt.getBackColor(), x, y, w, TOGGLE_HEIGHT);
            g.drawRect(BORDER_THICKNESS, getBorderColor(), x, y, w, TOGGLE_HEIGHT);
            g.drawText(Forge.getLocalizer().getMessage("lblShowAffectedCards"), FONT, VPrompt.getForeColor(),
                    x, y, w, TOGGLE_HEIGHT, false, Align.center, true);
        }
    }

    @Override
    public boolean tap(final float x, final float y, final int count) {
        if (isPromptHidden() && y >= reopenTop() && Math.abs(x - getWidth() / 2) <= reopenWidth() / 2) {
            setPromptHidden(false);
        }
        return true;
    }

    @Override
    public boolean keyDown(final int keyCode) {
        switch (keyCode) {
        case Keys.ENTER:
        case Keys.SPACE:
        case Keys.BUTTON_A:
            if (!isPromptHidden()) {
                choose(defaultOption);
            }
            return true;
        case Keys.ESCAPE:
        case Keys.BACK:
        case Keys.BUTTON_B:
            if (Forge.endKeyInput()) { return true; }
            if (isPromptHidden()) { //back from viewing the field must not answer the question
                setPromptHidden(false);
            }
            else {
                choose(1);
            }
            return true;
        default:
            return super.keyDown(keyCode);
        }
    }

    /** A card which zooms on tap or long press. Zooming can be swiped through its list. */
    private static final class CardDisplay extends FDisplayObject {
        private final CardView card;
        private final List<CardView> zoomList;

        private CardDisplay(final CardView card0, final List<CardView> zoomList0) {
            card = card0;
            zoomList = zoomList0;
        }

        private boolean zoomCard() {
            CardZoom.show(zoomList, zoomList.indexOf(card), null);
            return true;
        }

        @Override
        public boolean tap(final float x, final float y, final int count) {
            return zoomCard();
        }

        @Override
        public boolean longPress(final float x, final float y) {
            return zoomCard();
        }

        @Override
        public void draw(final Graphics g) {
            // host and grid cards have different sizes: lay the text out once so it looks the same on all of them
            CardImageRenderer.setFixedLayout(true);
            try {
                CardRenderer.drawCard(g, card, 0, 0, getWidth(), getHeight(), CardStackPosition.Top);
            } finally {
                CardImageRenderer.setFixedLayout(false);
            }
            drawId(g);
        }

        /** Copies of a token look identical, so every card carries its ID, in the lower left corner. */
        private void drawId(final Graphics g) {
            final String label = AffectedCardsGrid.idLabel(card);
            if (label.isEmpty()) {
                return;
            }
            final FSkinFont font = FSkinFont.forHeight(getHeight() * 0.09f);
            final float padding = Utils.scale(2);
            final float boxWidth = Math.min(getWidth(), font.getBounds(label).width + 2 * padding);
            final float boxHeight = font.getLineHeight() + padding;
            final float x = getWidth() * 0.05f;
            final float y = getHeight() * 0.975f - boxHeight;
            g.fillRect(ID_BACK_COLOR, x, y, boxWidth, boxHeight);
            g.drawText(label, font, Color.WHITE, x, y, boxWidth, boxHeight, false, Align.center, true);
        }
    }

    /** The question, shrunk to fit its box rather than scrolled. */
    private static final class Question extends FDisplayObject {
        private final String text;
        private final TextRenderer renderer = new TextRenderer(true);

        private Question(final String text0) {
            text = text0;
        }

        private float heightFor(final float width, final float maxHeight) {
            final FTextArea measure = new FTextArea(true, text);
            measure.setFont(FONT);
            return Math.min(maxHeight, measure.getPreferredHeight(width));
        }

        @Override
        public void draw(final Graphics g) {
            renderer.drawText(g, text, FONT, FDialog.getMsgForeColor(), 0, 0, getWidth(), getHeight(),
                    0, getHeight(), true, Align.center, true);
        }
    }

    private static final class CardGrid extends FScrollPane {
        private final List<CardDisplay> displays = new ArrayList<>();

        private CardGrid(final List<CardView> cards) {
            for (final CardView card : cards) {
                displays.add(add(new CardDisplay(card, cards)));
            }
        }

        private AffectedCardsGrid layoutFor(final float width, final float height) {
            //about three columns on a portrait phone, more as the width grows
            return AffectedCardsGrid.of(displays.size(), width, height, Utils.AVG_FINGER_WIDTH * 1.6f,
                    PADDING, FCardPanel.ASPECT_RATIO);
        }

        @Override
        protected ScrollBounds layoutAndGetScrollBounds(final float visibleWidth, final float visibleHeight) {
            final AffectedCardsGrid layout = layoutFor(visibleWidth, visibleHeight);
            for (int i = 0; i < displays.size(); i++) {
                displays.get(i).setBounds(layout.x(i), layout.y(i), layout.cardWidth, layout.cardHeight);
            }
            return new ScrollBounds(visibleWidth, layout.contentHeight);
        }

        @Override
        public boolean fling(final float velocityX, final float velocityY) {
            final boolean scrolled = super.fling(velocityX, velocityY);
            //a vertical swipe on a scrollable grid must never fall through and hide the prompt
            return scrolled || getMaxScrollTop() > 0;
        }
    }
}
