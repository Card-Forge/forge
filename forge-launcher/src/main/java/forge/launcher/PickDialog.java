package forge.launcher;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Insets;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Ticks any number of entries in a grouped list. */
final class PickDialog<T> {
    private final Map<String, List<T>> groups;
    private final Function<T, String> name;
    private final String noun;
    private final Set<T> ticked = new LinkedHashSet<>();
    private boolean accepted;

    private final JDialog dialog;
    private final JTextField search;
    private final JTree tree = new JTree(new DefaultMutableTreeNode());
    private final JLabel chosen = LauncherFrame.formLabel(" ");
    private final JButton ok = LauncherFrame.accentButton("OK");

    private PickDialog(Component parent, String title, String noun, Map<String, List<T>> groups, Function<T, String> name) {
        this.groups = groups;
        this.name = name;
        this.noun = noun;
        dialog = new JDialog(SwingUtilities.getWindowAncestor(parent), title, Dialog.ModalityType.APPLICATION_MODAL);
        search = searchField(this::fillTree);

        tree.setRootVisible(false);
        tree.setShowsRootHandles(true);
        tree.setToggleClickCount(0);
        JCheckBox box = new JCheckBox();
        tree.setCellRenderer((t, value, selected, expanded, leaf, row, focus) -> {
            DefaultMutableTreeNode node = (DefaultMutableTreeNode) value;
            box.setText(node.isLeaf() && node.getUserObject() != null ? name.apply(entry(node)) : String.valueOf(node.getUserObject()));
            List<T> entries = entries(node);
            box.setSelected(!entries.isEmpty() && ticked.containsAll(entries));
            box.setOpaque(selected);
            box.setBackground(UIManager.getColor("Tree.selectionBackground"));
            box.setForeground(UIManager.getColor(selected ? "Tree.selectionForeground" : "Tree.textForeground"));
            return box;
        });
        tree.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                TreePath path = tree.getPathForLocation(e.getX(), e.getY());
                if (path != null) {
                    toggle(path);
                }
            }
        });
        tree.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_SPACE && tree.getSelectionPath() != null) {
                    toggle(tree.getSelectionPath());
                    e.consume();
                }
            }
        });

        JScrollPane scroll = new JScrollPane(tree);
        scroll.setPreferredSize(new Dimension(400, 320));
        JPanel content = new JPanel(new BorderLayout(0, 8));
        content.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        content.add(search, BorderLayout.NORTH);
        content.add(scroll, BorderLayout.CENTER);

        ok.addActionListener(e -> {
            accepted = true;
            dialog.dispose();
        });
        JButton cancel = new JButton("Cancel");
        cancel.addActionListener(e -> dialog.dispose());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        buttons.add(ok);
        buttons.add(Box.createHorizontalStrut(8));
        buttons.add(cancel);
        JPanel bottom = new JPanel(new BorderLayout());
        bottom.add(chosen, BorderLayout.CENTER);
        bottom.add(buttons, BorderLayout.EAST);
        content.add(bottom, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        dialog.getRootPane().setDefaultButton(ok);
        fillTree();
        showChosen();
        dialog.pack();
        dialog.setLocationRelativeTo(dialog.getOwner());
    }

    /**
     * @param noun what one entry is called, such as "set"
     * @return the ticked entries, or none if cancelled
     */
    static <T> List<T> show(Component parent, String title, String noun, Map<String, List<T>> groups, Function<T, String> name) {
        PickDialog<T> pick = new PickDialog<>(parent, title, noun, groups, name);
        pick.dialog.setVisible(true);
        return pick.accepted ? List.copyOf(pick.ticked) : List.of();
    }

    private void fillTree() {
        String text = search.getText().trim().toLowerCase();
        DefaultMutableTreeNode root = new DefaultMutableTreeNode();
        groups.forEach((group, entries) -> {
            DefaultMutableTreeNode parent = new DefaultMutableTreeNode(group);
            entries.stream().filter(e -> name.apply(e).toLowerCase().contains(text))
                    .forEach(e -> parent.add(new DefaultMutableTreeNode(e)));
            if (parent.getChildCount() > 0) {
                root.add(parent);
            }
        });
        tree.setModel(new DefaultTreeModel(root));
        if (!text.isEmpty()) {
            for (Object group : Collections.list(root.children())) {
                tree.expandPath(new TreePath(new Object[]{root, group}));
            }
        }
    }

    private void toggle(TreePath path) {
        List<T> entries = entries((DefaultMutableTreeNode) path.getLastPathComponent());
        if (!ticked.containsAll(entries)) {
            ticked.addAll(entries);
        } else {
            entries.forEach(ticked::remove);
        }
        showChosen();
        tree.repaint();
    }

    private void showChosen() {
        chosen.setText(ticked.size() + " " + noun + (ticked.size() == 1 ? "" : "s") + " chosen");
        ok.setEnabled(!ticked.isEmpty());
    }

    private List<T> entries(DefaultMutableTreeNode node) {
        if (node.isRoot()) {
            return List.of();
        }
        if (node.isLeaf()) {
            return List.of(entry(node));
        }
        List<T> entries = new ArrayList<>();
        for (int i = 0; i < node.getChildCount(); i++) {
            entries.add(entry((DefaultMutableTreeNode) node.getChildAt(i)));
        }
        return entries;
    }

    @SuppressWarnings("unchecked")
    private T entry(DefaultMutableTreeNode node) {
        return (T) node.getUserObject();
    }

    static JTextField searchField(Runnable changed) {
        JTextField field = new JTextField() {
            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                if (getText().isEmpty()) {
                    Insets insets = getInsets();
                    g.setColor(getDisabledTextColor());
                    g.setFont(getFont());
                    g.drawString("Search", insets.left, getBaseline(getWidth(), getHeight()));
                }
            }
        };
        field.getAccessibleContext().setAccessibleName("Search");
        field.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                changed.run();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                changed.run();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                changed.run();
            }
        });
        return field;
    }
}
