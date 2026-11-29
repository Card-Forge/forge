package forge.installmanager;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.UIManager;
import javax.swing.WindowConstants;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableCellRenderer;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

final class InstallManagerFrame extends JFrame {
    private static final String[] CHANNELS = {"release", "snapshot"};
    private static final String[] CHANNEL_NAMES = {"Release", "Snapshot"};
    private static final String[] CHANNEL_DESCRIPTIONS = {
            "The latest release of Forge.",
            "Automated daily builds with the latest bug fixes, features and cards."};
    private static final Color DANGER = new Color(0xb42318);
    private static final Color ACCENT = new Color(0x0b5cad);
    private static final Color ZEBRA = new Color(0xf5f5f5);
    private static final String USER_DIR_HOLDS = "decks, preferences and saves";
    private static final String CONTENT_DIR_HOLDS = "downloaded card images";
    private static final String CUSTOM_FOLDER = "You chose this folder, so it may hold other files. Open it to delete what you no longer need.";

    private final boolean editableFolder;
    private final List<String> restartCommand;
    private long forgePid;
    private boolean applying;
    private volatile boolean installStarted;
    private boolean partlyInstalled;
    private String finishedMessage;
    private Path installDir;
    private String baseUrl;

    private Manifest remote;
    private Manifest installed;
    private Set<String> installedModules = Set.of();
    private boolean folderHasFiles;
    private final Set<String> ticked = new HashSet<>();
    private final Map<String, Long> moduleDone = new HashMap<>();
    private final Map<String, Long> moduleTotal = new HashMap<>();
    private long totalDone;
    private long totalBytes;

    private final JTextField folderField = new JTextField();
    private final JButton browseButton = new JButton("Browse...");
    private final JLabel installedLabel = formLabel("Installed");
    private final JLabel installedValue = new JLabel();
    private final JLabel availableValue = new JLabel("Checking...");
    private final JComboBox<String> channelBox = new JComboBox<>(CHANNEL_NAMES);
    private final JLabel channelDescription = formLabel(" ");
    private final ModuleTableModel tableModel = new ModuleTableModel();
    private final JTable table = new JTable(tableModel);
    private final JLabel warning = new JLabel();
    private final JLabel footer = new JLabel(" ");
    private final JProgressBar cellBar = new JProgressBar();
    private final JLabel shortcutsLabel = formLabel("Shortcuts");
    private final JPanel shortcutsRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
    private final JCheckBox startMenuBox = new JCheckBox("Start menu", true);
    private final JCheckBox desktopBox = new JCheckBox("Desktop", true);
    private final JButton cancelButton = new JButton("Cancel");
    private final JButton actionButton = new JButton("Install");

    private final JTabbedPane tabs = new JTabbedPane();
    private final JPanel center = new JPanel(new BorderLayout());
    private final JPanel updatePanel = new JPanel(new BorderLayout(0, 12));
    private final JPanel settingsPanel = new JPanel();
    private UserData userData;
    private boolean uninstalled;
    private boolean controlsEnabled = true;
    private final JLabel installDirValue = new JLabel();
    private final JLabel userDirValue = new JLabel();
    private final JLabel contentDirValue = new JLabel();
    private final JButton openInstallButton = new JButton("Open");
    private final JButton openUserButton = new JButton("Open");
    private final JButton openContentButton = new JButton("Open");
    private final JCheckBox startMenuSetting = new JCheckBox("Start menu");
    private final JCheckBox desktopSetting = new JCheckBox("Desktop");
    private final JButton uninstallButton = new JButton("Uninstall...");
    private final JButton deleteUserButton = new JButton("Delete...");
    private final JButton deleteContentButton = new JButton("Delete...");

    /** @param forgePid the Forge process to wait for before changing any file, or -1 */
    InstallManagerFrame(Path installDir, boolean editableFolder, String channel, long forgePid, List<String> restartCommand,
                        boolean openSettings) {
        super("Forge Install Manager");
        this.forgePid = forgePid;
        this.installDir = installDir;
        this.editableFolder = editableFolder;
        this.restartCommand = restartCommand;
        this.baseUrl = Main.baseUrl(channel);

        JLabel title = new JLabel("Forge Install Manager");
        title.setFont(title.getFont().deriveFont(Font.BOLD, title.getFont().getSize2D() + 7));
        updatePanel.add(buildForm(channel), BorderLayout.NORTH);
        updatePanel.add(buildTable(), BorderLayout.CENTER);
        buildSettings();
        tabs.addChangeListener(e -> tabChanged());

        JPanel content = new JPanel(new BorderLayout(0, 12));
        content.setBorder(BorderFactory.createEmptyBorder(16, 20, 16, 20));
        content.add(title, BorderLayout.NORTH);
        content.add(center, BorderLayout.CENTER);
        content.add(buildFooter(), BorderLayout.SOUTH);
        setContentPane(content);
        refreshLayout();
        if (openSettings && tabs.getTabCount() > 1) {
            tabs.setSelectedComponent(settingsPanel);
        }

        // closing mid-install would leave Forge half replaced, so the window only closes while Cancel is enabled
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (cancelButton.isEnabled()) {
                    cancel();
                }
            }
        });
        setSize(680, 620);
        setLocationRelativeTo(null);
        actionButton.setText(editableFolder ? "Install" : "Update");
        loadRelease();
    }

    private JPanel buildForm(String channel) {
        JPanel form = clear(new JPanel(new GridBagLayout()));
        addRow(form, 0, formLabel("Folder"), buildFolderValue());
        addRow(form, 1, installedLabel, installedValue);
        addRow(form, 2, formLabel("Available"), availableValue);
        int selected = channel.equalsIgnoreCase("release") ? 0 : 1;
        channelBox.setSelectedIndex(selected);
        channelDescription.setText(CHANNEL_DESCRIPTIONS[selected]);
        channelBox.addActionListener(e -> {
            int index = channelBox.getSelectedIndex();
            channelDescription.setText(CHANNEL_DESCRIPTIONS[index]);
            switchChannel(CHANNELS[index]);
        });
        JPanel channels = clear(new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0)));
        channels.add(channelBox);
        channels.add(Box.createHorizontalStrut(12));
        channels.add(channelDescription);
        addRow(form, 3, formLabel("Release channel"), channels);
        addRow(form, 4, shortcutsLabel, checkboxRow(shortcutsRow, startMenuBox, desktopBox));
        installedLabel.setVisible(false);
        installedValue.setVisible(false);
        return form;
    }

    private void buildSettings() {
        settingsPanel.setLayout(new BoxLayout(settingsPanel, BoxLayout.Y_AXIS));
        settingsPanel.setBorder(BorderFactory.createEmptyBorder(14, 16, 14, 16));
        settingsPanel.setBackground(Color.WHITE);

        JPanel folders = clear(new JPanel(new GridBagLayout()));
        addFolderRow(folders, 0, "Install folder", installDirValue, openInstallButton, uninstallButton, () -> installDir);
        addFolderRow(folders, 1, "User directory", userDirValue, openUserButton, deleteUserButton, () -> userData.userDir());
        addFolderRow(folders, 2, "Content directory", contentDirValue, openContentButton, deleteContentButton, () -> userData.contentDir());
        uninstallButton.addActionListener(e -> startUninstall());
        deleteUserButton.addActionListener(e -> deleteData("user directory", userData.userDir(), "Your " + USER_DIR_HOLDS));
        deleteContentButton.addActionListener(e -> deleteData("content directory", userData.contentDir(),
                "The " + CONTENT_DIR_HOLDS));
        addSection("Folders", folders, formLabel("The user directory holds your " + USER_DIR_HOLDS + "."),
                formLabel("The content directory holds " + CONTENT_DIR_HOLDS + "."));

        if (Integration.isSupported()) {
            JPanel shortcuts = checkboxRow(new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0)), startMenuSetting, desktopSetting);
            startMenuSetting.addActionListener(e -> changeShortcuts());
            desktopSetting.addActionListener(e -> changeShortcuts());
            addSection("Shortcuts", shortcuts, formLabel("One shortcut for each installed client. Changes apply straight away."));
        }
        settingsPanel.add(Box.createVerticalGlue());
    }

    private static JPanel checkboxRow(JPanel row, JCheckBox first, JCheckBox second) {
        clear(row);
        row.add(clear(first));
        row.add(Box.createHorizontalStrut(16));
        row.add(clear(second));
        return row;
    }

    private static <T extends JComponent> T clear(T component) {
        component.setOpaque(false);
        return component;
    }

    private void addSection(String heading, JComponent... parts) {
        JLabel label = new JLabel(heading);
        label.setFont(label.getFont().deriveFont(Font.BOLD, label.getFont().getSize2D() + 1));
        JPanel section = clear(new JPanel());
        section.setLayout(new BoxLayout(section, BoxLayout.Y_AXIS));
        section.setAlignmentX(LEFT_ALIGNMENT);
        section.add(label);
        for (JComponent part : parts) {
            section.add(Box.createVerticalStrut(8));
            part.setAlignmentX(LEFT_ALIGNMENT);
            section.add(part);
        }
        section.setMaximumSize(new Dimension(Integer.MAX_VALUE, section.getPreferredSize().height));
        if (settingsPanel.getComponentCount() > 0) {
            settingsPanel.add(Box.createVerticalStrut(22));
        }
        settingsPanel.add(section);
    }

    private void addFolderRow(JPanel folders, int row, String name, JLabel value, JButton open, JButton remove, Supplier<Path> dir) {
        addRow(folders, row, formLabel(name), fitPath(value));
        GridBagConstraints c = new GridBagConstraints();
        c.gridy = row;
        c.gridx = 2;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(3, 12, 3, 8);
        folders.add(open, c);
        c.gridx = 3;
        c.insets = new Insets(3, 0, 3, 0);
        remove.setForeground(DANGER);
        folders.add(remove, c);
        open.addActionListener(e -> {
            try {
                Desktop.getDesktop().open(dir.get().toFile());
            } catch (IOException | UnsupportedOperationException ex) {
                JOptionPane.showMessageDialog(this, "Could not open " + dir.get(), "Forge Install Manager", JOptionPane.ERROR_MESSAGE);
            }
        });
    }

    /** Tabs appear once Forge is installed here, since there is nothing to set or remove before that. */
    private void refreshLayout() {
        boolean hasRecord = Manifest.readInstalled(installDir) != null;
        center.removeAll();
        tabs.removeAll();
        if (hasRecord || uninstalled) {
            updatePanel.setBorder(BorderFactory.createEmptyBorder(14, 16, 14, 16));
            updatePanel.setBackground(Color.WHITE);
            if (!uninstalled) {
                tabs.addTab("Update", updatePanel);
            }
            tabs.addTab("Settings", settingsPanel);
            center.add(tabs);
        } else {
            updatePanel.setBorder(null);
            updatePanel.setBackground(UIManager.getColor("Panel.background"));
            center.add(updatePanel);
        }
        shortcutsLabel.setVisible(!hasRecord && Integration.isSupported());
        shortcutsRow.setVisible(!hasRecord && Integration.isSupported());
        refreshSettings();
        tabChanged();
        center.revalidate();
        center.repaint();
    }

    private void refreshSettings() {
        userData = UserData.locate(installDir);
        boolean busy = !controlsEnabled;
        showPath(installDirValue, installDir);
        showPath(userDirValue, userData.userDir());
        showPath(contentDirValue, userData.contentDir());
        boolean canOpen = Desktop.isDesktopSupported();
        openInstallButton.setEnabled(canOpen && Files.isDirectory(installDir));
        openUserButton.setEnabled(canOpen && Files.isDirectory(userData.userDir()));
        openContentButton.setEnabled(canOpen && Files.isDirectory(userData.contentDir()));
        Manifest record = Manifest.readInstalled(installDir);
        if (record != null) {
            startMenuSetting.setSelected(!Boolean.FALSE.equals(record.startMenuShortcut));
            desktopSetting.setSelected(!Boolean.FALSE.equals(record.desktopShortcut));
        }
        startMenuSetting.setEnabled(!busy && record != null);
        desktopSetting.setEnabled(!busy && record != null);
        uninstallButton.setEnabled(!busy && record != null);
        deleteUserButton.setEnabled(!busy && UserData.canDelete(userData.userDir(), userData.userDirIsDefault(), UserData.USER_MARKER, installDir));
        deleteContentButton.setEnabled(!busy && UserData.canDelete(userData.contentDir(), userData.contentDirIsDefault(), UserData.CONTENT_MARKER, installDir));
        deleteUserButton.setToolTipText(userData.userDirIsDefault() ? null : CUSTOM_FOLDER);
        deleteContentButton.setToolTipText(userData.contentDirIsDefault() ? null : CUSTOM_FOLDER);
    }

    /** A long path shortens with an ellipsis rather than squeezing the labels beside it. */
    private static JLabel fitPath(JLabel value) {
        Dimension size = new Dimension(0, value.getFontMetrics(value.getFont()).getHeight());
        value.setPreferredSize(size);
        value.setMinimumSize(size);
        return value;
    }

    private static void showPath(JLabel label, Path path) {
        label.setText(path.toString());
        label.setToolTipText(path.toString());
    }

    /** The Settings tab has nothing to confirm, so its footer only closes the window. */
    private void tabChanged() {
        boolean settings = tabs.getSelectedComponent() == settingsPanel;
        boolean finished = finishedMessage != null;
        footer.setVisible(!settings || finished);
        if (!finished) {
            actionButton.setVisible(!settings);
            cancelButton.setText(settings ? "Close" : "Cancel");
        }
    }

    private void changeShortcuts() {
        boolean startMenu = startMenuSetting.isSelected();
        boolean desktop = desktopSetting.isSelected();
        Path dir = installDir;
        runLocked("Shortcuts could not be changed", () -> {
            Manifest record = Manifest.readInstalled(dir);
            if (record != null) {
                Integration.apply(dir, UpdatePlan.installedModules(record), startMenu, desktop);
            }
        });
    }

    private void deleteData(String name, Path dir, String holds) {
        if (JOptionPane.showConfirmDialog(this, "Delete the " + name + "?\n" + dir + "\n" + holds + " will be deleted and cannot be restored.",
                "Delete " + name, JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.YES_OPTION) {
            return;
        }
        runLocked("The " + name + " could not be deleted", () -> Applier.deleteTree(dir));
    }

    private interface FileTask {
        void run() throws IOException;
    }

    /** Runs a Settings task with every control disabled, so two tasks never change the same files at once. */
    private void runLocked(String failure, FileTask task) {
        setControlsEnabled(false);
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() throws IOException {
                task.run();
                return null;
            }

            @Override
            protected void done() {
                try {
                    get();
                } catch (Exception e) {
                    JOptionPane.showMessageDialog(InstallManagerFrame.this, failure + ": " + rootMessage(e),
                            "Forge Install Manager", JOptionPane.ERROR_MESSAGE);
                }
                setControlsEnabled(true);
            }
        }.execute();
    }

    private Component buildFolderValue() {
        if (!editableFolder) {
            JLabel folder = fitPath(new JLabel());
            showPath(folder, installDir);
            return folder;
        }
        folderField.setText(installDir.toString());
        folderField.addActionListener(e -> changeFolder(Path.of(folderField.getText().trim())));
        browseButton.addActionListener(e -> {
            Path parent = installDir.getParent();
            JFileChooser chooser = new JFileChooser(parent == null ? null : parent.toFile());
            chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                changeFolder(chooser.getSelectedFile().toPath());
            }
        });
        JPanel panel = clear(new JPanel(new BorderLayout(8, 0)));
        panel.add(folderField, BorderLayout.CENTER);
        panel.add(browseButton, BorderLayout.EAST);
        return panel;
    }

    private Component buildTable() {
        table.setRowHeight(table.getRowHeight() + 10);
        table.setShowGrid(false);
        table.setIntercellSpacing(new Dimension(0, 0));
        table.setFillsViewportHeight(true);
        table.getTableHeader().setReorderingAllowed(false);
        table.setRowSelectionAllowed(false);
        table.setFocusable(false);
        table.getColumnModel().getColumn(0).setMaxWidth(32);
        table.getColumnModel().getColumn(1).setPreferredWidth(170);
        table.getColumnModel().getColumn(2).setPreferredWidth(170);
        table.getColumnModel().getColumn(3).setPreferredWidth(70);
        table.getColumnModel().getColumn(4).setPreferredWidth(110);
        TableCellRenderer checkRenderer = table.getDefaultRenderer(Boolean.class);
        table.setDefaultRenderer(Boolean.class, (t, value, selected, focus, row, col) -> {
            Component c = checkRenderer.getTableCellRendererComponent(t, value, false, false, row, col);
            c.setEnabled(t.isEnabled() && !tableModel.module(row).required());
            ((JComponent) c).setOpaque(true);
            c.setBackground(rowBackground(row));
            return c;
        });
        cellBar.setStringPainted(true);
        table.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable t, Object value, boolean selected, boolean focus, int row, int col) {
                if (value instanceof Integer percent) {
                    cellBar.setValue(percent);
                    cellBar.setString(percent + "%");
                    return cellBar;
                }
                super.getTableCellRendererComponent(t, value, false, false, row, col);
                setEnabled(col == 4 || !tableModel.module(row).required());
                boolean pending = value instanceof Status s && s.pending;
                setFont(pending ? t.getFont().deriveFont(Font.BOLD) : t.getFont());
                setForeground(col == 2 ? UIManager.getColor("Label.disabledForeground") : pending ? ACCENT : t.getForeground());
                setBackground(rowBackground(row));
                return this;
            }
        });

        JPanel panel = clear(new JPanel(new BorderLayout(0, 8)));
        panel.add(new JScrollPane(table), BorderLayout.CENTER);
        warning.setText("<html>Updating deletes Forge files that are not part of this version."
                + " Custom skins, your own Adventure planes and forge.profile.properties are kept.</html>");
        panel.add(warning, BorderLayout.SOUTH);
        warning.setVisible(false);
        return panel;
    }

    /** Zebra shading in place of grid lines keeps a row easy to follow across the wide columns. */
    private static Color rowBackground(int row) {
        return row % 2 == 0 ? Color.WHITE : ZEBRA;
    }

    private JPanel buildFooter() {
        JPanel footerPanel = new JPanel(new BorderLayout(12, 0));
        footerPanel.add(footer, BorderLayout.CENTER);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        Dimension size = new Dimension(Math.max(96, actionButton.getPreferredSize().width), cancelButton.getPreferredSize().height);
        cancelButton.setPreferredSize(size);
        actionButton.setPreferredSize(size);
        buttons.add(cancelButton);
        buttons.add(actionButton);
        footerPanel.add(buttons, BorderLayout.EAST);
        cancelButton.addActionListener(e -> cancel());
        actionButton.addActionListener(e -> startUpdate());
        getRootPane().setDefaultButton(actionButton);
        return footerPanel;
    }

    private static JLabel formLabel(String text) {
        JLabel label = new JLabel(text);
        label.setForeground(UIManager.getColor("Label.disabledForeground"));
        return label;
    }

    private static void addRow(JPanel form, int row, Component label, Component value) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridy = row;
        c.anchor = GridBagConstraints.WEST;
        c.insets = new Insets(3, 0, 3, 12);
        form.add(label, c);
        c.gridx = 1;
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(3, 0, 3, 0);
        form.add(value, c);
    }

    private void switchChannel(String channel) {
        baseUrl = Main.baseUrl(channel);
        loadRelease();
    }

    private void changeFolder(Path folder) {
        installDir = UpdatePlan.safeFolder(folder.toAbsolutePath().normalize());
        folderField.setText(installDir.toString());
        refreshLayout();
        loadRelease();
    }

    private void loadRelease() {
        if (finishedMessage == null) {
            actionButton.setEnabled(false);
            footer.setText(forgePid > 0 ? "Waiting for Forge to close..." : "Checking for updates...");
        }
        Path dir = installDir;
        String url = baseUrl;
        long waitFor = forgePid;
        forgePid = -1;
        new SwingWorker<Void, Void>() {
            private Manifest newRemote;
            private Manifest newInstalled;
            private Set<String> newInstalledModules;
            private boolean newFolderHasFiles;

            @Override
            protected Void doInBackground() throws IOException {
                if (waitFor > 0) {
                    ProcessHandle.of(waitFor).ifPresent(h -> h.onExit().join());
                }
                try (InputStream in = new URL(url + Manifest.FILE_NAME).openStream()) {
                    newRemote = Manifest.read(in);
                }
                newInstalled = Manifest.readInstalled(dir);
                newFolderHasFiles = UpdatePlan.hasFiles(dir);
                newInstalledModules = newInstalled != null ? UpdatePlan.installedModules(newInstalled)
                        : newFolderHasFiles ? UpdatePlan.detectInstalled(dir, newRemote) : Set.of();
                return null;
            }

            @Override
            protected void done() {
                // a folder or channel change, or an install, since this load started makes its result stale
                if (applying || !dir.equals(installDir) || !url.equals(baseUrl)) {
                    return;
                }
                try {
                    get();
                } catch (Exception e) {
                    footer.setText("Could not read the release: " + rootMessage(e));
                    return;
                }
                remote = newRemote;
                installed = newInstalled;
                installedModules = newInstalledModules;
                folderHasFiles = newFolderHasFiles;
                ticked.clear();
                ticked.addAll(installedModules);
                if (!UpdatePlan.hasGui(remote, ticked)) {
                    ticked.add(ModuleLayout.DESKTOP);
                }
                showRelease();
            }
        }.execute();
    }

    private void showRelease() {
        availableValue.setText(remote.version);
        installedLabel.setVisible(installed != null);
        installedValue.setVisible(installed != null);
        if (installed != null) {
            installedValue.setText(installed.version);
        }
        warning.setVisible(installed == null && folderHasFiles);
        if (finishedMessage == null) {
            actionButton.setText(freshInstall() ? "Install" : "Update");
        }
        tableModel.fireTableDataChanged();
        refreshFooter();
    }

    private void refreshFooter() {
        Set<String> wanted = UpdatePlan.withDependencies(remote, ticked);
        if (finishedMessage != null) {
            footer.setText(finishedMessage);
            return;
        }
        if (!UpdatePlan.hasGui(remote, wanted)) {
            footer.setText("Choose at least one GUI");
            actionButton.setEnabled(false);
            return;
        }
        long bytes = 0;
        for (Manifest.Pack p : remote.packs) {
            if (wanted.contains(p.module) && UpdatePlan.changed(installed, p)) {
                bytes += p.size;
            }
        }
        boolean removing = installedModules.stream().anyMatch(m -> !wanted.contains(m));
        footer.setText(bytes == 0 && !removing ? "Forge is up to date." : "Download: " + megabytes(bytes));
        actionButton.setEnabled(true);
    }

    /** No install record and nothing in the folder, so this run installs Forge for the first time. */
    private boolean freshInstall() {
        return installed == null && !folderHasFiles;
    }

    /** What the Status column shows. Pending ones are what pressing Install or Update will do. */
    private enum Status {
        WILL_INSTALL("Will install", true),
        UPDATE_AVAILABLE("Update available", true),
        UP_TO_DATE("Up to date", false),
        WILL_REMOVE("Will remove", false),
        NOT_SELECTED("Not selected", false),
        NOT_INSTALLED("Not installed", false),
        DOWNLOADED("Downloaded", false);

        private final String text;
        private final boolean pending;

        Status(String text, boolean pending) {
            this.text = text;
            this.pending = pending;
        }

        @Override
        public String toString() {
            return text;
        }
    }

    /** A status, or the percentage downloaded while this module is downloading. */
    private Object status(Manifest.Module m, Set<String> wanted) {
        Long total = moduleTotal.get(m.id());
        if (total != null) {
            long done = moduleDone.getOrDefault(m.id(), 0L);
            if (done >= total) {
                return Status.DOWNLOADED;
            }
            return (int) (done * 100 / Math.max(1, total));
        }
        boolean isInstalled = installedModules.contains(m.id());
        if (wanted.contains(m.id())) {
            if (!isInstalled) {
                return Status.WILL_INSTALL;
            }
            boolean anyChanged = remote.packs.stream().anyMatch(p -> p.module.equals(m.id()) && UpdatePlan.changed(installed, p));
            return anyChanged ? Status.UPDATE_AVAILABLE : Status.UP_TO_DATE;
        }
        if (isInstalled) {
            return Status.WILL_REMOVE;
        }
        return freshInstall() ? Status.NOT_SELECTED : Status.NOT_INSTALLED;
    }

    private static String megabytes(long bytes) {
        return Math.max(bytes == 0 ? 0 : 1, Math.round(bytes / (1024.0 * 1024.0))) + " MB";
    }

    private void startUpdate() {
        setControlsEnabled(false);
        applying = true;
        installStarted = false;
        Set<String> wanted = new HashSet<>(ticked);
        boolean startMenu = installed == null ? startMenuBox.isSelected() : startMenuSetting.isSelected();
        boolean desktop = installed == null ? desktopBox.isSelected() : desktopSetting.isSelected();
        Path dir = installDir;
        Manifest from = installed;
        Manifest release = remote;
        String url = baseUrl;

        new SwingWorker<Boolean, Void>() {
            private boolean shortcutsFailed;

            @Override
            protected Boolean doInBackground() throws IOException {
                Files.createDirectories(dir);
                UpdatePlan plan = UpdatePlan.create(dir, from, release, wanted);
                if (plan.isEmpty()) {
                    applyShortcuts();
                    return false;
                }
                Map<String, Long> totals = new HashMap<>();
                plan.download().forEach(p -> totals.merge(p.module, p.size, Long::sum));
                long all = totals.values().stream().mapToLong(Long::longValue).sum();
                SwingUtilities.invokeLater(() -> {
                    moduleTotal.putAll(totals);
                    totalBytes = all;
                    tableModel.fireTableDataChanged();
                });
                new Applier(dir, url, new Applier.Progress() {
                    private final Map<String, Long> packDone = new HashMap<>();
                    private long lastStep = -1;

                    @Override
                    public void installing() {
                        installStarted = true;
                        SwingUtilities.invokeLater(() -> footer.setText("Installing..."));
                    }

                    @Override
                    public void bytes(Manifest.Pack pack, long done) {
                        long delta = done - packDone.getOrDefault(pack.id, 0L);
                        packDone.put(pack.id, done);
                        // repaint every half megabyte, not every 64 KB chunk
                        long step = done / (512 * 1024);
                        boolean repaint = step != lastStep || done >= pack.size;
                        lastStep = step;
                        SwingUtilities.invokeLater(() -> {
                            moduleDone.merge(pack.module, delta, Long::sum);
                            totalDone += delta;
                            if (repaint) {
                                footer.setText("Downloading " + megabytes(totalDone) + " of " + megabytes(totalBytes));
                                tableModel.fireTableDataChanged();
                            }
                        });
                    }
                }).apply(plan, release);
                applyShortcuts();
                return true;
            }

            /** The install itself succeeded by now, so a shortcut failure is reported, not treated as a failed install. */
            private void applyShortcuts() {
                if (!Integration.isSupported()) {
                    return;
                }
                try {
                    Integration.apply(dir, UpdatePlan.withDependencies(release, wanted), startMenu, desktop);
                } catch (IOException | RuntimeException e) {
                    shortcutsFailed = true;
                }
            }

            @Override
            protected void done() {
                applying = false;
                moduleTotal.clear();
                moduleDone.clear();
                totalDone = 0;
                tableModel.fireTableDataChanged();
                try {
                    boolean changedFiles = get();
                    finishedMessage = (!changedFiles ? "Forge is up to date."
                            : freshInstall() ? "Forge is installed." : "Forge is updated.")
                            + (shortcutsFailed ? " Shortcuts could not be created." : "");
                    footer.setText(finishedMessage);
                    finish();
                } catch (Exception e) {
                    partlyInstalled |= installStarted;
                    footer.setText("<html>Update failed: " + rootMessage(e)
                            + (partlyInstalled ? "<br>Forge is partly updated. Press Update to finish." : "") + "</html>");
                    setControlsEnabled(true);
                }
            }
        }.execute();
    }

    private void setControlsEnabled(boolean enabled) {
        actionButton.setEnabled(enabled);
        cancelButton.setEnabled(enabled);
        channelBox.setEnabled(enabled);
        startMenuBox.setEnabled(enabled);
        desktopBox.setEnabled(enabled);
        folderField.setEnabled(enabled);
        browseButton.setEnabled(enabled);
        table.setEnabled(enabled);
        table.repaint();
        controlsEnabled = enabled;
        refreshSettings();
    }

    private void startUninstall() {
        if (JOptionPane.showConfirmDialog(this, "Remove Forge from " + installDir + "?\nFiles you added, such as custom skins, are kept.",
                "Uninstall Forge", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.YES_OPTION) {
            return;
        }
        setControlsEnabled(false);
        applying = true;
        footer.setText("Uninstalling...");
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() throws IOException {
                Manifest record = Manifest.readInstalled(installDir);
                Applier.uninstall(installDir);
                // Applier.uninstall throws first when there is no record
                Integration.remove(installDir, record.shortcuts);
                return null;
            }

            @Override
            protected void done() {
                applying = false;
                setControlsEnabled(true);
                try {
                    get();
                    uninstalled = true;
                    finishedMessage = "Forge is uninstalled.";
                    footer.setText(finishedMessage);
                    refreshLayout();
                    showClose();
                } catch (Exception e) {
                    footer.setText("Uninstall failed: " + rootMessage(e));
                }
            }
        }.execute();
    }

    private void finish() {
        if (!restartCommand.isEmpty()) {
            startForge();
            return;
        }
        // the Update tab is finished, but Settings stays usable
        controlsEnabled = true;
        refreshLayout();
        loadRelease();
        showClose();
    }

    private void showClose() {
        cancelButton.setVisible(false);
        actionButton.setVisible(true);
        actionButton.setText("Close");
        actionButton.setEnabled(true);
        for (var l : actionButton.getActionListeners()) {
            actionButton.removeActionListener(l);
        }
        actionButton.addActionListener(e -> System.exit(0));
    }

    /** Leaving without updating brings back the Forge that started the install manager, unless it is partly updated. */
    private void cancel() {
        if (!restartCommand.isEmpty() && !partlyInstalled) {
            startForge();
        }
        System.exit(0);
    }

    private void startForge() {
        try {
            new ProcessBuilder(launcherCommand()).directory(installDir.toFile()).start();
            System.exit(0);
        } catch (IOException e) {
            footer.setText("Could not start Forge: " + e.getMessage());
            cancelButton.setEnabled(true);
        }
    }

    /** The launcher Forge started from, or that of another installed GUI when that one was removed. */
    private List<String> launcherCommand() {
        try {
            Path requested = Path.of(restartCommand.get(restartCommand.size() - 1));
            if (!requested.isAbsolute() || Files.exists(requested)) {
                return restartCommand;
            }
        } catch (InvalidPathException e) {
            return restartCommand;
        }
        boolean windows = Integration.WINDOWS;
        for (String launcher : List.of("forge", "forge-adventure")) {
            Path exe = installDir.resolve(launcher + ".exe");
            Path sh = installDir.resolve(launcher + ".sh");
            if (windows && Files.isRegularFile(exe)) {
                return List.of(exe.toString());
            }
            if (!windows && Files.isRegularFile(sh)) {
                return List.of("sh", sh.toString());
            }
        }
        return restartCommand;
    }

    private static String rootMessage(Throwable e) {
        while (e.getCause() != null) {
            e = e.getCause();
        }
        return e.getMessage();
    }

    private final class ModuleTableModel extends AbstractTableModel {
        private final String[] columns = {"", "Name", "Module", "Size", "Status"};

        Manifest.Module module(int row) {
            return remote.modules.get(row);
        }

        @Override
        public int getRowCount() {
            return remote == null ? 0 : remote.modules.size();
        }

        @Override
        public int getColumnCount() {
            return columns.length;
        }

        @Override
        public String getColumnName(int col) {
            return columns[col];
        }

        @Override
        public Class<?> getColumnClass(int col) {
            return col == 0 ? Boolean.class : Object.class;
        }

        @Override
        public boolean isCellEditable(int row, int col) {
            return col == 0 && table.isEnabled() && !module(row).required();
        }

        @Override
        public Object getValueAt(int row, int col) {
            Manifest.Module m = module(row);
            Set<String> wanted = UpdatePlan.withDependencies(remote, ticked);
            return switch (col) {
                case 0 -> wanted.contains(m.id());
                case 1 -> m.name();
                case 2 -> m.id();
                case 3 -> megabytes(remote.packs.stream().filter(p -> p.module.equals(m.id())).mapToLong(p -> p.size).sum());
                default -> status(m, wanted);
            };
        }

        @Override
        public void setValueAt(Object value, int row, int col) {
            Manifest.Module m = module(row);
            if (Boolean.TRUE.equals(value)) {
                ticked.add(m.id());
            } else {
                ticked.remove(m.id());
                remote.modules.stream().filter(o -> m.id().equals(o.requires())).forEach(o -> ticked.remove(o.id()));
            }
            fireTableDataChanged();
            refreshFooter();
        }
    }
}
