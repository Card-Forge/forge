package forge.launcher;

import forge.update.AssetManifest;
import forge.update.HttpSource;
import forge.update.IncrementalUpdater;
import forge.update.ReleaseModules;
import forge.util.LogFiles;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.Scrollable;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.UIManager;
import javax.swing.WindowConstants;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.plaf.basic.BasicProgressBarUI;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableCellRenderer;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Image;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

final class LauncherFrame extends JFrame {
    private static final String[] CHANNELS = {"release", "snapshot"};
    private static final String[] CHANNEL_NAMES = {"Release", "Snapshot"};
    private static final String[] CHANNEL_DESCRIPTIONS = {
            "The latest release of Forge.",
            "Automated daily builds with the latest bug fixes, features and cards."};
    private static final Color DANGER = new Color(0xb42318);
    static final Color ACCENT = new Color(0x0b5cad);
    private static final Color ZEBRA = new Color(0xf5f5f5);
    static final Color LINE = new Color(0xdcdcdc);
    static final Color UPDATE_BACKGROUND = new Color(0xeaf2fb);
    static final Color UPDATE_LINE = new Color(0xb9d3ee);
    static final Color UPDATE_TEXT = new Color(0x3d4a57);
    private static final Color ROW_LINE = new Color(0xececec);
    private static final Color PATH_BACKGROUND = new Color(0xf7f7f7);
    private static final Color PATH_LINE = new Color(0xe3e3e3);
    private static final int ICON_SIZE = 64;

    /** @param icon a path in the install folder, or null for the icon bundled in this jar */
    private record Client(String module, String title, String description, String startScript, String icon) { }

    private static final List<Client> CLIENTS = List.of(
            new Client(ReleaseModules.DESKTOP, "Forge Desktop", "Classic desktop user interface", "forge",
                    "res/skins/default/hd_logo.png"),
            new Client(ReleaseModules.MOBILE, "Forge Adventure", "Forge mobile app including Adventure Mode", "forge-adventure",
                    "res/skins/default/adv_logo.png"),
            new Client(ReleaseModules.WEB, "Forge Web", "Modern user interface in your web browser", "forge-web", null),
            new Client(ReleaseModules.EDITOR, "Adventure Mode Editor", "Edit Adventure maps, enemies, items and quests", "adventure-editor", null));
    private static final String USER_DIR_HOLDS = "decks, preferences and saves";
    private static final String CONTENT_DIR_HOLDS = "downloaded card images";
    private static final String NO_RELEASE = "No release can be installed by the launcher yet, so Snapshot is chosen.";
    private static final String CLIENT_RUNNING = "Forge is running.\nClose Forge and Forge Adventure, then try again.";
    private static final String DISCLAIMER = "<html><center>Forge is not affiliated in any way with Wizards of the Coast.<br>"
            + "Forge is open source software, released under the GNU General Public License.</center></html>";
    private static final String FOREIGN_FILES = "<html>Updating deletes Forge files that are not part of this version."
            + " Custom skins, your own Adventure planes and forge.profile.properties are kept.</html>";
    private static final int DIALOG_COLUMNS = 38;
    private static final int[] MEMORY_CHOICES = {0, 2048, 6144, 8192, 12288, 16384};

    private final boolean editableFolder;
    private final List<String> restartCommand;
    private long forgePid;
    private boolean applying;
    private boolean partlyInstalled;
    private Path installDir;
    private String baseUrl;

    private AssetManifest remote;
    private List<AssetManifest.Module> modules = List.of();
    private AssetManifest installed;
    private Set<String> installedModules = Set.of();
    private Map<String, Long> moduleSizes = Map.of();
    private Map<String, Long> changedBytes = Map.of();
    private boolean folderHasFiles;
    private final Set<String> ticked = new HashSet<>();
    private final Set<String> downloading = new HashSet<>();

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
    private final JLabel shortcutsLabel = formLabel("Shortcuts");
    private final JPanel shortcutsRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
    private final JCheckBox startMenuBox = new JCheckBox("Start menu", true);
    private final JCheckBox desktopBox = new JCheckBox("Desktop", true);
    private final JButton actionButton = accentButton("Install");
    private boolean checking = true;

    private final JTabbedPane tabs = new JTabbedPane();
    private final JPanel center = new JPanel(new BorderLayout());
    private final JPanel playPanel = new JPanel(new BorderLayout(0, 12));
    private final JPanel clientRows = new JPanel();
    private final List<JButton> playButtons = new ArrayList<>();
    private final JPanel statusStrip = new JPanel(new BorderLayout(14, 0));
    private final JLabel statusVersions = new JLabel();
    private final JLabel statusUpdate = new JLabel();
    private final JLabel statusRight = formLabel(" ");
    private final JButton playUpdateButton = accentButton("Update");
    /** The Play tab's and the Installer tab's, which open the same list. */
    private final List<JButton> whatsNewLinks = List.of(link("What's new", this::showWhatsNew), link("What's new", this::showWhatsNew));
    private final JButton releaseNotesLink = link("Release notes", this::showReleaseNotes);
    private String releaseError;
    private final JPanel installerPanel = new JPanel(new BorderLayout(0, 12));
    private final CardImagesTab cardImagesTab = new CardImagesTab(this::showCardImagesStatus);
    /** What the Card Images tab is doing, or null. Nothing may change the files it uses until it ends. */
    private String cardImagesStatus;
    private final JPanel settingsPanel = new JPanel();
    private UserData userData;
    private boolean controlsEnabled = true;
    private final JTextArea installDirValue = pathBox();
    private final JTextArea userDirValue = pathBox();
    private final JTextArea contentDirValue = pathBox();
    private final JButton openInstallButton = new JButton("Open");
    private final JButton openUserButton = new JButton("Open");
    private final JButton openContentButton = new JButton("Open");
    private final JCheckBox startMenuSetting = new JCheckBox("Start menu");
    private final JCheckBox desktopSetting = new JCheckBox("Desktop");
    private final JButton uninstallButton = new JButton("Uninstall...");
    private final JButton repairButton = new JButton("Repair");
    /** Whether the footer's Install or Update has something to do and room to do it. */
    private boolean canApply;
    private final JButton changeUserButton = new JButton("Change...");
    private final JButton changeContentButton = new JButton("Change...");
    private final JButton resetPreferencesButton = new JButton("Reset preferences...");
    private final JPanel helpPanel = new JPanel();
    private final JButton exportLogsButton = new JButton("Export Logs");
    private final JLabel exportResult = formLabel(" ");

    /** The screens a first install steps through; once Forge is installed the tabs replace them. */
    private enum Step { WELCOME, MODULES, FOLDERS, INSTALLING }
    private Step step = Step.WELCOME;
    private boolean inFlow;
    private final JPanel flowPanel = new JPanel(new CardLayout());
    private final JPanel moduleRows = new JPanel();
    private final JPanel channels = clear(new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0)));
    private final JPanel formChannelHolder = clear(new JPanel(new BorderLayout()));
    private final JPanel flowChannelHolder = clear(new JPanel(new BorderLayout()));
    private final JTextArea flowUserDir = pathBox();
    private final JTextArea flowContentDir = pathBox();
    private final JButton browseUserButton = new JButton("Browse...");
    private final JButton browseContentButton = new JButton("Browse...");
    private final JCheckBox portableBox = new JCheckBox("Keep all data in the install folder (portable)");
    private final JLabel flowWarning = new JLabel(FOREIGN_FILES);
    // the data folders picked on the Folders screen, or null for Forge's defaults
    private Path chosenUserDir;
    private Path chosenContentDir;
    private final JButton nextButton = accentButton("Next");
    private final JButton backButton = new JButton("Back");
    private final JButton cancelButton = new JButton("Cancel");
    private volatile boolean cancelRequested;
    /** Whether an install or update is running, which shows the Installing screen in place of the tabs too. */
    private boolean installing;
    private final JLabel installingTitle = new JLabel(" ");
    private final JLabel installingModules = new JLabel(" ");
    private final InstallSteps installSteps = new InstallSteps();
    private final JLabel installingText = new JLabel(" ");

    /** @param forgePid the Forge process to wait for before changing any file, or -1 */
    LauncherFrame(Path installDir, boolean editableFolder, String channel, long forgePid, List<String> restartCommand,
                        boolean openSettings) {
        super("Forge Launcher");
        this.forgePid = forgePid;
        this.installDir = installDir;
        this.editableFolder = editableFolder;
        this.restartCommand = restartCommand;
        this.baseUrl = Main.baseUrl(channel);

        JLabel title = new JLabel("Forge Launcher");
        title.setFont(title.getFont().deriveFont(Font.BOLD, title.getFont().getSize2D() + 7));
        installerPanel.setBorder(BorderFactory.createEmptyBorder(14, 16, 14, 16));
        installerPanel.setBackground(Color.WHITE);
        installerPanel.add(buildForm(channel), BorderLayout.NORTH);
        installerPanel.add(buildTable(), BorderLayout.CENTER);
        buildPlay();
        buildSettings();
        buildHelp();
        buildFlow();
        // the system tabs are sized for dense dialogs, but these three are the window's main navigation
        UIManager.put("TabbedPane.tabInsets", new Insets(4, 14, 4, 14));
        // the bold label marks the selected tab, so the dotted focus outline only adds noise
        UIManager.put("TabbedPane.focus", new Color(0, 0, 0, 0));
        tabs.updateUI();
        tabs.setFont(tabs.getFont().deriveFont(tabs.getFont().getSize2D() + 1));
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
        } else if (!restartCommand.isEmpty() && tabs.getTabCount() > 1) {
            // a client handed over to update itself
            tabs.setSelectedComponent(installerPanel);
        }

        // closing mid-install would leave Forge half replaced, so the window stays open until the install ends
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (!applying) {
                    close();
                }
            }
        });
        setSize(680, 620);
        setLocationRelativeTo(null);
        loadRelease();
    }

    private JPanel buildForm(String channel) {
        JPanel form = clear(new JPanel(new GridBagLayout()));
        JPanel installedRow = clear(new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0)));
        installedRow.add(installedValue);
        installedRow.add(releaseNotesLink);
        addRow(form, 1, installedLabel, installedRow);
        JPanel available = clear(new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0)));
        available.add(availableValue);
        available.add(whatsNewLinks.get(1));
        addRow(form, 2, formLabel("Available"), available);
        int selected = channel.equalsIgnoreCase("release") ? 0 : 1;
        channelBox.setSelectedIndex(selected);
        channelDescription.setText(CHANNEL_DESCRIPTIONS[selected]);
        channelBox.addActionListener(e -> {
            int index = channelBox.getSelectedIndex();
            channelDescription.setText(CHANNEL_DESCRIPTIONS[index]);
            switchChannel(CHANNELS[index]);
        });
        channels.add(channelBox);
        channels.add(Box.createHorizontalStrut(12));
        channels.add(channelDescription);
        addRow(form, 3, formLabel("Release channel"), formChannelHolder);
        installedLabel.setVisible(false);
        installedValue.setVisible(false);
        return form;
    }

    private void buildPlay() {
        playPanel.setBorder(BorderFactory.createEmptyBorder(14, 16, 14, 16));
        playPanel.setBackground(Color.WHITE);
        clientRows.setLayout(new BoxLayout(clientRows, BoxLayout.Y_AXIS));
        clientRows.setBackground(Color.WHITE);
        JPanel rowsHolder = clear(new JPanel(new BorderLayout()));
        rowsHolder.add(clientRows, BorderLayout.NORTH);
        playPanel.add(rowsHolder, BorderLayout.CENTER);

        JPanel text = clear(new JPanel());
        text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
        text.add(statusVersions);
        text.add(Box.createVerticalStrut(2));
        text.add(statusUpdate);
        statusUpdate.setFont(statusUpdate.getFont().deriveFont(Font.BOLD));
        JPanel right = clear(new JPanel(new GridBagLayout()));
        right.add(statusRight);
        right.add(whatsNewLinks.get(0));
        right.add(playUpdateButton);
        statusStrip.add(text, BorderLayout.CENTER);
        statusStrip.add(right, BorderLayout.EAST);
        playUpdateButton.addActionListener(e -> startUpdate(installedModules));
        playPanel.add(statusStrip, BorderLayout.SOUTH);
    }

    /** One row for each installed client, and below them what is installed and whether an update is waiting. */
    private void refreshPlay() {
        clientRows.removeAll();
        playButtons.clear();
        List<Client> clients = CLIENTS.stream().filter(c -> installedModules.contains(c.module())).toList();
        for (Client client : clients) {
            clientRows.add(clientRow(client, client == clients.get(clients.size() - 1)));
        }
        clientRows.setBorder(clients.isEmpty() ? null : BorderFactory.createLineBorder(LINE, 1, true));

        String channel = CHANNEL_NAMES[channelBox.getSelectedIndex()];
        statusVersions.setText(installed == null ? "Release channel: " + channel
                : "Installed: " + (installed.version() == null ? "" : installed.version()) + "      Release channel: " + channel);
        long bytes = remote == null || installed == null ? 0
                : Release.withDependencies(remote, installedModules).stream().mapToLong(m -> changedBytes.getOrDefault(m, 0L)).sum();
        boolean update = !checking && bytes > 0 && cardImagesStatus == null;
        statusUpdate.setVisible(update);
        statusUpdate.setText(update ? "Update available: " + remote.version() + ", about " + megabytes(bytes) : "");
        playUpdateButton.setVisible(update);
        boolean whatsNew = !checking && bytes > 0 && remote.files().containsKey(WhatsNew.FILE);
        // the Play tab's status strip gives way to the card images status, the Installer tab's version does not
        whatsNewLinks.get(0).setVisible(whatsNew && update);
        whatsNewLinks.get(1).setVisible(whatsNew);
        statusRight.setVisible(!update);
        statusRight.setText(cardImagesStatus != null ? cardImagesStatus : releaseError != null ? "Could not check for updates" : checking ? "Checking for updates..." : "Up to date");
        statusRight.setToolTipText(releaseError);
        statusRight.setForeground(cardImagesStatus != null ? ACCENT : UIManager.getColor("Label.disabledForeground"));
        statusStrip.setOpaque(update);
        statusStrip.setBackground(UPDATE_BACKGROUND);
        statusVersions.setForeground(update ? UPDATE_TEXT : UIManager.getColor("Label.foreground"));
        statusStrip.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(update ? UPDATE_LINE : LINE, 1, true),
                BorderFactory.createEmptyBorder(10, 14, 10, 14)));
        setPlayEnabled(controlsEnabled);
        playPanel.revalidate();
        playPanel.repaint();
    }

    private JPanel clientRow(Client client, boolean last) {
        JPanel row = new JPanel(new BorderLayout(16, 0));
        row.setBackground(Color.WHITE);
        row.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, last ? 0 : 1, 0, ROW_LINE),
                BorderFactory.createEmptyBorder(12, 14, 12, 14)));
        row.add(new JLabel(clientIcon(client, ICON_SIZE)), BorderLayout.WEST);

        JPanel text = clear(new JPanel());
        text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
        JLabel title = new JLabel(client.title());
        title.setFont(title.getFont().deriveFont(Font.BOLD, title.getFont().getSize2D() + 2));
        text.add(Box.createVerticalGlue());
        // stretched, since a bold label's measured width can be a pixel short of what it draws
        title.setMaximumSize(new Dimension(Integer.MAX_VALUE, title.getPreferredSize().height));
        text.add(title);
        JLabel subtitle = formLabel(client.description());
        subtitle.setMaximumSize(new Dimension(Integer.MAX_VALUE, subtitle.getPreferredSize().height));
        text.add(Box.createVerticalStrut(3));
        text.add(subtitle);
        String options = describe(JavaOptions.read(installDir, client.startScript()));
        if (options != null) {
            JLabel custom = new JLabel(options);
            custom.setForeground(ACCENT);
            custom.setMaximumSize(new Dimension(Integer.MAX_VALUE, custom.getPreferredSize().height));
            text.add(custom);
        }
        text.add(Box.createVerticalGlue());
        row.add(text, BorderLayout.CENTER);

        boolean editor = ReleaseModules.EDITOR.equals(client.module());
        JButton play = editor ? new JButton("Open") : accentButton("Play");
        play.setPreferredSize(new Dimension(120, editor ? 36 : 44));
        play.addActionListener(e -> startClient(client));
        playButtons.add(play);
        JButton cog = new JButton(new CogIcon(18));
        cog.setToolTipText("Java options");
        cog.getAccessibleContext().setAccessibleName("Java options for " + client.title());
        cog.setPreferredSize(new Dimension(36, 36));
        cog.addActionListener(e -> showJavaOptions(client));
        playButtons.add(cog);
        JPanel holder = clear(new JPanel(new GridBagLayout()));
        holder.add(cog);
        holder.add(Box.createHorizontalStrut(8));
        holder.add(play);
        row.add(holder, BorderLayout.EAST);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, row.getPreferredSize().height));
        return row;
    }

    /** The system look and feel ignores a button's background, so this one paints its own fill. */
    static JButton accentButton(String text) {
        JButton button = new JButton(text) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                Color fill = !isEnabled() ? LINE : getModel().isPressed() ? ACCENT.darker().darker()
                        : getModel().isRollover() ? ACCENT.darker() : ACCENT;
                g2.setColor(fill);
                g2.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
                g2.dispose();
                super.paintComponent(g);
            }
        };
        button.setContentAreaFilled(false);
        button.setBorderPainted(false);
        button.setFocusPainted(false);
        button.setRolloverEnabled(true);
        button.setOpaque(false);
        button.setForeground(Color.WHITE);
        button.setFont(button.getFont().deriveFont(Font.BOLD, button.getFont().getSize2D() + 1));
        button.setBorder(BorderFactory.createEmptyBorder(6, 18, 6, 18));
        return button;
    }

    /** The system bar draws in its own green, so this one takes the accent colour like the buttons. */
    static JProgressBar accentBar() {
        JProgressBar bar = new JProgressBar(0, 100);
        bar.setUI(new BasicProgressBarUI() {
            // no gaps between cells, so the bar fills solidly
            @Override
            protected int getCellSpacing() {
                return 0;
            }
        });
        bar.setForeground(ACCENT);
        bar.setBackground(Color.WHITE);
        bar.setBorder(BorderFactory.createLineBorder(UPDATE_LINE));
        bar.setBorderPainted(true);
        return bar;
    }

    /** The installed client's own icon, or before it is installed the copy the launcher carries. */
    private Icon clientIcon(Client client, int size) {
        Image image = null;
        if (client.icon() != null) {
            Path file = installDir.resolve(client.icon());
            if (Files.isRegularFile(file)) {
                image = new ImageIcon(file.toString()).getImage();
            }
        }
        URL bundled = LauncherFrame.class.getResource(client.startScript() + ".png");
        if (image == null && bundled != null) {
            image = new ImageIcon(bundled).getImage();
        }
        return image == null ? blankIcon(size) : new ScaledIcon(trimmed(image), size);
    }

    /** Cuts the image's transparent margins, which differ between icons, and centres what is left on a square. */
    private static Image trimmed(Image image) {
        int w = image.getWidth(null);
        int h = image.getHeight(null);
        if (w <= 0 || h <= 0) {
            return image;
        }
        BufferedImage source = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = source.createGraphics();
        g.drawImage(image, 0, 0, null);
        g.dispose();
        int left = w, top = h, right = -1, bottom = -1;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if ((source.getRGB(x, y) >>> 24) > 8) {
                    left = Math.min(left, x);
                    right = Math.max(right, x);
                    top = Math.min(top, y);
                    bottom = Math.max(bottom, y);
                }
            }
        }
        if (right < 0) {
            return image;
        }
        int cw = right - left + 1;
        int ch = bottom - top + 1;
        int side = Math.max(cw, ch);
        BufferedImage square = new BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB);
        g = square.createGraphics();
        g.drawImage(source.getSubimage(left, top, cw, ch), (side - cw) / 2, (side - ch) / 2, null);
        g.dispose();
        return square;
    }

    private static Icon blankIcon(int size) {
        return new ImageIcon(new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB));
    }

    /**
     * Shrinks the image to the pixels it takes on screen, which depend on the system's scaling, and caches that. A copy
     * shrunk to the icon's own size blurs once the system enlarges it, and one large step down breaks thin lines.
     */
    private static final class ScaledIcon implements Icon {
        private final Image image;
        private final int size;
        private Image scaled;
        private int scaledPixels;

        ScaledIcon(Image image, int size) {
            this.image = image;
            this.size = size;
        }

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            int pixels = (int) Math.round(size * g2.getTransform().getScaleX());
            if (pixels != scaledPixels) {
                // ImageIcon waits for the scaled image, which would otherwise draw blank the first time
                scaled = new ImageIcon(image.getScaledInstance(pixels, pixels, Image.SCALE_AREA_AVERAGING)).getImage();
                scaledPixels = pixels;
            }
            g2.drawImage(scaled, x, y, size, size, c);
            g2.dispose();
        }

        @Override
        public int getIconWidth() {
            return size;
        }

        @Override
        public int getIconHeight() {
            return size;
        }
    }

    /** Drawn as a shape, so it stays sharp when the system scales the window. */
    record CogIcon(int size) implements Icon {
        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            double r = size / 2.0;
            Area cog = new Area(new Ellipse2D.Double(-r * 0.72, -r * 0.72, r * 1.44, r * 1.44));
            Shape tooth = new RoundRectangle2D.Double(-r * 0.2, -r, r * 0.4, r * 0.5, r * 0.12, r * 0.12);
            for (int i = 0; i < 8; i++) {
                cog.add(new Area(AffineTransform.getRotateInstance(i * Math.PI / 4).createTransformedShape(tooth)));
            }
            cog.subtract(new Area(new Ellipse2D.Double(-r * 0.3, -r * 0.3, r * 0.6, r * 0.6)));
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.translate(x + r, y + r);
            g2.setColor(c.isEnabled() ? new Color(0x555555) : LINE);
            g2.fill(cog);
            g2.dispose();
        }

        @Override
        public int getIconWidth() {
            return size;
        }

        @Override
        public int getIconHeight() {
            return size;
        }
    }

    private void setPlayEnabled(boolean enabled) {
        playButtons.forEach(b -> b.setEnabled(enabled || cardImagesStatus != null));
        playUpdateButton.setEnabled(enabled && !applying);
    }

    private void startClient(Client client) {
        try {
            JavaOptions options = JavaOptions.read(installDir, client.startScript());
            List<String> command = options.isDefault() ? startCommand(client.startScript())
                    : options.command(Integration.java(), startScript(client));
            new ProcessBuilder(command).directory(installDir.toFile()).start();
            if (cardImagesStatus == null) {
                System.exit(0);
            }
        } catch (IOException e) {
            JOptionPane.showMessageDialog(this, "Could not start " + client.title() + ": " + e.getMessage(),
                    "Forge Launcher", JOptionPane.ERROR_MESSAGE);
        }
    }

    /** Drawn as a link, since it opens a list to read rather than changing anything. */
    private static JButton link(String text, Runnable action) {
        JButton link = new JButton("<html><u>" + text + "</u></html>");
        link.setBorderPainted(false);
        link.setContentAreaFilled(false);
        link.setBorder(BorderFactory.createEmptyBorder(0, 12, 0, 12));
        link.setForeground(ACCENT);
        link.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        link.addActionListener(e -> action.run());
        link.setVisible(false);
        return link;
    }

    /** Lists the commits the waiting update adds, read from its changelog and the installed one. */
    private void showWhatsNew() {
        AssetManifest.Entry entry = remote.files().get(WhatsNew.FILE);
        String version = remote.version();
        Path installedFile = installDir.resolve(WhatsNew.FILE);
        HttpSource source = new HttpSource(baseUrl, Proxy.NO_PROXY);
        whatsNewLinks.forEach(link -> link.setEnabled(false));
        setCursor(Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR));
        new SwingWorker<WhatsNew.Result, Void>() {
            @Override
            protected WhatsNew.Result doInBackground() throws IOException {
                String release = new String(IncrementalUpdater.download(source, entry), StandardCharsets.UTF_8);
                String installed = Files.isRegularFile(installedFile) ? Files.readString(installedFile, StandardCharsets.UTF_8) : null;
                return WhatsNew.between(installed, release);
            }

            @Override
            protected void done() {
                whatsNewLinks.forEach(link -> link.setEnabled(true));
                setCursor(Cursor.getDefaultCursor());
                try {
                    showChanges("What's new", version, get());
                } catch (Exception e) {
                    JOptionPane.showMessageDialog(LauncherFrame.this, "Could not read the changes: " + rootMessage(e),
                            "Forge Launcher", JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }

    private void showChanges(String title, String version, WhatsNew.Result result) {
        JDialog dialog = new JDialog(this, title, true);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        dialog.getRootPane().registerKeyboardAction(e -> dialog.dispose(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        int count = result.changes().size();
        JLabel heading = new JLabel(count == 0 ? "No changes are listed for " + version + "."
                : count + (count == 1 ? " change" : " changes") + (result.sinceInstalled() ? " since your version" : " since the last release"));
        heading.setFont(heading.getFont().deriveFont(Font.BOLD));
        heading.setBorder(BorderFactory.createEmptyBorder(14, 16, 10, 16));

        JPanel rows = new JPanel();
        rows.setLayout(new BoxLayout(rows, BoxLayout.Y_AXIS));
        rows.setBackground(Color.WHITE);
        for (int i = 0; i < count; i++) {
            rows.add(changeRow(result.changes().get(i), rowBackground(i)));
        }
        JPanel rowsHolder = new WidthTrackingPanel();
        rowsHolder.setBackground(Color.WHITE);
        rowsHolder.add(rows, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(rowsHolder, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createEmptyBorder(0, 16, 0, 16),
                BorderFactory.createLineBorder(LINE, 1, true)));
        scroll.setPreferredSize(new Dimension(560, 400));
        scroll.getViewport().setBackground(Color.WHITE);

        JButton close = new JButton("Close");
        close.addActionListener(e -> dialog.dispose());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        buttons.setBorder(BorderFactory.createEmptyBorder(12, 16, 16, 16));
        buttons.add(close);

        dialog.getContentPane().add(heading, BorderLayout.NORTH);
        dialog.getContentPane().add(scroll, BorderLayout.CENTER);
        dialog.getContentPane().add(buttons, BorderLayout.SOUTH);
        dialog.getRootPane().setDefaultButton(close);
        // otherwise the first row's arrow takes focus and opens the list marked with a focus outline
        dialog.addWindowListener(new WindowAdapter() {
            @Override
            public void windowOpened(WindowEvent e) {
                close.requestFocusInWindow();
            }
        });
        dialog.pack();
        dialog.setLocationRelativeTo(this);
        SwingUtilities.invokeLater(() -> scroll.getVerticalScrollBar().setValue(0));
        dialog.setVisible(true);
    }

    /** A commit's title and date, which open to its message when it has one. */
    private static JPanel changeRow(WhatsNew.Change change, Color background) {
        JPanel row = new JPanel(new BorderLayout(0, 4));
        row.setBackground(background);
        row.setBorder(BorderFactory.createEmptyBorder(7, 6, 7, 12));
        JPanel header = clear(new JPanel(new BorderLayout(6, 0)));
        JTextArea title = hint(change.title());
        title.setForeground(UIManager.getColor("Label.foreground"));
        header.add(title, BorderLayout.CENTER);
        header.add(formLabel(change.date()), BorderLayout.EAST);
        row.add(header, BorderLayout.NORTH);

        JButton toggle = new JButton(new ChevronIcon(false));
        toggle.setBorderPainted(false);
        toggle.setContentAreaFilled(false);
        // at the top and as tall as one line, so it sits beside the title's first line when the title wraps
        int pad = Math.max(0, (title.getFontMetrics(title.getFont()).getHeight() - ChevronIcon.SIZE) / 2);
        toggle.setBorder(BorderFactory.createEmptyBorder(pad, 4, pad, 4));
        JPanel toggleHolder = clear(new JPanel(new BorderLayout()));
        toggleHolder.add(toggle, BorderLayout.NORTH);
        header.add(toggleHolder, BorderLayout.WEST);
        if (change.details().isEmpty()) {
            // keeps the titles in line with those that open
            toggle.setIcon(blankIcon(ChevronIcon.SIZE));
            toggle.setEnabled(false);
            toggle.setFocusable(false);
            return row;
        }
        JTextArea details = hint(change.details());
        details.setBorder(BorderFactory.createEmptyBorder(0, toggle.getPreferredSize().width + 6, 2, 0));
        details.setVisible(false);
        row.add(details, BorderLayout.CENTER);
        toggle.getAccessibleContext().setAccessibleName("Show details: " + change.title());
        Runnable flip = () -> {
            boolean open = !details.isVisible();
            details.setVisible(open);
            toggle.setIcon(new ChevronIcon(open));
            toggle.getAccessibleContext().setAccessibleName((open ? "Hide details: " : "Show details: ") + change.title());
            row.revalidate();
        };
        toggle.addActionListener(e -> flip.run());
        MouseAdapter click = new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                // a double click would open and close it again
                if (e.getClickCount() == 1) {
                    flip.run();
                }
            }
        };
        for (Component c : List.of(header, title)) {
            c.addMouseListener(click);
            c.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }
        return row;
    }

    /** Takes the scroll pane's width, so opened text wraps instead of pushing the dates out of view. */
    private static final class WidthTrackingPanel extends JPanel implements Scrollable {
        WidthTrackingPanel() {
            super(new BorderLayout());
        }

        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
            return 16;
        }

        @Override
        public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
            return visible.height;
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

    /** A triangle that points right when closed and down when open. */
    record ChevronIcon(boolean open) implements Icon {
        static final int SIZE = 12;

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.translate(x, y);
            g2.setColor(new Color(0x555555));
            Path2D arrow = new Path2D.Double();
            if (open) {
                arrow.moveTo(2, 4);
                arrow.lineTo(10, 4);
                arrow.lineTo(6, 9);
            } else {
                arrow.moveTo(4, 2);
                arrow.lineTo(9, 6);
                arrow.lineTo(4, 10);
            }
            arrow.closePath();
            g2.fill(arrow);
            g2.dispose();
        }

        @Override
        public int getIconWidth() {
            return SIZE;
        }

        @Override
        public int getIconHeight() {
            return SIZE;
        }
    }

    private void showCardImagesStatus(String status) {
        boolean changed = (status == null) != (cardImagesStatus == null);
        cardImagesStatus = status;
        if (changed) {
            setControlsEnabled(status == null);
            refreshPlay();
        } else if (status != null) {
            statusRight.setText(status);
        }
    }

    /** Any client will do, since each jar holds the same card data and download code. */
    private Path clientJar() throws IOException {
        for (Client client : CLIENTS) {
            if (Files.isRegularFile(installDir.resolve(client.startScript() + ".sh"))) {
                return installDir.resolve(startScript(client).jar());
            }
        }
        throw new FileNotFoundException("No client is installed");
    }

    /** Every install has the .sh script whatever the system, so it is the one read for the client's Java arguments. */
    private JavaOptions.StartScript startScript(Client client) throws IOException {
        return JavaOptions.StartScript.read(installDir.resolve(client.startScript() + ".sh"));
    }

    /** What the Play tab shows under a client with Java options of its own, or null. */
    private static String describe(JavaOptions options) {
        List<String> parts = new ArrayList<>();
        if (options.memory() > 0) {
            parts.add(memoryName(options.memory()) + " memory");
        }
        int count = options.arguments().isBlank() ? 0 : options.arguments().trim().split("\\s+").length;
        if (count > 0) {
            parts.add(count + (count == 1 ? " extra argument" : " extra arguments"));
        }
        return parts.isEmpty() ? null : "Java options: " + String.join(", ", parts);
    }

    private static String memoryName(int megabytes) {
        return megabytes == 0 ? "Default (4 GB)" : megabytes / 1024 + " GB";
    }

    private void showJavaOptions(Client client) {
        JavaOptions saved = JavaOptions.read(installDir, client.startScript());
        JDialog dialog = new JDialog(this, client.title() + ": Java options", true);
        JComboBox<String> memory = new JComboBox<>();
        for (int m : MEMORY_CHOICES) {
            memory.addItem(memoryName(m));
        }
        memory.setSelectedItem(memoryName(saved.memory()));
        JTextArea arguments = new JTextArea(saved.arguments(), 3, DIALOG_COLUMNS);
        arguments.setLineWrap(true);
        arguments.setWrapStyleWord(true);
        arguments.setFont(UIManager.getFont("TextField.font"));
        JTextArea command = pathBox();
        command.setWrapStyleWord(true);
        command.setColumns(DIALOG_COLUMNS);
        command.setRows(3);
        Supplier<JavaOptions> chosen = () -> new JavaOptions(MEMORY_CHOICES[memory.getSelectedIndex()], arguments.getText());
        Runnable preview = () -> {
            try {
                JavaOptions.StartScript script = new JavaOptions.StartScript(List.of("[the client's own arguments]"), startScript(client).jar());
                command.setText(String.join(" ", chosen.get().command("java", script)));
            } catch (IOException e) {
                command.setText("Could not read " + client.startScript() + ".sh: " + e.getMessage());
            }
        };
        memory.addActionListener(e -> preview.run());
        arguments.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                preview.run();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                preview.run();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                preview.run();
            }
        });
        preview.run();

        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(16, 16, 8, 16));
        JScrollPane argumentsBox = new JScrollPane(arguments, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        JPanel memoryValue = clear(new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0)));
        memoryValue.add(memory);
        addRow(form, 0, formLabel("Maximum memory"), memoryValue);
        addRow(form, 1, new JLabel(), hint("Forge uses 4 GB unless you choose otherwise."));
        addRow(form, 2, formLabel("Extra Java arguments"), argumentsBox);
        addRow(form, 3, new JLabel(), hint("Added after the arguments Forge needs to run. Separate them with spaces or line breaks."));
        addRow(form, 4, formLabel("Command"), command);

        JButton restore = new JButton("Restore defaults");
        restore.addActionListener(e -> {
            memory.setSelectedIndex(0);
            arguments.setText("");
        });
        JButton cancel = new JButton("Cancel");
        cancel.addActionListener(e -> dialog.dispose());
        JButton save = new JButton("Save");
        save.addActionListener(e -> {
            // java takes the first word without a dash as the class to run, so the client would not start
            String stray = chosen.get().extra().stream().filter(a -> !a.startsWith("-")).findFirst().orElse(null);
            if (stray != null) {
                JOptionPane.showMessageDialog(dialog, "Java arguments start with a dash: " + stray,
                        "Forge Launcher", JOptionPane.ERROR_MESSAGE);
                return;
            }
            try {
                chosen.get().write(installDir, client.startScript());
                dialog.dispose();
                refreshPlay();
            } catch (IOException ex) {
                JOptionPane.showMessageDialog(dialog, "Could not save the Java options: " + ex.getMessage(),
                        "Forge Launcher", JOptionPane.ERROR_MESSAGE);
            }
        });
        JPanel buttons = new JPanel(new BorderLayout());
        buttons.setBorder(BorderFactory.createEmptyBorder(8, 16, 16, 16));
        buttons.add(restore, BorderLayout.WEST);
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        right.add(cancel);
        right.add(save);
        buttons.add(right, BorderLayout.EAST);

        dialog.getContentPane().add(form, BorderLayout.NORTH);
        dialog.getContentPane().add(buttons, BorderLayout.SOUTH);
        dialog.getRootPane().setDefaultButton(save);
        dialog.pack();
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    /** Grey text that wraps to its column instead of running out of the dialog. */
    private static JTextArea hint(String text) {
        JTextArea hint = new JTextArea(text);
        hint.setEditable(false);
        hint.setFocusable(false);
        hint.setLineWrap(true);
        hint.setWrapStyleWord(true);
        // a fixed width, since wrapped text can only report its height once its width is known
        hint.setColumns(DIALOG_COLUMNS);
        hint.setOpaque(false);
        hint.setBorder(null);
        hint.setFont(UIManager.getFont("Label.font"));
        hint.setForeground(UIManager.getColor("Label.disabledForeground"));
        return hint;
    }

    /** Windows clients start through their .exe, or the .cmd script where there is none; other systems through the .sh script. */
    private List<String> startCommand(String startScript) {
        if (Integration.WINDOWS) {
            Path exe = installDir.resolve(startScript + ".exe");
            return Files.isRegularFile(exe) ? List.of(exe.toString())
                    : List.of("cmd", "/c", installDir.resolve(startScript + ".cmd").toString());
        }
        return List.of("sh", installDir.resolve(startScript + ".sh").toString());
    }

    private void buildSettings() {
        settingsPanel.setLayout(new BoxLayout(settingsPanel, BoxLayout.Y_AXIS));
        settingsPanel.setBorder(BorderFactory.createEmptyBorder(14, 16, 14, 16));
        settingsPanel.setBackground(Color.WHITE);

        JPanel folders = clear(new JPanel());
        folders.setLayout(new BoxLayout(folders, BoxLayout.Y_AXIS));
        folders.setBorder(BorderFactory.createLineBorder(LINE, 1, true));
        folders.add(folderRow("Install folder", installDirValue, null, false, () -> installDir,
                openInstallButton, uninstallButton));
        folders.add(folderRow("User directory", userDirValue, "The user directory holds your " + USER_DIR_HOLDS + ".", false,
                () -> userData.userDir(), openUserButton, changeUserButton));
        folders.add(folderRow("Content directory", contentDirValue, "The content directory holds " + CONTENT_DIR_HOLDS + ".", true,
                () -> userData.contentDir(), openContentButton, changeContentButton));
        uninstallButton.setForeground(DANGER);
        uninstallButton.addActionListener(e -> startUninstall());
        changeUserButton.addActionListener(e -> changeDataFolder("user directory", UserData.USER_KEY, userData.userDir(),
                userData.canDeleteUserDir(installDir), UserData.USER_MARKER, "your " + USER_DIR_HOLDS));
        changeContentButton.addActionListener(e -> changeDataFolder("content directory", UserData.CONTENT_KEY,
                userData.contentDir(), userData.canDeleteContentDir(installDir), UserData.CONTENT_MARKER, CONTENT_DIR_HOLDS));
        addSection(settingsPanel, "Folders", folders);

        if (Integration.isSupported()) {
            JPanel shortcuts = checkboxRow(new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0)), startMenuSetting, desktopSetting);
            startMenuSetting.addActionListener(e -> changeShortcuts());
            desktopSetting.addActionListener(e -> changeShortcuts());
            addSection(settingsPanel, "Shortcuts", shortcuts, formLabel("Adds a Forge Launcher shortcut. Changes apply straight away."));
        }
        JPanel reset = clear(new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0)));
        reset.add(resetPreferencesButton);
        reset.add(Box.createHorizontalStrut(12));
        reset.add(formLabel("Returns Forge's settings to their defaults. Decks, saves and card images are kept."));
        resetPreferencesButton.addActionListener(e -> resetPreferences());
        addSection(settingsPanel, "Preferences", reset);
        settingsPanel.add(Box.createVerticalGlue());
    }

    private Path preferencesFile() {
        return userData.userDir().resolve("preferences").resolve("forge.preferences");
    }

    private void resetPreferences() {
        if (warnIfClientRunning(this, installDir)) {
            return;
        }
        if (JOptionPane.showConfirmDialog(this, "This will reset all preferences to their defaults.\n\nReset preferences?",
                "Reset preferences", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE) != JOptionPane.YES_OPTION) {
            return;
        }
        Path file = preferencesFile();
        runLocked("The preferences could not be reset", () -> Files.deleteIfExists(file));
    }

    /** Says so when a client is running from this folder, which would hold files open or write them back on exit. */
    static boolean warnIfClientRunning(Component parent, Path installDir) {
        try {
            if (!Release.clientRunning(installDir)) {
                return false;
            }
        } catch (IOException e) {
            return false;
        }
        JOptionPane.showMessageDialog(parent, CLIENT_RUNNING, "Forge Launcher", JOptionPane.WARNING_MESSAGE);
        return true;
    }

    private void buildHelp() {
        helpPanel.setLayout(new BoxLayout(helpPanel, BoxLayout.Y_AXIS));
        helpPanel.setBorder(BorderFactory.createEmptyBorder(14, 16, 14, 16));
        helpPanel.setBackground(Color.WHITE);

        JPanel links = clear(new JPanel());
        links.setLayout(new BoxLayout(links, BoxLayout.Y_AXIS));
        links.setBorder(BorderFactory.createLineBorder(LINE, 1, true));
        // every row's button takes the wider label's width, so the buttons line up
        int buttonWidth = Math.max(new JButton("Join").getPreferredSize().width, new JButton("Open").getPreferredSize().width);
        links.add(linkRow("discord.png", "Forge Discord", "Ask questions, share feedback, and chat with other players.",
                "Join", "https://discord.gg/HcPJNyD66a", buttonWidth, false));
        links.add(linkRow("guide.png", "Forge User Guide",
                "Help with running Forge and understanding its settings.",
                "Open", "https://github.com/Card-Forge/forge/wiki/User-Guide", buttonWidth, false));
        links.add(linkRow("github.png", "GitHub", "Report a bug, follow what is being worked on, or read the source code.",
                "Open", "https://github.com/Card-Forge/forge", buttonWidth, true));
        addSection(helpPanel, "Links", links);

        JPanel logs = clear(new JPanel(new BorderLayout(12, 6)));
        logs.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(LINE, 1, true),
                BorderFactory.createEmptyBorder(10, 12, 10, 12)));
        logs.add(new JLabel("Export forge.log files and network debug logs to Downloads folder as a zip"), BorderLayout.CENTER);
        logs.add(exportLogsButton, BorderLayout.EAST);
        logs.add(exportResult, BorderLayout.SOUTH);
        exportResult.setVisible(false);
        exportLogsButton.addActionListener(e -> exportLogs());
        addSection(helpPanel, "Logs", logs);

        helpPanel.add(Box.createVerticalGlue());
        JLabel disclaimer = formLabel(DISCLAIMER);
        disclaimer.setHorizontalAlignment(JLabel.CENTER);
        disclaimer.setAlignmentX(LEFT_ALIGNMENT);
        disclaimer.setMaximumSize(new Dimension(Integer.MAX_VALUE, disclaimer.getPreferredSize().height));
        helpPanel.add(disclaimer);
    }

    private JPanel linkRow(String icon, String name, String description, String action, String url, int buttonWidth, boolean last) {
        JPanel row = clear(new JPanel(new BorderLayout(12, 0)));
        row.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, last ? 0 : 1, 0, ROW_LINE),
                BorderFactory.createEmptyBorder(10, 12, 10, 12)));
        row.add(new JLabel(new ScaledIcon(new ImageIcon(LauncherFrame.class.getResource(icon)).getImage(), 28)), BorderLayout.WEST);
        JLabel title = new JLabel(name);
        title.setFont(title.getFont().deriveFont(Font.BOLD));
        JPanel text = clear(new JPanel(new BorderLayout(0, 2)));
        text.add(title, BorderLayout.NORTH);
        text.add(formLabel("<html>" + description + "</html>"), BorderLayout.CENTER);
        row.add(text, BorderLayout.CENTER);
        JButton open = new JButton(action);
        open.addActionListener(e -> {
            try {
                Desktop.getDesktop().browse(URI.create(url));
            } catch (IOException | UnsupportedOperationException ex) {
                JOptionPane.showMessageDialog(this, "Could not open " + url, "Forge Launcher", JOptionPane.ERROR_MESSAGE);
            }
        });
        open.setPreferredSize(new Dimension(buttonWidth, open.getPreferredSize().height));
        JPanel holder = clear(new JPanel(new GridBagLayout()));
        holder.add(open);
        row.add(holder, BorderLayout.EAST);
        row.setAlignmentX(LEFT_ALIGNMENT);
        return row;
    }

    private void showReleaseNotes() {
        Path file = installDir.resolve(WhatsNew.FILE);
        String version = installed == null || installed.version() == null ? "this version" : installed.version();
        try {
            String text = Files.isRegularFile(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
            showChanges("Release notes", version, WhatsNew.between(null, text));
        } catch (IOException e) {
            JOptionPane.showMessageDialog(this, "Could not read the changes: " + rootMessage(e), "Forge Launcher", JOptionPane.ERROR_MESSAGE);
        }
    }

    /** The same zip the clients' Export Logs makes, saved where they save it. */
    private void exportLogs() {
        if (warnIfClientRunning(this, installDir)) {
            return;
        }
        File downloads = new File(System.getProperty("user.home"), "Downloads");
        File dest = downloads.isDirectory() ? downloads : new File(System.getProperty("user.home"));
        List<File> files = LogFiles.collect(userData.userDir().toFile());
        exportResult.setVisible(true);
        if (files.isEmpty()) {
            exportResult.setText("No log files found");
            return;
        }
        try {
            exportResult.setText("Saved " + LogFiles.zip(files, dest));
        } catch (IOException e) {
            exportResult.setText("Export failed: " + e.getMessage());
        }
    }

    private void buildFlow() {
        JPanel welcome = flowScreen(null);
        welcome.setLayout(new GridBagLayout());
        JPanel middle = clear(new JPanel());
        middle.setLayout(new BoxLayout(middle, BoxLayout.Y_AXIS));
        JLabel logo = new JLabel(clientIcon(CLIENTS.get(0), 112));
        JLabel heading = new JLabel("Welcome to Forge!");
        heading.setFont(heading.getFont().deriveFont(Font.BOLD, heading.getFont().getSize2D() + 6));
        JLabel disclaimer = new JLabel(DISCLAIMER);
        for (JComponent part : List.of(logo, heading, disclaimer)) {
            part.setAlignmentX(CENTER_ALIGNMENT);
            middle.add(part);
            middle.add(Box.createVerticalStrut(14));
        }
        welcome.add(middle);
        flowPanel.add(welcome, Step.WELCOME.name());

        JPanel modulesScreen = flowScreen("What do you want to install?");
        moduleRows.setLayout(new BoxLayout(moduleRows, BoxLayout.Y_AXIS));
        moduleRows.setBackground(Color.WHITE);
        moduleRows.setBorder(BorderFactory.createLineBorder(LINE, 1, true));
        moduleRows.setAlignmentX(LEFT_ALIGNMENT);
        modulesScreen.add(moduleRows);
        modulesScreen.add(Box.createVerticalStrut(14));
        JPanel channel = clear(new JPanel(new GridBagLayout()));
        addRow(channel, 0, formLabel("Release channel"), flowChannelHolder);
        channel.setAlignmentX(LEFT_ALIGNMENT);
        channel.setMaximumSize(new Dimension(Integer.MAX_VALUE, channel.getPreferredSize().height));
        modulesScreen.add(channel);
        flowPanel.add(modulesScreen, Step.MODULES.name());

        JPanel foldersScreen = flowScreen("Where do you want to install?");
        JPanel folders = clear(new JPanel());
        folders.setLayout(new BoxLayout(folders, BoxLayout.Y_AXIS));
        folders.setBorder(BorderFactory.createLineBorder(LINE, 1, true));
        folders.setAlignmentX(LEFT_ALIGNMENT);
        folders.add(buildFolderChoice());
        folders.add(choiceRow("User directory", flowUserDir, "The user directory holds your " + USER_DIR_HOLDS + ".", browseUserButton));
        folders.add(choiceRow("Content directory", flowContentDir, "The content directory holds " + CONTENT_DIR_HOLDS + ".", browseContentButton));
        JPanel portable = clear(new JPanel(new BorderLayout()));
        portable.setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));
        portable.add(clear(portableBox));
        portable.setAlignmentX(LEFT_ALIGNMENT);
        folders.add(portable);
        foldersScreen.add(folders);
        browseUserButton.addActionListener(e -> {
            Path folder = chooseFolder(Path.of(flowUserDir.getText()));
            if (folder != null) {
                chosenUserDir = UserData.safeFolder(folder, UserData.USER_MARKER);
                refreshFolders();
            }
        });
        browseContentButton.addActionListener(e -> {
            Path folder = chooseFolder(Path.of(flowContentDir.getText()));
            if (folder != null) {
                chosenContentDir = UserData.safeFolder(folder, UserData.CONTENT_MARKER);
                refreshFolders();
            }
        });
        portableBox.addActionListener(e -> refreshFolders());
        foldersScreen.add(Box.createVerticalStrut(10));
        if (Integration.isSupported()) {
            JPanel shortcuts = clear(new JPanel(new GridBagLayout()));
            addRow(shortcuts, 0, shortcutsLabel, checkboxRow(shortcutsRow, startMenuBox, desktopBox));
            shortcuts.setAlignmentX(LEFT_ALIGNMENT);
            shortcuts.setMaximumSize(new Dimension(Integer.MAX_VALUE, shortcuts.getPreferredSize().height));
            foldersScreen.add(shortcuts);
        }
        foldersScreen.add(Box.createVerticalStrut(10));
        flowWarning.setAlignmentX(LEFT_ALIGNMENT);
        foldersScreen.add(flowWarning);
        flowPanel.add(foldersScreen, Step.FOLDERS.name());

        JPanel installing = flowScreen(null);
        installing.setLayout(new GridBagLayout());
        JPanel progress = clear(new JPanel());
        progress.setLayout(new BoxLayout(progress, BoxLayout.Y_AXIS));
        installingTitle.setFont(installingTitle.getFont().deriveFont(Font.BOLD, installingTitle.getFont().getSize2D() + 3));
        installingModules.setForeground(UPDATE_TEXT);
        for (JComponent part : List.of(installingTitle, installingModules, installSteps, installingText)) {
            part.setAlignmentX(LEFT_ALIGNMENT);
        }
        progress.add(installingTitle);
        progress.add(Box.createVerticalStrut(4));
        progress.add(installingModules);
        progress.add(Box.createVerticalStrut(18));
        progress.add(installSteps);
        progress.add(Box.createVerticalStrut(14));
        progress.add(installingText);
        installing.add(progress);
        flowPanel.add(installing, Step.INSTALLING.name());

        nextButton.addActionListener(e -> showStep(step == Step.WELCOME ? Step.MODULES : Step.FOLDERS));
        backButton.addActionListener(e -> showStep(step == Step.MODULES ? Step.WELCOME : step == Step.FOLDERS ? Step.MODULES : Step.FOLDERS));
        cancelButton.addActionListener(e -> {
            cancelRequested = true;
            cancelButton.setEnabled(false);
        });
    }

    private static JPanel flowScreen(String heading) {
        JPanel screen = new JPanel();
        screen.setLayout(new BoxLayout(screen, BoxLayout.Y_AXIS));
        screen.setBackground(Color.WHITE);
        screen.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(LINE),
                BorderFactory.createEmptyBorder(16, 18, 16, 18)));
        if (heading != null) {
            JLabel label = new JLabel(heading);
            label.setFont(label.getFont().deriveFont(Font.BOLD, label.getFont().getSize2D() + 2));
            label.setAlignmentX(LEFT_ALIGNMENT);
            label.setMaximumSize(new Dimension(Integer.MAX_VALUE, label.getPreferredSize().height));
            screen.add(label);
            screen.add(Box.createVerticalStrut(12));
        }
        return screen;
    }

    private static JPanel choiceRow(String name, JComponent path, String note, JComponent button) {
        JPanel row = clear(new JPanel(new GridBagLayout()));
        row.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, ROW_LINE),
                BorderFactory.createEmptyBorder(9, 12, 9, 12)));
        JLabel title = new JLabel(name);
        title.setFont(title.getFont().deriveFont(Font.BOLD));
        GridBagConstraints c = new GridBagConstraints();
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        row.add(title, c);
        c.gridx = 1;
        c.weightx = 0;
        row.add(button, c);
        c.gridx = 0;
        c.gridy = 1;
        c.gridwidth = 2;
        c.insets = new Insets(5, 0, 0, 0);
        row.add(path, c);
        if (note != null) {
            c.gridy = 2;
            row.add(formLabel(note), c);
        }
        row.setAlignmentX(LEFT_ALIGNMENT);
        return row;
    }

    private Path chooseFolder(Path start) {
        while (start != null && !Files.isDirectory(start)) {
            start = start.getParent();
        }
        JFileChooser chooser = new JFileChooser(start == null ? null : start.toFile());
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        return chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION ? chooser.getSelectedFile().toPath() : null;
    }

    private void showStep(Step next) {
        step = next;
        ((CardLayout) flowPanel.getLayout()).show(flowPanel, step.name());
        if (remote != null) {
            refreshFooter();
        }
        tabChanged();
    }

    /** Forge's data settings are fixed once the folder holds Forge, since its profile, or Forge's defaults, already apply. */
    private boolean dataFoldersFixed() {
        return folderHasFiles || Files.exists(installDir.resolve(UserData.PROFILE));
    }

    /** What the first install writes to Forge's profile for a data folder, or null to keep what applies now. */
    private String profileValue(String portableValue, Path chosen) {
        if (dataFoldersFixed()) {
            return null;
        }
        if (portableBox.isSelected()) {
            return portableValue;
        }
        return chosen == null ? null : chosen.toString();
    }

    private void refreshFolders() {
        UserData located = UserData.locate(installDir);
        boolean fixed = dataFoldersFixed();
        boolean portable = !fixed && portableBox.isSelected();
        String user = profileValue(UserData.PORTABLE_USER, chosenUserDir);
        String content = profileValue(UserData.PORTABLE_CONTENT, chosenContentDir);
        // Forge resolves a profile's folders against the install folder, as UserData.locate does
        flowUserDir.setText((user == null ? located.userDir() : installDir.resolve(user)).toString());
        flowContentDir.setText((content == null ? located.contentDir() : installDir.resolve(content)).toString());
        portableBox.setEnabled(controlsEnabled && !fixed);
        browseUserButton.setEnabled(controlsEnabled && !fixed && !portable);
        browseContentButton.setEnabled(controlsEnabled && !fixed && !portable);
        flowWarning.setVisible(installed == null && !installedModules.isEmpty());
    }

    private void refreshModuleRows() {
        moduleRows.removeAll();
        Set<String> wanted = Release.withDependencies(remote, ticked);
        for (AssetManifest.Module m : modules) {
            Client client = CLIENTS.stream().filter(c -> c.module().equals(m.id())).findFirst().orElse(null);
            JPanel row = clear(new JPanel(new BorderLayout(14, 0)));
            boolean last = m == modules.get(modules.size() - 1);
            row.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, last ? 0 : 1, 0, ROW_LINE),
                    BorderFactory.createEmptyBorder(8, 12, 8, 12)));
            JCheckBox box = clear(new JCheckBox());
            box.setSelected(wanted.contains(m.id()));
            box.setEnabled(controlsEnabled && !m.required());
            box.addActionListener(e -> tick(m, box.isSelected()));
            JPanel left = clear(new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0)));
            left.add(box);
            left.add(Box.createHorizontalStrut(10));
            left.add(new JLabel(client == null ? blankIcon(48) : clientIcon(client, 48)));
            row.add(left, BorderLayout.WEST);
            JPanel text = clear(new JPanel(new GridBagLayout()));
            String title = client == null ? m.name() : client.title();
            JLabel name = new JLabel(title);
            name.setFont(name.getFont().deriveFont(Font.BOLD, name.getFont().getSize2D() + 1));
            name.setEnabled(!m.required());
            GridBagConstraints c = new GridBagConstraints();
            c.gridx = 0;
            c.weightx = 1;
            // filled, since a bold label measures a pixel short of what it draws
            c.fill = GridBagConstraints.HORIZONTAL;
            text.add(name, c);
            if (client != null) {
                c.insets = new Insets(3, 0, 0, 0);
                text.add(formLabel(client.description()), c);
            }
            row.add(text, BorderLayout.CENTER);
            JLabel size = new JLabel(megabytes(moduleSizes.getOrDefault(m.id(), 0L)));
            size.setEnabled(!m.required());
            row.add(size, BorderLayout.EAST);
            row.setAlignmentX(LEFT_ALIGNMENT);
            if (box.isEnabled()) {
                row.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                row.addMouseListener(new MouseAdapter() {
                    @Override
                    public void mouseReleased(MouseEvent e) {
                        // not mouseClicked, which is skipped if the mouse moves during the click
                        if (SwingUtilities.isLeftMouseButton(e) && row.contains(e.getPoint())) {
                            box.doClick(0);
                        }
                    }
                });
            }
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, row.getPreferredSize().height));
            moduleRows.add(row);
        }
        moduleRows.setMaximumSize(new Dimension(Integer.MAX_VALUE, moduleRows.getPreferredSize().height));
        moduleRows.revalidate();
        moduleRows.repaint();
    }

    private void tick(AssetManifest.Module m, boolean on) {
        if (on) {
            ticked.add(m.id());
        } else {
            ticked.remove(m.id());
            modules.stream().filter(o -> m.id().equals(o.requires())).forEach(o -> ticked.remove(o.id()));
        }
        tableModel.fireTableDataChanged();
        refreshModuleRows();
        refreshFooter();
    }

    private static JPanel checkboxRow(JPanel row, JCheckBox first, JCheckBox second) {
        clear(row);
        row.add(clear(first));
        row.add(Box.createHorizontalStrut(16));
        row.add(clear(second));
        return row;
    }

    static <T extends JComponent> T clear(T component) {
        component.setOpaque(false);
        return component;
    }

    private void addSection(JPanel panel, String heading, JComponent... parts) {
        JLabel label = new JLabel(heading);
        label.setFont(label.getFont().deriveFont(Font.BOLD, label.getFont().getSize2D() + 1));
        // stretched, since a bold label measures a pixel short of what it draws
        label.setMaximumSize(new Dimension(Integer.MAX_VALUE, label.getPreferredSize().height));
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
        if (panel.getComponentCount() > 0) {
            panel.add(Box.createVerticalStrut(22));
        }
        panel.add(section);
    }

    /** A folder's name and buttons, its full path, and what it holds; the first button opens the folder. */
    private JPanel folderRow(String name, JTextArea path, String note, boolean last, Supplier<Path> dir, JButton... buttons) {
        JPanel row = clear(new JPanel(new GridBagLayout()));
        row.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, last ? 0 : 1, 0, ROW_LINE),
                BorderFactory.createEmptyBorder(10, 12, 10, 12)));
        JLabel title = new JLabel(name);
        title.setFont(title.getFont().deriveFont(Font.BOLD));
        JPanel actions = clear(new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0)));
        for (JButton button : buttons) {
            actions.add(button);
        }
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        row.add(title, c);
        c.gridx = 1;
        c.weightx = 0;
        row.add(actions, c);
        c.gridx = 0;
        c.gridy = 1;
        c.gridwidth = 2;
        c.insets = new Insets(6, 0, 0, 0);
        row.add(path, c);
        if (note != null) {
            c.gridy = 2;
            row.add(formLabel(note), c);
        }
        row.setAlignmentX(LEFT_ALIGNMENT);
        buttons[0].addActionListener(e -> {
            try {
                Desktop.getDesktop().open(dir.get().toFile());
            } catch (IOException | UnsupportedOperationException ex) {
                JOptionPane.showMessageDialog(this, "Could not open " + dir.get(), "Forge Launcher", JOptionPane.ERROR_MESSAGE);
            }
        });
        return row;
    }

    /** Shows a whole path, wrapping if it must, and lets it be selected and copied. */
    private static JTextArea pathBox() {
        JTextArea box = new JTextArea();
        box.setEditable(false);
        box.setLineWrap(true);
        // one column, so the box takes the row's width instead of asking for the path's
        box.setColumns(1);
        box.setFont(UIManager.getFont("Label.font"));
        box.setBackground(PATH_BACKGROUND);
        box.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(PATH_LINE, 1, true),
                BorderFactory.createEmptyBorder(4, 8, 4, 8)));
        return box;
    }

    /** Tabs appear once Forge is installed here, since there is nothing to set or remove before that. */
    private void refreshLayout() {
        boolean hasRecord = Release.hasRecord(installDir);
        Component selected = tabs.getSelectedComponent();
        center.removeAll();
        tabs.removeAll();
        inFlow = !hasRecord;
        // the channel picker sits on the Installer tab, or on the first-install screens
        (inFlow ? flowChannelHolder : formChannelHolder).add(channels);
        if (!inFlow) {
            tabs.addTab("Play", playPanel);
            tabs.addTab("Installer", installerPanel);
            tabs.addTab("Card Images", cardImagesTab);
            tabs.addTab("Settings", settingsPanel);
            tabs.addTab("Help", helpPanel);
            if (selected != null && tabs.indexOfComponent(selected) >= 0) {
                tabs.setSelectedComponent(selected);
            }
            center.add(tabs);
        } else {
            center.add(flowPanel);
            refreshFolders();
        }
        refreshSettings();
        refreshPlay();
        tabChanged();
        center.revalidate();
        center.repaint();
    }

    private void refreshSettings() {
        userData = UserData.locate(installDir);
        boolean busy = !controlsEnabled;
        installDirValue.setText(installDir.toString());
        userDirValue.setText(userData.userDir().toString());
        contentDirValue.setText(userData.contentDir().toString());
        boolean canOpen = Desktop.isDesktopSupported();
        openInstallButton.setEnabled(canOpen && Files.isDirectory(installDir));
        openUserButton.setEnabled(canOpen && Files.isDirectory(userData.userDir()));
        openContentButton.setEnabled(canOpen && Files.isDirectory(userData.contentDir()));
        boolean hasRecord = Release.hasRecord(installDir);
        if (hasRecord) {
            Integration.Settings settings = Integration.Settings.read(installDir);
            startMenuSetting.setSelected(settings.startMenu());
            desktopSetting.setSelected(settings.desktop());
        }
        startMenuSetting.setEnabled(!busy && hasRecord);
        desktopSetting.setEnabled(!busy && hasRecord);
        uninstallButton.setEnabled(!busy && hasRecord);
        repairButton.setEnabled(!busy && hasRecord && remote != null && installed != null);
        changeUserButton.setEnabled(!busy);
        changeContentButton.setEnabled(!busy);
        resetPreferencesButton.setEnabled(!busy && Files.isRegularFile(preferencesFile()));
    }

    /** Only the Installer tab has anything to confirm, so elsewhere the footer only shows progress or a result. */
    private void tabChanged() {
        boolean installer = inFlow || tabs.getSelectedComponent() == installerPanel;
        boolean play = !inFlow && tabs.getSelectedComponent() == playPanel;
        // the Installing screen and the Play tab's status strip show their own status
        boolean ownProgress = installing || play || inFlow && (step == Step.WELCOME || step == Step.INSTALLING);
        footer.setVisible(!ownProgress && (applying || installer));
        boolean stepping = inFlow && (step == Step.WELCOME || step == Step.MODULES);
        nextButton.setVisible(stepping);
        nextButton.setText(step == Step.WELCOME ? "Install" : "Next");
        nextButton.setEnabled(step == Step.WELCOME || remote != null && Release.hasGui(remote, Release.withDependencies(remote, ticked)));
        actionButton.setVisible(installer && !stepping && !applying);
        repairButton.setVisible(installer && !inFlow && !applying);
        actionButton.setText(!inFlow ? "Update" : step == Step.INSTALLING ? "Retry" : "Install");
        backButton.setVisible(inFlow && !applying && step != Step.WELCOME);
        cancelButton.setVisible(installing);
        footer.setHorizontalAlignment(inFlow ? JLabel.RIGHT : JLabel.LEADING);
        getRootPane().setDefaultButton(stepping ? nextButton : actionButton);
        styleTabs();
        if (tabs.getSelectedComponent() == cardImagesTab && controlsEnabled && !applying) {
            cardImagesTab.open(installDir, this::clientJar);
        }
    }

    /** The selected tab is bold and the others muted. Each label keeps its bold width, so tabs don't shift when selected. */
    private void styleTabs() {
        for (int i = 0; i < tabs.getTabCount(); i++) {
            JLabel label = (JLabel) tabs.getTabComponentAt(i);
            if (label == null) {
                label = new JLabel(tabs.getTitleAt(i));
                label.setFont(tabs.getFont().deriveFont(Font.BOLD));
                // a bold label measures a pixel or two short of what it draws, which would cut it to an ellipsis
                Dimension size = label.getPreferredSize();
                label.setPreferredSize(new Dimension(size.width + 4, size.height));
                tabs.setTabComponentAt(i, label);
            }
            boolean selected = i == tabs.getSelectedIndex();
            label.setFont(tabs.getFont().deriveFont(selected ? Font.BOLD : Font.PLAIN));
            label.setForeground(UIManager.getColor(selected ? "Label.foreground" : "Label.disabledForeground"));
        }
    }

    private void changeShortcuts() {
        boolean startMenu = startMenuSetting.isSelected();
        boolean desktop = desktopSetting.isSelected();
        Path dir = installDir;
        runLocked("Shortcuts could not be changed", () -> {
            Integration.apply(dir, startMenu, desktop);
        });
    }

    /**
     * Points Forge at another data folder, and offers to move the data there unless that folder already holds Forge's
     * data. After a move the old folder is deleted only where the uninstall could delete it, since one the user chose may
     * hold their files.
     */
    private void changeDataFolder(String name, String key, Path current, boolean deletable, String marker, String holds) {
        if (warnIfClientRunning(this, installDir)) {
            return;
        }
        Path chosen = chooseFolder(current);
        if (chosen == null) {
            return;
        }
        Path target = UserData.safeFolder(chosen.toAbsolutePath().normalize(), marker);
        if (target.equals(current)) {
            return;
        }
        if (target.startsWith(current)) {
            JOptionPane.showMessageDialog(this, "Choose a folder outside the current " + name + ".",
                    "Change " + name, JOptionPane.WARNING_MESSAGE);
            return;
        }
        boolean move = false;
        if (Files.isDirectory(current.resolve(marker)) && !Files.isDirectory(target.resolve(marker))) {
            int answer = JOptionPane.showConfirmDialog(this, "Move " + holds + " to " + target + "?\nIf not, they stay in "
                    + current + ".", "Change " + name, JOptionPane.YES_NO_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
            if (answer != JOptionPane.YES_OPTION && answer != JOptionPane.NO_OPTION) {
                return;
            }
            move = answer == JOptionPane.YES_OPTION;
        }
        boolean moveData = move;
        Path install = installDir;
        cardImagesTab.close();
        runLocked("The " + name + " could not be changed", () -> {
            if (moveData) {
                Release.copyTree(current, target);
                if (deletable) {
                    Release.deleteTree(current);
                }
            }
            UserData.setFolder(install, key, target);
        });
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
                    JOptionPane.showMessageDialog(LauncherFrame.this, failure + ": " + rootMessage(e),
                            "Forge Launcher", JOptionPane.ERROR_MESSAGE);
                }
                setControlsEnabled(true);
            }
        }.execute();
    }

    /** The install folder can be chosen only when the launcher was started to install Forge somewhere new. */
    private JPanel buildFolderChoice() {
        if (!editableFolder) {
            JTextArea folder = pathBox();
            folder.setText(installDir.toString());
            return choiceRow("Install folder", folder, null, new JLabel());
        }
        folderField.setText(installDir.toString());
        folderField.addActionListener(e -> changeFolder(Path.of(folderField.getText().trim())));
        browseButton.addActionListener(e -> {
            Path folder = chooseFolder(installDir.getParent());
            if (folder != null) {
                changeFolder(folder);
            }
        });
        return choiceRow("Install folder", folderField, null, browseButton);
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
        table.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable t, Object value, boolean selected, boolean focus, int row, int col) {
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
        warning.setText(FOREIGN_FILES);
        panel.add(warning, BorderLayout.SOUTH);
        warning.setVisible(false);
        return panel;
    }

    /** Zebra shading in place of grid lines keeps a row easy to follow across the wide columns. */
    static Color rowBackground(int row) {
        return row % 2 == 0 ? Color.WHITE : ZEBRA;
    }

    private JPanel buildFooter() {
        JPanel footerPanel = new JPanel(new BorderLayout(12, 0));
        footerPanel.add(footer, BorderLayout.CENTER);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        actionButton.setPreferredSize(new Dimension(Math.max(110, actionButton.getPreferredSize().width), 34));
        nextButton.setPreferredSize(actionButton.getPreferredSize());
        repairButton.setPreferredSize(actionButton.getPreferredSize());
        repairButton.addActionListener(e -> startUpdate(installedModules));
        repairButton.setToolTipText("Checks every installed file and downloads any that are missing or damaged.");
        buttons.add(cancelButton);
        buttons.add(nextButton);
        buttons.add(repairButton);
        buttons.add(actionButton);
        footerPanel.add(backButton, BorderLayout.WEST);
        footerPanel.add(buttons, BorderLayout.EAST);
        actionButton.addActionListener(e -> startUpdate(ticked));
        getRootPane().setDefaultButton(actionButton);
        return footerPanel;
    }

    static JLabel formLabel(String text) {
        JLabel label = new JLabel(text);
        label.setForeground(UIManager.getColor("Label.disabledForeground"));
        return label;
    }

    private static void addRow(JPanel form, int row, Component label, Component value) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridy = row;
        c.anchor = GridBagConstraints.WEST;
        // filled, since a label measures a pixel short of what it draws and would lose its last letter
        c.fill = GridBagConstraints.HORIZONTAL;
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
        installDir = Release.safeFolder(folder.toAbsolutePath().normalize());
        folderField.setText(installDir.toString());
        refreshLayout();
        loadRelease();
    }

    private void loadRelease() {
        actionButton.setEnabled(false);
        footer.setText(forgePid > 0 ? "Waiting for Forge to close..." : "Checking for updates...");
        checking = true;
        refreshPlay();
        Path dir = installDir;
        String url = baseUrl;
        long waitFor = forgePid;
        forgePid = -1;
        new SwingWorker<Void, Void>() {
            private AssetManifest newRemote;
            private AssetManifest newInstalled;
            private Set<String> newInstalledModules;
            private final Map<String, Long> newSizes = new HashMap<>();
            private final Map<String, Long> newChanged = new HashMap<>();
            private boolean newFolderHasFiles;

            @Override
            protected Void doInBackground() throws IOException {
                if (waitFor > 0) {
                    ProcessHandle.of(waitFor).ifPresent(h -> h.onExit().join());
                }
                // read before the release, so the Play tab works offline
                newInstalled = IncrementalUpdater.installed(dir.toFile());
                try (InputStream in = new HttpSource(url, Proxy.NO_PROXY).open(AssetManifest.FILE_NAME)) {
                    newRemote = AssetManifest.read(in);
                }
                newFolderHasFiles = Release.hasFiles(dir);
                newInstalledModules = newInstalled != null ? ReleaseModules.modulesOf(newInstalled)
                        : newFolderHasFiles ? Release.detectInstalled(dir, newRemote) : Set.of();
                // the table repaints often, so each module's figures are worked out once here
                newRemote.entries().forEach(e -> newSizes.merge(e.module(), e.length(), Long::sum));
                for (String module : newRemote.modules().keySet()) {
                    newChanged.put(module, ReleaseModules.changedBytes(newRemote, newInstalled, Set.of(module)));
                }
                return null;
            }

            @Override
            protected void done() {
                // a folder or channel change, or an install, since this load started makes its result stale
                if (applying || !dir.equals(installDir) || !url.equals(baseUrl)) {
                    return;
                }
                checking = false;
                try {
                    get();
                } catch (Exception e) {
                    if (e.getCause() instanceof FileNotFoundException && channelBox.getSelectedIndex() == 0) {
                        // the channel box's listener loads the snapshot instead
                        channelBox.setSelectedIndex(1);
                        channelDescription.setText(NO_RELEASE);
                        return;
                    }
                    releaseError = rootMessage(e);
                    // the previous release belongs to another folder or channel, so nothing may install from it
                    remote = null;
                    modules = List.of();
                    canApply = false;
                    actionButton.setEnabled(false);
                    tableModel.fireTableDataChanged();
                    moduleRows.removeAll();
                    footer.setText("Could not read the release: " + releaseError);
                    installed = newInstalled;
                    installedModules = newInstalled == null ? Set.of() : ReleaseModules.modulesOf(newInstalled);
                    refreshPlay();
                    return;
                }
                releaseError = null;
                remote = newRemote;
                modules = new ArrayList<>(remote.modules().values());
                // the required resources sit below the clients, which are what the user chooses between
                modules.sort(Comparator.comparing(AssetManifest.Module::required));
                installed = newInstalled;
                installedModules = newInstalledModules;
                moduleSizes = newSizes;
                changedBytes = newChanged;
                folderHasFiles = newFolderHasFiles;
                ticked.clear();
                ticked.addAll(installedModules);
                if (!Release.hasGui(remote, ticked)) {
                    ticked.add(ReleaseModules.DESKTOP);
                }
                showRelease();
            }
        }.execute();
    }

    private void showRelease() {
        availableValue.setText(remote.version());
        installedLabel.setVisible(installed != null);
        installedValue.setVisible(installed != null);
        releaseNotesLink.setVisible(installed != null && Files.isRegularFile(installDir.resolve(WhatsNew.FILE)));
        if (installed != null) {
            installedValue.setText(installed.version() == null ? "" : installed.version());
        }
        warning.setVisible(installed == null && !installedModules.isEmpty());
        tableModel.fireTableDataChanged();
        refreshModuleRows();
        refreshFolders();
        refreshFooter();
        refreshPlay();
        refreshSettings();
    }

    private void refreshFooter() {
        canApply = showWhatApplyDoes();
        actionButton.setEnabled(controlsEnabled && canApply);
        tabChanged();
    }

    /** Puts what pressing Install or Update would do in the footer, and returns whether it can be done. */
    private boolean showWhatApplyDoes() {
        Set<String> wanted = Release.withDependencies(remote, ticked);
        if (!Release.hasGui(remote, wanted)) {
            footer.setText("Choose at least one GUI");
            return false;
        }
        long bytes = wanted.stream().mapToLong(m -> changedBytes.getOrDefault(m, 0L)).sum();
        boolean removing = installedModules.stream().anyMatch(m -> !wanted.contains(m));
        // a partly updated install still needs Update to finish, whatever the figures say
        boolean nothingToChange = bytes == 0 && !removing && !partlyInstalled;
        long free = usableSpace(installDir);
        if (bytes > free) {
            footer.setText("Not enough disk space: " + megabytes(bytes) + " needed, " + megabytes(free) + " free");
            return false;
        }
        // without a record every file counts as changed until the update compares them
        String prefix = installed == null && folderHasFiles ? "Download: up to " : "Download: ";
        footer.setText(nothingToChange ? "Forge is up to date." : prefix + megabytes(bytes));
        return !nothingToChange;
    }

    /** Free space on the drive the folder is or will be on, or no limit when that cannot be read. */
    private static long usableSpace(Path folder) {
        Path existing = folder.toAbsolutePath();
        while (existing != null && !Files.exists(existing)) {
            existing = existing.getParent();
        }
        if (existing == null) {
            return Long.MAX_VALUE;
        }
        try {
            return Files.getFileStore(existing).getUsableSpace();
        } catch (IOException e) {
            return Long.MAX_VALUE;
        }
    }

    /** What the Status column shows. Pending ones are what pressing Install or Update will do. */
    private enum Status {
        WILL_INSTALL("Will install", true),
        UPDATE_AVAILABLE("Update available", true),
        UP_TO_DATE("Up to date", false),
        WILL_REMOVE("Will remove", false),
        NOT_INSTALLED("Not installed", false),
        DOWNLOADING("Downloading", true);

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

    private Status status(AssetManifest.Module m, Set<String> wanted) {
        if (downloading.contains(m.id())) {
            return Status.DOWNLOADING;
        }
        boolean isInstalled = installedModules.contains(m.id());
        if (wanted.contains(m.id())) {
            if (!isInstalled) {
                return Status.WILL_INSTALL;
            }
            return changedBytes.getOrDefault(m.id(), 0L) > 0 ? Status.UPDATE_AVAILABLE : Status.UP_TO_DATE;
        }
        if (isInstalled) {
            return Status.WILL_REMOVE;
        }
        return Status.NOT_INSTALLED;
    }

    static String megabytes(long bytes) {
        return Math.max(bytes == 0 ? 0 : 1, Math.round(bytes / (1024.0 * 1024.0))) + " MB";
    }

    private void startUpdate(Set<String> modules) {
        if (warnIfClientRunning(this, installDir)) {
            return;
        }
        cardImagesTab.close();
        applying = true;
        installing = true;
        cancelRequested = false;
        cancelButton.setEnabled(true);
        installingTitle.setText(installed == null ? "Installing Forge" : "Updating Forge");
        installingModules.setText(" ");
        installingText.setText(" ");
        installSteps.start(Integration.isSupported());
        if (inFlow) {
            showStep(Step.INSTALLING);
        } else {
            ((CardLayout) flowPanel.getLayout()).show(flowPanel, Step.INSTALLING.name());
            center.removeAll();
            center.add(flowPanel);
            center.revalidate();
            center.repaint();
            tabChanged();
        }
        setControlsEnabled(false);
        refreshPlay();
        Set<String> wanted = new HashSet<>(modules);
        boolean startMenu = installed == null ? startMenuBox.isSelected() : startMenuSetting.isSelected();
        boolean desktop = installed == null ? desktopBox.isSelected() : desktopSetting.isSelected();
        Path dir = installDir;
        String userChoice = inFlow ? profileValue(UserData.PORTABLE_USER, chosenUserDir) : null;
        String contentChoice = inFlow ? profileValue(UserData.PORTABLE_CONTENT, chosenContentDir) : null;
        AssetManifest from = installed;
        AssetManifest release = remote;
        Map<String, Long> changedByModule = changedBytes;
        IncrementalUpdater updater = new IncrementalUpdater(dir.toFile(), new HttpSource(baseUrl, Proxy.NO_PROXY), Release.owned(release));

        new SwingWorker<Void, Void>() {
            private boolean shortcutsFailed;

            @Override
            protected Void doInBackground() throws IOException {
                Set<String> modules = Release.withDependencies(release, wanted);
                if (!Release.hasGui(release, modules)) {
                    throw new IllegalArgumentException("Choose at least one GUI");
                }
                // a folder without a record loses the Forge files the release lacks, so it must hold nothing else
                if (from == null && !Release.looksLikeForge(dir)) {
                    throw new IllegalArgumentException("Choose an empty folder or a Forge folder");
                }
                Files.createDirectories(dir);
                IncrementalUpdater.Plan plan = updater.plan(release.only(e -> modules.contains(e.module())), true, progress);
                if (plan.isUpToDate()) {
                    finishInstall();
                    return null;
                }
                Set<String> changed = new HashSet<>(modules);
                changed.removeIf(m -> changedByModule.getOrDefault(m, 0L) == 0);
                SwingUtilities.invokeLater(() -> {
                    downloading.addAll(changed);
                    tableModel.fireTableDataChanged();
                    installingModules.setText(String.join(", ", LauncherFrame.this.modules.stream()
                            .filter(m -> changed.contains(m.id())).map(AssetManifest.Module::name).toList()));
                });
                updater.apply(plan, progress);
                finishInstall();
                return null;
            }

            /** The profile is written only once Forge is installed, so a cancelled install leaves the folders open to change. */
            private void finishInstall() throws IOException {
                if (userChoice != null || contentChoice != null) {
                    UserData.writeProfile(dir, userChoice, contentChoice);
                }
                applyShortcuts();
            }

            private final IncrementalUpdater.Progress progress = new IncrementalUpdater.Progress() {
                private String lastText;

                @Override
                public void report(String stage, long done, long total) {
                    String text = stage + " " + InstallSteps.detail(stage, done, total);
                    // the updater reports every file, so only a change of text repaints
                    if (!text.equals(lastText)) {
                        lastText = text;
                        // files are being moved into place, which the updater finishes rather than stops
                        boolean cancellable = !stage.equals("Installing files");
                        SwingUtilities.invokeLater(() -> {
                            cancelButton.setEnabled(cancellable && !cancelRequested);
                            installSteps.report(stage, done, total);
                        });
                    }
                }

                @Override
                public boolean isCancelled() {
                    return cancelRequested;
                }
            };

            /** The install itself succeeded by now, so a shortcut failure is reported, not treated as a failed install. */
            private void applyShortcuts() {
                if (!Integration.isSupported()) {
                    return;
                }
                progress.report("Creating shortcuts", 0, 0);
                try {
                    Integration.apply(dir, startMenu, desktop);
                } catch (IOException | RuntimeException e) {
                    shortcutsFailed = true;
                }
            }

            @Override
            protected void done() {
                applying = false;
                installing = false;
                downloading.clear();
                refreshPlay();
                tableModel.fireTableDataChanged();
                try {
                    get();
                    if (shortcutsFailed) {
                        JOptionPane.showMessageDialog(LauncherFrame.this, "Forge is updated, but its shortcuts could not be created.",
                                "Forge Launcher", JOptionPane.WARNING_MESSAGE);
                    }
                    finish();
                } catch (Exception e) {
                    partlyInstalled = updater.wasInterrupted();
                    // the Installer tab shows the error and the Update button that finishes the job
                    if (!inFlow) {
                        refreshLayout();
                    }
                    if (tabs.indexOfComponent(installerPanel) >= 0) {
                        tabs.setSelectedComponent(installerPanel);
                    }
                    footer.setText("<html>Update failed: " + rootMessage(e)
                            + (partlyInstalled ? "<br>Forge is partly updated. Press Update to finish." : "") + "</html>");
                    installingText.setText("Update failed: " + rootMessage(e));
                    setControlsEnabled(true);
                }
            }
        }.execute();
    }

    private void setControlsEnabled(boolean enable) {
        boolean enabled = enable && cardImagesStatus == null;
        actionButton.setEnabled(enabled && canApply);
        channelBox.setEnabled(enabled);
        startMenuBox.setEnabled(enabled);
        desktopBox.setEnabled(enabled);
        folderField.setEnabled(enabled);
        browseButton.setEnabled(enabled);
        table.setEnabled(enabled);
        table.repaint();
        controlsEnabled = enabled;
        if (inFlow) {
            refreshFolders();
            if (remote != null) {
                refreshModuleRows();
            }
        }
        refreshSettings();
        setPlayEnabled(enabled);
        tabChanged();
    }

    private static JLabel indented(String text) {
        JLabel label = new JLabel(text);
        label.setBorder(BorderFactory.createEmptyBorder(0, 24, 0, 0));
        return label;
    }

    private void startUninstall() {
        if (warnIfClientRunning(this, installDir)) {
            return;
        }
        UserData data = UserData.locate(installDir);
        boolean user = data.canDeleteUserDir(installDir);
        boolean content = data.canDeleteContentDir(installDir);
        List<Object> message = new ArrayList<>();
        message.add("Remove Forge from " + installDir + "?\nFiles you added, such as custom skins, are kept.");
        JCheckBox deleteData = new JCheckBox(user && content ? "Also delete your data folders" : "Also delete your data folder");
        if (user || content) {
            message.add(deleteData);
        }
        if (user) {
            message.add(indented(data.userDir() + ": your " + USER_DIR_HOLDS));
        }
        if (content) {
            message.add(indented(data.contentDir() + ": " + CONTENT_DIR_HOLDS));
        }
        if (JOptionPane.showConfirmDialog(this, message.toArray(),
                "Uninstall Forge", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.YES_OPTION) {
            return;
        }
        boolean wipe = deleteData.isSelected();
        cardImagesTab.close();
        setControlsEnabled(false);
        applying = true;
        footer.setText("Uninstalling...");
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() throws IOException {
                List<String> shortcuts = Integration.Settings.read(installDir).shortcuts();
                Release.uninstall(installDir);
                Integration.remove(installDir, shortcuts);
                if (wipe && user) {
                    Release.deleteTree(data.userDir());
                }
                if (wipe && content) {
                    Release.deleteTree(data.contentDir());
                }
                UserData.forgetMissingFolders(installDir);
                return null;
            }

            @Override
            protected void done() {
                applying = false;
                setControlsEnabled(true);
                try {
                    get();
                    showStep(Step.WELCOME);
                    refreshLayout();
                    loadRelease();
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
        setControlsEnabled(true);
        refreshLayout();
        loadRelease();
    }

    /** Closing brings back the Forge that started the launcher, unless it is partly updated. */
    private void close() {
        if (!restartCommand.isEmpty() && !partlyInstalled) {
            startForge();
        }
        System.exit(0);
    }

    private void startForge() {
        try {
            new ProcessBuilder(clientRestartCommand()).directory(installDir.toFile()).start();
            System.exit(0);
        } catch (IOException e) {
            footer.setText("Could not start Forge: " + e.getMessage());
        }
    }

    /** The start script Forge started from, or that of another installed GUI when that one was removed. */
    private List<String> clientRestartCommand() {
        try {
            Path requested = Path.of(restartCommand.get(restartCommand.size() - 1));
            if (!requested.isAbsolute() || Files.exists(requested)) {
                return restartCommand;
            }
        } catch (InvalidPathException e) {
            return restartCommand;
        }
        boolean windows = Integration.WINDOWS;
        for (String script : List.of("forge", "forge-adventure", "forge-web")) {
            Path exe = installDir.resolve(script + ".exe");
            Path sh = installDir.resolve(script + ".sh");
            if (windows && Files.isRegularFile(exe)) {
                return List.of(exe.toString());
            }
            if (!windows && Files.isRegularFile(sh)) {
                return List.of("sh", sh.toString());
            }
        }
        return restartCommand;
    }

    static String rootMessage(Throwable e) {
        while (e.getCause() != null) {
            e = e.getCause();
        }
        return e.getMessage();
    }

    private final class ModuleTableModel extends AbstractTableModel {
        private final String[] columns = {"", "Name", "Module", "Size", "Status"};

        AssetManifest.Module module(int row) {
            return modules.get(row);
        }

        @Override
        public int getRowCount() {
            return modules.size();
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
            AssetManifest.Module m = module(row);
            Set<String> wanted = Release.withDependencies(remote, ticked);
            return switch (col) {
                case 0 -> wanted.contains(m.id());
                case 1 -> m.name();
                case 2 -> m.id();
                case 3 -> megabytes(moduleSizes.getOrDefault(m.id(), 0L));
                default -> status(m, wanted);
            };
        }

        @Override
        public void setValueAt(Object value, int row, int col) {
            tick(module(row), Boolean.TRUE.equals(value));
        }
    }
}
