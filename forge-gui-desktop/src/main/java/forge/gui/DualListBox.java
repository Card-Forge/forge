package forge.gui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FontMetrics;
import java.awt.GridLayout;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;

import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.ListCellRenderer;
import javax.swing.ListModel;
import javax.swing.SwingUtilities;
import javax.swing.event.ListDataEvent;
import javax.swing.event.ListDataListener;

import forge.Singletons;
import forge.game.card.Card;
import forge.game.card.CardView;
import forge.game.card.CardView.CardStateView;
import forge.game.spellability.SpellAbilityView;
import forge.game.trigger.WrappedAbility;
import forge.item.IPaperCard;
import forge.item.PaperCard;
import forge.screens.match.CMatchUI;
import forge.toolbox.FButton;
import forge.toolbox.FCheckBox;
import forge.toolbox.FLabel;
import forge.toolbox.FList;
import forge.toolbox.FPanel;
import forge.toolbox.FScrollPane;
import forge.util.CardTranslation;
import forge.util.Localizer;
import forge.view.FDialog;

// An input box for handling the order of choices.
// Left box has the original choices
// Right box has the final order
// Top string will be like Top of the Stack or Top of the Library
// Bottom string will be like Bottom of the Stack or Bottom of the Library
// Single Arrows in between left box and right box for ordering
// Multi Arrows for moving everything in order
// Up/down arrows on the right of the right box for swapping
// Single ok button, disabled until left box has specified number of items remaining

@SuppressWarnings("serial")
public class DualListBox<T> extends FDialog {
    private final FList<T> sourceList;
    private final UnsortedListModel<T> sourceListModel;

    private final FList<T> destList;
    private final UnsortedListModel<T> destListModel;

    private final FButton addButton;
    private final FButton addAllButton;
    private final FButton removeButton;
    private final FButton removeAllButton;
    private final FButton okButton;
    private final FButton autoButton;
    private final FCheckBox rememberDecisionCheckBox;

    private final FLabel orderedLabel;
    private final FLabel selectOrder;

    private final int targetRemainingSourcesMin;
    private final int targetRemainingSourcesMax;

    private boolean sideboardingMode = false;
    private boolean showCard = true;

    private final CMatchUI matchUI;

    public DualListBox(final int remainingSourcesMin, final int remainingSourcesMax, final List<T> sourceElements, final List<T> destElements, final CMatchUI matchUI) {
        this.matchUI = matchUI;

        targetRemainingSourcesMin = remainingSourcesMin;
        targetRemainingSourcesMax = remainingSourcesMax;
        sourceListModel = new UnsortedListModel<>();
        sourceList = new FList<>(sourceListModel);
        destListModel = new UnsortedListModel<>();
        destList = new FList<>(destListModel);
        useViewerAwareLabels(sourceList);
        useViewerAwareLabels(destList);

        final Runnable onAdd = new Runnable() {
            @SuppressWarnings("unchecked")
            @Override
            public void run() {
                if (!addButton.isEnabled()) { return; }

                List<T> selected = new ArrayList<>();
                for (Object item : sourceList.getSelectedValuesList()) {
                    selected.add((T)item);
                }
                addDestinationElements(selected);
                clearSourceSelected();
                sourceList.validate();
                _setButtonState();
            }
        };

        final Runnable onRemove = new Runnable() {
            @SuppressWarnings("unchecked")
            @Override
            public void run() {
                if (!removeButton.isEnabled()) { return; }

                List<T> selected = new ArrayList<>();
                for (Object item : destList.getSelectedValuesList()) {
                    selected.add((T)item);
                }
                clearDestinationSelected();
                addSourceElements(selected);
                _setButtonState();
            }
        };

        sourceList.addKeyListener(new KeyAdapter() {
            @Override public void keyPressed(final KeyEvent e) {
                _handleListKey(e, onAdd, destList);
            }
        });
        sourceList.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                if (MouseEvent.BUTTON1 == e.getButton() && 2 == e.getClickCount()) { onAdd.run(); }
            }
        });

        destList.addKeyListener(new KeyAdapter() {
            @Override public void keyPressed(final KeyEvent e) {
                _handleListKey(e, onRemove, sourceList);
            }
        });
        destList.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                if (MouseEvent.BUTTON1 == e.getButton() && 2 == e.getClickCount()) { onRemove.run(); }
            }
        });

        // Dual List control buttons
        addButton = new FButton(">");
        addButton.addActionListener(e -> onAdd.run());
        addAllButton = new FButton(">>");
        addAllButton.addActionListener(e -> _addAll());
        removeButton = new FButton("<");
        removeButton.addActionListener(e -> onRemove.run());
        removeAllButton = new FButton("<<");
        removeAllButton.addActionListener(e -> _removeAll());

        // Dual List Complete Buttons
        okButton = new FButton(Localizer.getInstance().getMessage("lblOK"));
        okButton.addActionListener(e -> _finish());
        autoButton = new FButton(Localizer.getInstance().getMessage("lblAuto"));
        autoButton.addActionListener(e -> { _addAll(); _finish(); });

        rememberDecisionCheckBox = new FCheckBox(Localizer.getInstance().getMessage("lblAlwaysUseThisOrder"));
        rememberDecisionCheckBox.setToolTipText(Localizer.getInstance().getMessage("lblAlwaysUseThisOrderTooltip"));
        rememberDecisionCheckBox.setVisible(false);
        rememberDecisionCheckBox.setSelected(true);

        final FPanel leftPanel = new FPanel(new BorderLayout());
        selectOrder = new FLabel.Builder().text(Localizer.getInstance().getMessage("lblSelectOrder") + ":").build();
        leftPanel.add(selectOrder, BorderLayout.NORTH);
        leftPanel.add(new FScrollPane(sourceList, true), BorderLayout.CENTER);
        leftPanel.add(okButton, BorderLayout.SOUTH);

        final FPanel centerPanel = new FPanel(new GridLayout(6, 1));
        centerPanel.setBorderToggle(false);
        final JPanel emptyPanel = new JPanel();
        emptyPanel.setOpaque(false);
        centerPanel.add(emptyPanel); // empty panel to take up the first slot
        centerPanel.add(addButton);
        centerPanel.add(addAllButton);
        centerPanel.add(removeButton);
        centerPanel.add(removeAllButton);

        orderedLabel = new FLabel.Builder().build();

        final FPanel rightPanel = new FPanel(new BorderLayout());
        rightPanel.add(orderedLabel, BorderLayout.NORTH);
        rightPanel.add(new FScrollPane(destList, true), BorderLayout.CENTER);
        rightPanel.add(autoButton, BorderLayout.SOUTH);

        _addListListeners(sourceList);
        _addListListeners(destList);

        if (destElements != null && !destElements.isEmpty()) {
            addDestinationElements(destElements);

            SwingUtilities.invokeLater(() -> destList.setSelectedIndex(0));
        }

        if (sourceElements != null && !sourceElements.isEmpty()) {
            addSourceElements(sourceElements);

            SwingUtilities.invokeLater(() -> sourceList.setSelectedIndex(0));
        }

        int columnWidth = getColumnWidth();
        String listConstraints = "w " + columnWidth + ", h 300";
        add(leftPanel, listConstraints);
        add(centerPanel, "w 100, h 300");
        add(rightPanel, listConstraints);
        add(rememberDecisionCheckBox, "newline, span 3, growx, gaptop 5, hidemode 3");

        _setButtonState();

        if (remainingSourcesMin <= sourceElements.size() && remainingSourcesMax >= sourceElements.size()) {
            //ensure OK button gets initial focus if remainingSources matches source list count
            SwingUtilities.invokeLater(okButton::requestFocusInWindow);
        } else if (autoButton.isEnabled()) {
            //when only the order is left to choose, let Space accept the default order
            SwingUtilities.invokeLater(autoButton::requestFocusInWindow);
        }
    }

    /**
     * A face-down card the local player may look at (e.g. exiled by Scroll Rack) would otherwise be
     * listed as "Face-down card", leaving nothing to choose by.
     */
    private String labelOf(final Object item) {
        if (item instanceof CardView cv && cv.isFaceDown() && matchUI != null && matchUI.mayFlip(cv)) {
            final CardStateView realState = cv.getAlternateState();
            if (realState != null && !realState.getName().isEmpty()) {
                return Localizer.getInstance().getMessage("lblViewableFaceDownCard",
                        CardTranslation.getTranslatedName(realState.getName()), String.valueOf(cv.getHiddenId()));
            }
        }
        return String.valueOf(item);
    }

    private void useViewerAwareLabels(final FList<T> list) {
        final ListCellRenderer<? super T> baseRenderer = list.getCellRenderer();
        list.setCellRenderer((lst, value, index, isSelected, cellHasFocus) -> {
            final Component c = baseRenderer.getListCellRendererComponent(lst, value, index, isSelected, cellHasFocus);
            if (c instanceof JLabel label && value instanceof CardView) {
                label.setText(labelOf(value));
            }
            return c;
        });
    }

    private int getMaxElementWidth(UnsortedListModel<T> model) {
        final FontMetrics metrics = this.getFontMetrics(this.getFont());
        int width = 0;
        for (int i = 0; i < model.getSize(); i++) {
            final int itemWidth = metrics.stringWidth(labelOf(model.getElementAt(i)));
            if (itemWidth > width) {
                width = itemWidth;
            }
        }
        return width;
    }

    private int getColumnWidth() {
        int width = 0;
        int srcWidth = getMaxElementWidth(this.sourceListModel);
        if (srcWidth > width) {
            width = srcWidth;
        }
        int dstWidth = getMaxElementWidth(this.destListModel);
        if (dstWidth > width) {
            width = dstWidth;
        }
        final int minWidth = 250;
        if (width < minWidth) {
            width = minWidth;
        }
        final int maxWidth = (Singletons.getView().getFrame().getWidth()/2) - 100;
        if (width > maxWidth) {
            width = maxWidth;
        }
        return width;
    }

    public void setSecondColumnLabelText(String label) {
        orderedLabel.setText(label);
    }

    public void setSideboardMode(boolean isSideboardMode) {
        sideboardingMode = isSideboardMode;
        if (sideboardingMode) {
            addAllButton.setVisible(false);
            removeAllButton.setVisible(false);
            autoButton.setEnabled(false);
            selectOrder.setText(Localizer.getInstance().getMessage("lblSideboard") + String.format(" (%d):", sourceListModel.getSize()));
            orderedLabel.setText(Localizer.getInstance().getMessage("ttMain") + String.format(" (%d):", destListModel.getSize()));
        }
    }

    public void setRememberDecisionVisible(final boolean visible) {
        rememberDecisionCheckBox.setVisible(visible);
    }

    public boolean isRememberDecisionSelected() {
        return rememberDecisionCheckBox.isSelected();
    }

    private void _handleListKey(KeyEvent e, Runnable onSpace, FList<T> arrowFocusTarget) {
        switch (e.getKeyCode()) {
        case KeyEvent.VK_SPACE:
            onSpace.run();
            break;

        case KeyEvent.VK_LEFT:
        case KeyEvent.VK_RIGHT:
            arrowFocusTarget.requestFocusInWindow();
            break;

        case KeyEvent.VK_ENTER:
            if (okButton.isEnabled()) {
                okButton.doClick();
            }
            else if (autoButton.isEnabled()) {
                autoButton.doClick();
            }
            break;

        default:
            break;
        }
    }

    public void clearSourceListModel() {
        sourceListModel.clear();
    }

    public void clearDestinationListModel() {
        destListModel.clear();
    }

    public void addSourceElements(ListModel<T> newValue) {
        fillListModel(sourceListModel, newValue);
    }

    public void setSourceElements(ListModel<T> newValue) {
        clearSourceListModel();
        addSourceElements(newValue);
    }

    public void addDestinationElements(List<T> newValue) {
        fillListModel(destListModel, newValue);
    }

    public void addDestinationElements(ListModel<T> newValue) {
        fillListModel(destListModel, newValue);
    }

    private void fillListModel(UnsortedListModel<T> model, ListModel<T> newValues) {
        model.addAll(newValues);
    }

    public void addSourceElements(List<T> newValue) {
        fillListModel(sourceListModel, newValue);
    }

    public void setSourceElements(List<T> newValue) {
        clearSourceListModel();
        addSourceElements(newValue);
    }

    private void fillListModel(UnsortedListModel<T> model, List<T> newValues) {
        model.addAll(newValues);
    }

    private void clearSourceSelected() {
        int[] selected = sourceList.getSelectedIndices();
        for (int i = selected.length - 1; i >= 0; --i) {
            sourceListModel.removeElement(selected[i]);
        }
    }

    private void clearDestinationSelected() {
        int[] selected = destList.getSelectedIndices();
        for (int i = selected.length - 1; i >= 0; --i) {
            destListModel.removeElement(selected[i]);
        }
    }

    public List<T> getOrderedList() {
        this.setVisible(false);
        return destListModel.model;
    }

    public List<T> getRemainingSourceList() {
        return sourceListModel.model;
    }

    private void showSelectedCard(final Object obj) {
        if (!showCard || null == obj) {
            return;
        }

        final CardView card;
        if (obj instanceof CardView) {
            card = (CardView) obj;
        } else if (obj instanceof CardStateView) {
            card = ((CardStateView) obj).getCard();
        } else if (obj instanceof SpellAbilityView) {
            card = ((SpellAbilityView) obj).getHostCard();
        } else if (obj instanceof WrappedAbility) {
            Card host = ((WrappedAbility) obj).getHostCard();
            card = host != null ? host.getView() : null;
        } else if (obj instanceof PaperCard) {
            card = Card.getCardForUi((IPaperCard) obj).getView();
        } else {
            card = null;
        }

        if (matchUI != null) {
            matchUI.clearPanelSelections();
            if (card != null) {
                matchUI.setCard(card);
                matchUI.setPanelSelection(card);
            }
        }
    }

    private void _addListListeners(final FList<T> list) {
        list.getModel().addListDataListener(new ListDataListener() {
            int callCount = 0;
            @Override
            public void intervalRemoved(final ListDataEvent e) {
                final int callNum = ++callCount;
                // invoke this later since the list is out of sync with the model
                // at this moment.
                SwingUtilities.invokeLater(() -> {
                    if (callNum != callCount) {
                        // don't run stale callbacks
                        return;
                    }

                    ListModel<T> model = list.getModel();
                    if (0 == model.getSize()) {
                        // nothing left to show
                        return;
                    }

                    int cardIdx = e.getIndex0();
                    if (model.getSize() <= cardIdx) {
                        // the last element got removed, get the one above it
                        cardIdx = model.getSize() - 1;
                    }
                    showCard = false;
                    list.setSelectedIndex(cardIdx);
                    showCard = true;
                    showSelectedCard(model.getElementAt(cardIdx));
                    if (!okButton.isEnabled()) {
                        list.requestFocusInWindow();
                    }
                });
            }

            @Override
            public void intervalAdded(final ListDataEvent e) {
                SwingUtilities.invokeLater(() -> {
                    // select just-added items so user can undo the add with a single click
                    int startIdx = Math.min(e.getIndex0(), e.getIndex1());
                    int endIdx = Math.max(e.getIndex0(), e.getIndex1());
                    int[] addedIndices = new int[endIdx - startIdx + 1];
                    for (int idx = startIdx; idx <= endIdx; ++idx) {
                        addedIndices[idx - startIdx] = idx;
                    }
                    // attempt to scroll to just-added item (setSelectedIndices does not scroll)
                    // this will scroll to the wrong item if there are other identical items previously in the list
                    showCard = false;
                    list.setSelectedValue(list.getModel().getElementAt(
                            Math.min(endIdx, startIdx + list.getVisibleRowCount())), true);
                    list.setSelectedIndices(addedIndices);
                    showCard = true;
                });
            }

            @Override
            public void contentsChanged(ListDataEvent e) {
            }
        });

        list.addListSelectionListener(ev -> showSelectedCard(list.getSelectedValue()));

        list.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) {
                showSelectedCard(list.getSelectedValue());
            }
        });
    }

    private void _addAll() {
        addDestinationElements(sourceListModel);
        clearSourceListModel();
        _setButtonState();
    }

    private void _removeAll() {
        addSourceElements(destListModel);
        clearDestinationListModel();
        _setButtonState();
    }

    private void _setButtonState() {
        if (sideboardingMode) {
            removeAllButton.setVisible(false);
            addAllButton.setVisible(false);
            selectOrder.setText(Localizer.getInstance().getMessage("lblSideboard") + String.format(" (%d):", sourceListModel.getSize()));
            orderedLabel.setText(Localizer.getInstance().getMessage("ttMain") + String.format(" (%d):", destListModel.getSize()));
        }

        boolean anySize = targetRemainingSourcesMax < 0;
        boolean canAdd = sourceListModel.getSize() != 0 && (anySize || targetRemainingSourcesMin <= sourceListModel.getSize());
        boolean canRemove = destListModel.getSize() != 0;
        boolean targetReached = anySize || targetRemainingSourcesMin <= sourceListModel.getSize() && targetRemainingSourcesMax >= sourceListModel.getSize();

        autoButton.setEnabled(targetRemainingSourcesMax == 0 && !targetReached && !sideboardingMode);

        addButton.setEnabled(canAdd);
        addAllButton.setEnabled(canAdd);
        removeButton.setEnabled(canRemove);
        removeAllButton.setEnabled(canRemove);

        okButton.setEnabled(targetReached);
        if (targetReached) {
            okButton.requestFocusInWindow(); //focus OK button if specific target reached
        }
    }

    private void _finish() {
        this.setVisible(false);
    }
}
