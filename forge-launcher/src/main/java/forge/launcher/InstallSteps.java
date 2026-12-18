package forge.launcher;

import javax.swing.Icon;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The steps of an install as a list: a tick for each one passed, and a bar under the one running. */
final class InstallSteps extends JPanel {
    private static final String DOWNLOADING = "Downloading";
    private static final String REBUILDING = "Rebuilding card scripts";
    private static final Color PENDING_TEXT = new Color(0x6b6b6b);
    private static final Color PENDING_RING = new Color(0xb5b5b5);

    private enum State { DONE, CURRENT, PENDING }

    private final List<String> names = new ArrayList<>();
    private final Set<Integer> ran = new HashSet<>();
    private final JProgressBar bar = LauncherFrame.accentBar();
    private final JLabel detail = new JLabel(" ");
    private int current;

    InstallSteps() {
        super(new GridBagLayout());
        setOpaque(false);
        bar.setPreferredSize(new Dimension(414, 12));
        detail.setForeground(LauncherFrame.ACCENT);
        detail.setFont(detail.getFont().deriveFont(Font.BOLD));
    }

    /** A step without a bar would narrow the list, and the centred screen would shift sideways. */
    @Override
    public Dimension getPreferredSize() {
        Dimension size = super.getPreferredSize();
        size.width = Math.max(size.width, 440);
        return size;
    }

    /** @param withShortcuts whether this system gets shortcuts, which come after the files are in place */
    void start(boolean withShortcuts) {
        names.clear();
        names.addAll(List.of("Checking files", DOWNLOADING, REBUILDING, "Installing files"));
        if (withShortcuts) {
            names.add("Creating shortcuts");
        }
        ran.clear();
        current = -1;
        report("Checking files", 0, 0);
    }

    /** What the running step shows beside its name: megabytes while downloading, else a percentage. */
    static String detail(String stage, long done, long total) {
        if (stage.equals(DOWNLOADING)) {
            return LauncherFrame.megabytes(done) + " of " + LauncherFrame.megabytes(total);
        }
        return total > 0 ? done * 100 / total + "%" : " ";
    }

    /** Takes a stage as IncrementalUpdater reports it; a stage with no total shows no bar. */
    void report(String stage, long done, long total) {
        // the updater names the archive it rebuilds, and the only nested archive holds the card scripts
        int index = stage.startsWith("Rebuilding") ? names.indexOf(REBUILDING) : names.indexOf(stage);
        if (index < 0) {
            return;
        }
        ran.add(index);
        detail.setText(detail(stage, done, total));
        bar.setVisible(total > 0);
        bar.setValue((int) (total > 0 ? done * 100 / total : 0));
        if (index != current) {
            current = index;
            layoutSteps();
        }
    }

    private void layoutSteps() {
        removeAll();
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        int gridy = 0;
        for (int i = 0; i < names.size(); i++) {
            State state = i < current ? State.DONE : i == current ? State.CURRENT : State.PENDING;
            // a step the updater found nothing to do for is passed without running
            boolean skipped = state == State.DONE && !ran.contains(i);
            JLabel name = new JLabel(names.get(i), new StepIcon(skipped ? State.PENDING : state), JLabel.LEADING);
            name.setIconTextGap(10);
            JPanel row = new JPanel(new BorderLayout(10, 0));
            row.setOpaque(false);
            row.add(name, BorderLayout.CENTER);
            if (state == State.CURRENT) {
                name.setForeground(LauncherFrame.ACCENT);
                name.setFont(name.getFont().deriveFont(Font.BOLD));
                row.add(detail, BorderLayout.EAST);
            } else if (state == State.PENDING || skipped) {
                name.setForeground(PENDING_TEXT);
            }
            if (state == State.DONE) {
                JLabel result = new JLabel(skipped ? "Skipped" : "Done");
                result.setForeground(PENDING_TEXT);
                row.add(result, BorderLayout.EAST);
            }
            c.gridy = gridy++;
            c.insets = new Insets(i == 0 ? 0 : 10, 0, 0, 0);
            add(row, c);
            if (state == State.CURRENT) {
                c.gridy = gridy++;
                c.insets = new Insets(8, 26, 0, 0);
                add(bar, c);
            }
        }
        revalidate();
        repaint();
    }

    private record StepIcon(State state) implements Icon {
        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.translate(x, y);
            g2.setStroke(new BasicStroke(1.5f));
            if (state == State.DONE) {
                g2.setColor(LauncherFrame.ACCENT);
                g2.fill(new Ellipse2D.Double(0.5, 0.5, 15, 15));
                Path2D tick = new Path2D.Double();
                tick.moveTo(4.5, 8.2);
                tick.lineTo(6.8, 10.5);
                tick.lineTo(11.5, 5.6);
                g2.setColor(Color.WHITE);
                g2.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.draw(tick);
            } else {
                g2.setColor(Color.WHITE);
                g2.fill(new Ellipse2D.Double(1, 1, 14, 14));
                g2.setColor(state == State.CURRENT ? LauncherFrame.ACCENT : PENDING_RING);
                g2.draw(new Ellipse2D.Double(1, 1, 14, 14));
                if (state == State.CURRENT) {
                    g2.fill(new Ellipse2D.Double(4.5, 4.5, 7, 7));
                }
            }
            g2.dispose();
        }

        @Override
        public int getIconWidth() {
            return 16;
        }

        @Override
        public int getIconHeight() {
            return 16;
        }
    }
}
