package forge.web.console;

import com.google.common.util.concurrent.ThreadFactoryBuilder;
import forge.gamemodes.net.server.FServerManager;
import forge.gui.FThreads;
import forge.gui.interfaces.IProgressBar;
import forge.localinstance.properties.ForgeNetPreferences.FNetPref;
import forge.model.FModel;
import forge.util.IHasForgeLog;
import forge.util.Localizer;
import forge.util.LogExporter;
import forge.web.WebGuiBase;
import forge.web.WebMain;
import forge.web.ServerControl;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.Arc2D;
import java.awt.geom.Path2D;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.BindException;
import java.net.URISyntaxException;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListCellRenderer;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JPopupMenu;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.UIManager;
import javax.swing.UnsupportedLookAndFeelException;
import javax.swing.WindowConstants;
import javax.swing.filechooser.FileSystemView;
import javax.swing.plaf.basic.BasicArrowButton;
import javax.swing.plaf.basic.BasicButtonUI;

import static forge.web.console.ConsoleWidgets.FIELD_EDGE;
import static forge.web.console.ConsoleWidgets.WARN;
import static forge.web.console.ConsoleWidgets.WARN_TEXT;
import static forge.web.console.ConsoleWidgets.button;
import static forge.web.console.ConsoleWidgets.copyButton;
import static forge.web.console.ConsoleWidgets.field;
import static forge.web.console.ConsoleWidgets.heading;
import static forge.web.console.ConsoleWidgets.link;
import static forge.web.console.ConsoleWidgets.muted;
import static forge.web.console.ConsoleWidgets.reword;
import static forge.web.console.ConsoleWidgets.row;
import static forge.web.console.ConsoleWidgets.section;
import static forge.web.console.ConsoleWidgets.stack;
import static forge.web.console.ConsoleWidgets.warning;
import static forge.web.console.ConsoleWidgets.wrapped;

/**
 * The desktop window that starts and stops the server. Without it, a player who closes their tab has no sign that Forge is still running.
 * As a progress bar it shows the card reader's progress.
 */
public final class ServerConsole implements IProgressBar, IHasForgeLog {
    private static final Localizer TEXT = Localizer.getInstance();
    /** How wide a line of text can be before it wraps. This sets the width of the window. */
    private static final int TEXT_WIDTH = 480;
    private static final int HELP_WIDTH = TEXT_WIDTH - 26;
    private static final int LINK_LABEL_WIDTH = 112;
    private static final Color STOP = new Color(0xc4, 0x2b, 0x1c);
    private static final Color DIVIDER = new Color(0xec, 0xec, 0xec);
    private static final Color FOOT = new Color(0xfa, 0xfa, 0xfa);
    private static final String GUIDE = "https://github.com/Card-Forge/forge/wiki/Network-Play#network-configuration";

    /** Running shows a filled lamp and stopped shows an empty ring. The shape shows the state, so the colour does not have to. */
    private static final Color LIT = new Color(0x3f, 0xb9, 0x50);
    private static final Color DARK = new Color(0xd0, 0x57, 0x4e);

    private final WebGuiBase ui;
    private final Runnable onQuit;
    private ServerControl service;
    /** Whether the server is up and the console is not starting or stopping it. */
    private boolean up;
    private Map<String, String> homes = Map.of();
    /** The adapter and address that the network link uses, or null when this machine has none. */
    private Map.Entry<String, String> home;
    private String internet;
    private final Light light = new Light();
    private final JLabel state = new JLabel(TEXT.getMessage("lblWebConsoleStartingForge"));
    private final JLabel keepOpen = muted(TEXT.getMessage("lblWebConsoleKeepOpen"));
    private final JProgressBar progress = new JProgressBar();
    private final JTextArea startFailure = wrapped("", WARN_TEXT, HELP_WIDTH);
    private final JLabel homeAddress = muted("—");
    private final JLabel netAddress = muted("—");
    private final JButton copyHome = copyButton(TEXT.getMessage("lblWebConsoleCopyLink"), () -> service.inviteUrl(home.getValue()));
    private final JButton moreHome = new BasicArrowButton(SwingConstants.SOUTH);
    private final JButton copyNet = copyButton(TEXT.getMessage("lblWebConsoleCopyLink"), () -> service.inviteUrl(internet));
    private final JCheckBox quitWhenEmpty = new JCheckBox(TEXT.getMessage("lblWebConsoleQuitWhenEmpty"), ServerControl.quitsWhenEmpty());
    private final JCheckBox openOnStart = new JCheckBox(TEXT.getMessage("lblWebConsoleOpenOnStart"),
            FModel.getNetPreferences().getPrefBoolean(FNetPref.WEB_OPEN_BROWSER));
    private final JCheckBox ownWindow = new JCheckBox(TEXT.getMessage("lblWebConsoleOwnWindow"),
            FModel.getNetPreferences().getPrefBoolean(FNetPref.WEB_BROWSER_OWN_WINDOW));
    private final JComboBox<BrowserChoice> browserBox = new JComboBox<>();
    private final JButton reset = resetButton();
    /** Set while the browser menu is refilled, which selects entries without the host choosing them. */
    private boolean filling;
    private final JCheckBox forwardPort = new JCheckBox(TEXT.getMessage("lblWebConsoleForwardPort"));
    private final Light forwardLight = new Light();
    private final JTextArea forwardState = wrapped("", UIManager.getColor("Label.foreground"), TEXT_WIDTH - 60);
    private final JLabel refused = new JLabel();
    private final JLabel players = muted(" ");
    /** One thread, so two quick clicks on the port option reach the router in the order they were made. */
    private final ExecutorService router = Executors.newSingleThreadExecutor(
            new ThreadFactoryBuilder().setNameFormat("ForgePortForward").setDaemon(true).build());
    private JFrame frame;
    private JButton browse;
    private JButton startStop;
    private JButton retryNet;
    private JPanel startHelp;
    private JPanel forwardStateRow;
    private JPanel forwardHelp;
    private JPanel netField;
    private int widest;
    private JPanel main;
    private volatile boolean quitting;

    private ServerConsole(final WebGuiBase ui, final Runnable onQuit) {
        this.ui = ui;
        this.onQuit = onQuit;
    }

    /** Opens the console. Returns null when there is no display or the flag turns the console off. */
    public static ServerConsole open(final WebGuiBase ui, final Runnable onQuit) {
        if (Boolean.getBoolean("forge.web.noConsole") || GraphicsEnvironment.isHeadless()) {
            return null;
        }
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (final ReflectiveOperationException | UnsupportedLookAndFeelException e) {
            netLog.warn(e, "Could not use the system's look for the console");
        }
        final ServerConsole console = new ServerConsole(ui, onQuit);
        try {
            SwingUtilities.invokeAndWait(console::build);
        } catch (final Exception e) {
            netLog.warn(e, "Could not open the console");
            return null;
        }
        return console;
    }

    public void starting(final String what) {
        SwingUtilities.invokeLater(() -> busy(what));
    }

    /** Hands the console the service after the first start attempt, and the buttons control it from now on. failure is the reason it could not start, or null. */
    public void attach(final ServerControl driven, final Exception failure) {
        service = driven;
        SwingUtilities.invokeLater(() -> {
            quitWhenEmpty.setEnabled(true);
            reset.setEnabled(true);
            fillBrowsers(WebMain.chosenBrowser());
            browserBox.setEnabled(true);
            forwardPort.setEnabled(true);
        });
        driven.onForwarding(this::forwarding);
        if (driven.running()) {
            running();
        } else {
            stopped(failure);
        }
    }

    private void busy(final String what) {
        up = false;
        // Forge's keys end with three dots and the console's own with an ellipsis
        state.setText(what.endsWith("...") ? what.substring(0, what.length() - 3) + "\u2026" : what);
        keepOpen.setVisible(false);
        startStop.setVisible(false);
        startHelp.setVisible(false);
        progress.setIndeterminate(true);
        progress.setString("");
        progress.setVisible(true);
        browse.setEnabled(false);
        copyHome.setEnabled(false);
        copyNet.setEnabled(false);
    }

    /** The port is bound. The lamp is lit and the links can be copied. */
    private void running() {
        SwingUtilities.invokeLater(() -> {
            up = true;
            light.lit(true);
            state.setText(TEXT.getMessage("lblWebConsoleRunning"));
            keepOpen.setVisible(true);
            startStop.setText(TEXT.getMessage("lblWebConsoleStopServer"));
            stopStyle(true);
            startStop.setVisible(true);
            progress.setVisible(false);
            browse.setEnabled(true);
            frame.getRootPane().setDefaultButton(null);
            showInternet(null, TEXT.getMessage("lblWebMatchBarWorkingOutAddress"), false);
            refit();
        });
        FThreads.invokeInBackgroundThread(() -> {
            final Map<String, String> local = FServerManager.getAllLocalAddresses();
            local.values().removeIf("localhost"::equals);
            SwingUtilities.invokeLater(() -> {
                if (up) {
                    showHome(local);
                }
            });
            findInternet();
        });
    }

    /** Shows the state of the request to the router, in the words a router's own settings use. */
    private void forwarding(final ServerControl.Forwarding now) {
        SwingUtilities.invokeLater(() -> {
            final boolean wanted = service.forwardPort();
            forwardPort.setSelected(wanted);
            forwardLight.lit(now == ServerControl.Forwarding.FORWARDED);
            // A refusal only means UPnP did not forward the port, which may still be forwarded by hand, so the link stays usable
            refused.setText(TEXT.getMessage("lblWebConsoleRefused", service.port()));
            forwardHelp.setVisible(now == ServerControl.Forwarding.REFUSED);
            final String words = switch (now) {
                case OFF -> wanted ? "" : TEXT.getMessage("lblWebConsoleUpnpOff", service.port());
                case ASKING -> TEXT.getMessage("lblWebConsoleAskingRouter");
                case FORWARDED -> TEXT.getMessage("lblWebConsoleForwarded", service.port());
                case REFUSED -> "";
            };
            // Forwarding is off until the host turns it on, so the line that says so is highlighted
            final boolean off = now == ServerControl.Forwarding.OFF;
            forwardState.setForeground(off ? WARN : UIManager.getColor("Label.foreground"));
            forwardState.setFont(UIManager.getFont("Label.font").deriveFont(off ? Font.BOLD : Font.PLAIN));
            reword(forwardState, words, TEXT_WIDTH - 60);
            forwardStateRow.setVisible(!words.isEmpty());
            refit();
        });
    }

    /** The port is closed, so there is nothing to link to until the server starts again. failure is the reason a start failed, or null. */
    private void stopped(final Exception failure) {
        SwingUtilities.invokeLater(() -> {
            up = false;
            light.lit(false);
            state.setText(TEXT.getMessage(failure == null ? "lblWebConsoleStopped" : "lblWebConsoleCouldNotStart"));
            keepOpen.setVisible(false);
            startStop.setText(TEXT.getMessage("lblWebConsoleStartServer"));
            stopStyle(false);
            startStop.setVisible(true);
            progress.setVisible(false);
            browse.setEnabled(false);
            showHome(Map.of());
            showInternet(null, "—", false);
            netField.setVisible(true);
            startHelp.setVisible(failure != null);
            if (failure != null) {
                // A failed bind only says that the port is taken, most likely by another Forge, because desktop Forge hosts on the same port
                reword(startFailure, failure instanceof BindException ? TEXT.getMessage("lblWebConsolePortInUse", service.port())
                        : TEXT.getMessage("lblWebConsoleStartFailed"), HELP_WIDTH);
            }
            frame.getRootPane().setDefaultButton(startStop);
            refit();
        });
    }

    /** Starts or stops the server off the event thread, because binding a port and closing one both take time. */
    private void toggle() {
        final boolean stopping = up;
        if (stopping && service.playersHere() > 0 && !confirmed("lblWebConsoleStopAsk", "lblWebConsoleStopServer")) {
            return;
        }
        busy(TEXT.getMessage(stopping ? "lblWebConsoleStoppingServer" : "lblStartingServer"));
        FThreads.invokeInBackgroundThread(() -> {
            Exception failure = null;
            try {
                if (stopping) {
                    service.stop();
                } else {
                    service.start();
                }
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (final Exception e) {
                // Netty rethrows a failed bind's checked exception without declaring it
                netLog.error(e, "Could not {} the server", stopping ? "stop" : "start");
                failure = stopping ? null : e;
            }
            if (service.running()) {
                running();
            } else {
                stopped(failure);
            }
        });
    }

    /** Zips Forge's logs into the Downloads folder, as desktop's Help menu does. */
    private void exportLogs() {
        FThreads.invokeInBackgroundThread(() -> {
            String outcome;
            try {
                File downloads = new File(System.getProperty("user.home"), "Downloads");
                if (!downloads.isDirectory()) {
                    downloads = new File(System.getProperty("user.home"));
                }
                final File zip = LogExporter.exportLogs(downloads);
                outcome = zip == null ? TEXT.getMessage("lblNoLogFilesFound") : TEXT.getMessage("lblSuccess") + "\n" + zip.getAbsolutePath();
            } catch (final IOException e) {
                outcome = e.toString();
            }
            final String say = outcome;
            SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(frame, say, TEXT.getMessage("lblExportLogs"), JOptionPane.INFORMATION_MESSAGE));
        });
    }

    /** Asks first, then makes a new join token. The links shown and copied from now on carry the new one. */
    private void resetToken() {
        if (!confirmed("lblWebConsoleResetAsk", "lblReset")) {
            return;
        }
        service.resetToken();
        if (up) {
            showHomeChoice();
            showInternet(internet, netAddress.getText(), retryNet.isVisible());
        }
    }

    private static void keep(final FNetPref pref, final boolean value) {
        FModel.getNetPreferences().setPref(pref, value);
        FModel.getNetPreferences().save();
    }

    /** One entry of the browser menu. A heading only labels the entries under it, and choose asks for a program. */
    private record BrowserChoice(String label, String program, boolean heading, boolean choose) {
        @Override
        public String toString() {
            return label;
        }
    }

    /** The browsers found, then the default browser and a way to choose any program. A program chosen before stays in the menu. */
    private void fillBrowsers(final String chosen) {
        filling = true;
        browserBox.removeAllItems();
        browserBox.addItem(new BrowserChoice(TEXT.getMessage("lblWebConsoleBrowserFound"), null, true, false));
        BrowserChoice selected = null;
        for (final WebMain.Browser b : WebMain.browsers()) {
            final BrowserChoice item = new BrowserChoice(b.name(), b.program(), false, false);
            browserBox.addItem(item);
            if (b.program().equals(chosen)) {
                selected = item;
            }
        }
        final BrowserChoice fallback = new BrowserChoice(TEXT.getMessage("lblWebConsoleBrowserDefault"), WebMain.DEFAULT_BROWSER, false, false);
        if (selected == null && !WebMain.DEFAULT_BROWSER.equals(chosen)) {
            selected = new BrowserChoice(new File(chosen).getName(), chosen, false, false);
            browserBox.addItem(selected);
        }
        browserBox.addItem(fallback);
        browserBox.addItem(new BrowserChoice(TEXT.getMessage("lblWebConsoleBrowserChoose"), null, false, true));
        browserBox.setSelectedItem(selected == null ? fallback : selected);
        ownWindow.setEnabled(WebMain.hasOwnWindow(chosen));
        filling = false;
    }

    private void pickBrowser() {
        if (filling || !(browserBox.getSelectedItem() instanceof BrowserChoice picked)) {
            return;
        }
        String program = picked.program();
        if (picked.choose()) {
            final JFileChooser chooser = new JFileChooser();
            chooser.setDialogTitle(TEXT.getMessage("lblWebConsoleBrowserChoose"));
            program = chooser.showOpenDialog(frame) == JFileChooser.APPROVE_OPTION ? programOf(chooser.getSelectedFile()).getAbsolutePath() : null;
        }
        if (program != null) {
            WebMain.chooseBrowser(program);
        }
        // A heading or a cancelled choice puts the chosen browser back, and a program chosen by its path joins the menu
        SwingUtilities.invokeLater(() -> fillBrowsers(WebMain.chosenBrowser()));
    }

    /** The program a Windows shortcut starts, since a shortcut itself cannot be started. Any other file is the program. */
    private static File programOf(final File chosen) {
        final FileSystemView files = FileSystemView.getFileSystemView();
        try {
            final File target = files.isLink(chosen) ? files.getLinkLocation(chosen) : null;
            return target != null ? target : chosen;
        } catch (final FileNotFoundException e) {
            return chosen;
        }
    }

    /** The button beside the invite heading. One token is in every link, so one button resets them all. */
    private static JButton resetButton() {
        final JButton b = new JButton(TEXT.getMessage("lblWebConsoleResetToken"), new ResetIcon());
        b.setIconTextGap(6);
        b.setEnabled(false);
        return b;
    }

    /** One link in the invite box: what it is for, in a column of its own, then the address and its buttons. */
    private static JPanel linkRow(final String what, final Component... parts) {
        final JLabel label = muted(TEXT.getMessage(what));
        final Dimension width = new Dimension(LINK_LABEL_WIDTH, label.getPreferredSize().height);
        label.setPreferredSize(width);
        label.setMinimumSize(width);
        label.setMaximumSize(width);
        final JPanel line = row(label);
        for (final Component part : parts) {
            line.add(part);
        }
        line.setBorder(BorderFactory.createEmptyBorder(3, 10, 3, 4));
        return line;
    }

    /** Stop server is red, so it stands apart from Open the game beside it. Start server keeps the system's look. */
    private void stopStyle(final boolean stop) {
        if (stop) {
            startStop.setUI(new BasicButtonUI());
            startStop.setBackground(STOP);
            startStop.setForeground(Color.WHITE);
            startStop.setOpaque(true);
            startStop.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(STOP.darker()),
                    BorderFactory.createEmptyBorder(3, 12, 3, 12)));
        } else {
            // Cleared values are filled in again from the system's look
            startStop.setBackground(null);
            startStop.setForeground(null);
            startStop.setBorder(null);
            startStop.updateUI();
        }
    }

    /** Asks before an action the host cannot undo, such as one that drops connected players. */
    private boolean confirmed(final String question, final String yes) {
        final String[] answers = {TEXT.getMessage(yes), TEXT.getMessage("lblCancel")};
        return JOptionPane.showOptionDialog(frame, TEXT.getMessage(question), frame.getTitle(), JOptionPane.DEFAULT_OPTION,
                JOptionPane.WARNING_MESSAGE, null, answers, answers[1]) == 0;
    }

    private void showHome(final Map<String, String> found) {
        homes = found;
        moreHome.setVisible(found.size() > 1);
        home = found.isEmpty() ? null : found.entrySet().iterator().next();
        showHomeChoice();
    }

    private void showHomeChoice() {
        homeAddress.setText(home == null ? "—" : home.getKey() + "  " + home.getValue());
        copyHome.setEnabled(home != null);
        copyHome.setToolTipText(home == null ? null : service.inviteUrl(home.getValue()));
    }

    /** address is null while it is being found, when it could not be found, and while stopped. shown is the text to show in its place. */
    private void showInternet(final String address, final String shown, final boolean mayRetry) {
        internet = address;
        netAddress.setText(address == null ? shown : address);
        copyNet.setEnabled(address != null);
        copyNet.setToolTipText(address == null ? null : service.inviteUrl(address));
        retryNet.setVisible(mayRetry);
    }

    /** Call it off the event thread, because finding the address the internet sees needs its own web request. */
    private void findInternet() {
        final String found = FServerManager.getExternalAddress();
        SwingUtilities.invokeLater(() -> {
            if (up) {
                showInternet(found, TEXT.getMessage("lblWebConsoleNoAddress"), found == null);
            }
        });
    }

    private void build() {
        state.setFont(state.getFont().deriveFont(Font.BOLD, state.getFont().getSize2D() + 2f));
        keepOpen.setVisible(false);
        // The title's larger font leaves less room under it, so the gap to the next line matches the one below
        players.setBorder(BorderFactory.createEmptyBorder(2, 0, 0, 0));
        progress.setStringPainted(true);
        progress.setString("");
        progress.setIndeterminate(true);
        progress.setMaximumSize(new Dimension(Integer.MAX_VALUE, 20));
        startStop = button(TEXT.getMessage("lblWebConsoleStopServer"), this::toggle);
        startStop.setVisible(false);
        startHelp = warning(startFailure, row(button(TEXT.getMessage("lblExportLogs"), this::exportLogs)));
        startHelp.setVisible(false);

        browse = button(TEXT.getMessage("lblWebConsoleOpenBrowser"), () -> WebMain.openBrowser(service.url(), ui));
        browse.setEnabled(false);

        copyHome.setEnabled(false);
        copyNet.setEnabled(false);
        moreHome.setVisible(false);
        moreHome.setToolTipText(TEXT.getMessage("lblWebConsoleOtherAddresses"));
        moreHome.getAccessibleContext().setAccessibleName(TEXT.getMessage("lblWebConsoleOtherAddresses"));
        moreHome.addActionListener(e -> {
            final JPopupMenu menu = new JPopupMenu();
            for (final Map.Entry<String, String> address : homes.entrySet()) {
                menu.add(address.getKey() + "  " + address.getValue()).addActionListener(picked -> {
                    home = address;
                    showHomeChoice();
                });
            }
            menu.show(moreHome, 0, moreHome.getHeight());
        });
        retryNet = button(TEXT.getMessage("lblTryAgain"), () -> {
            showInternet(null, TEXT.getMessage("lblWebMatchBarWorkingOutAddress"), false);
            FThreads.invokeInBackgroundThread(this::findInternet);
        });
        retryNet.setVisible(false);

        forwardPort.setEnabled(false);
        // It sits on the invite box's shaded foot, which would otherwise show its grey background
        forwardPort.setOpaque(false);
        forwardPort.addActionListener(e -> {
            final boolean on = forwardPort.isSelected();
            if (!on && service.playersHere() > 1 && !confirmed("lblWebConsoleUnforwardAsk", "lblWebConsoleStopForwarding")) {
                forwardPort.setSelected(true);
                return;
            }
            router.execute(() -> service.forwardPort(on));
        });
        forwardStateRow = row(forwardLight, Box.createHorizontalStrut(6), forwardState, Box.createHorizontalGlue());
        forwardStateRow.setVisible(false);
        refused.setForeground(WARN);
        refused.setFont(refused.getFont().deriveFont(Font.BOLD));
        forwardHelp = warning(refused, wrapped(TEXT.getMessage("lblWebConsoleRefusedAbout"), WARN_TEXT, HELP_WIDTH),
                row(button(TEXT.getMessage("lblTryAgain"), () -> router.execute(() -> service.forwardPort(true))), Box.createHorizontalStrut(8),
                        button(TEXT.getMessage("lblWebConsoleForwardedMyself"), () -> router.execute(() -> service.forwardPort(false))),
                        Box.createHorizontalStrut(12), Box.createHorizontalGlue(), link(TEXT.getMessage("lblWebConsoleSetupGuide"), () -> open(GUIDE))));
        forwardHelp.setVisible(false);

        quitWhenEmpty.setEnabled(false);
        quitWhenEmpty.addActionListener(e -> service.quitWhenEmpty(quitWhenEmpty.isSelected()));
        openOnStart.addActionListener(e -> keep(FNetPref.WEB_OPEN_BROWSER, openOnStart.isSelected()));
        ownWindow.addActionListener(e -> keep(FNetPref.WEB_BROWSER_OWN_WINDOW, ownWindow.isSelected()));
        browserBox.setEnabled(false);
        ownWindow.setEnabled(false);
        browserBox.setRenderer(new BrowserRenderer());
        browserBox.getAccessibleContext().setAccessibleName(TEXT.getMessage("lblWebConsoleBrowser"));
        browserBox.addActionListener(e -> pickBrowser());
        reset.addActionListener(e -> resetToken());

        main = new JPanel() {
            @Override
            public Dimension getPreferredSize() {
                final Dimension size = super.getPreferredSize();
                size.width = Math.max(size.width, widest);
                return size;
            }
        };
        main.setLayout(new BoxLayout(main, BoxLayout.PAGE_AXIS));
        main.setBorder(BorderFactory.createEmptyBorder(14, 26, 12, 26));
        final Color quiet = UIManager.getColor("Label.disabledForeground");
        section(main, row(light, Box.createHorizontalStrut(10), stack(state, stack(players, keepOpen)),
                        Box.createHorizontalGlue(), browse, Box.createHorizontalStrut(8), startStop),
                progress, startHelp);
        netField = linkRow("lblWebConsoleOnInternet", netAddress, Box.createHorizontalGlue(), retryNet, Box.createHorizontalStrut(8), copyNet);
        final JPanel connection = new JPanel();
        connection.setLayout(new BoxLayout(connection, BoxLayout.PAGE_AXIS));
        connection.setBackground(FOOT);
        connection.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, DIVIDER),
                BorderFactory.createEmptyBorder(6, 10, 6, 10)));
        for (final JComponent part : new JComponent[]{row(forwardPort, Box.createHorizontalGlue()), forwardStateRow}) {
            part.setAlignmentX(0f);
            connection.add(part);
        }
        forwardStateRow.setBorder(BorderFactory.createEmptyBorder(5, 0, 0, 0));
        final JPanel links = new JPanel();
        links.setLayout(new BoxLayout(links, BoxLayout.PAGE_AXIS));
        links.setBackground(Color.WHITE);
        links.setBorder(BorderFactory.createLineBorder(FIELD_EDGE));
        final JPanel homeRow = linkRow("lblWebConsoleOnNetwork", homeAddress, Box.createHorizontalGlue(), copyHome, moreHome);
        netField.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, DIVIDER), netField.getBorder()));
        for (final JComponent part : new JComponent[]{homeRow, netField, connection}) {
            part.setAlignmentX(0f);
            links.add(part);
        }
        section(main, stack(row(title(TEXT.getMessage("lblWebMatchBarInvite")), Box.createHorizontalGlue(), reset),
                        wrapped(TEXT.getMessage("lblWebConsoleInviteAbout"), quiet, TEXT_WIDTH)),
                links, forwardHelp);
        section(main, title(TEXT.getMessage("lblSettings")),
                stack(row(new JLabel(TEXT.getMessage("lblWebConsoleHostPassword")), Box.createHorizontalStrut(12), passwordBox(), Box.createHorizontalGlue()),
                        wrapped(TEXT.getMessage("lblWebConsoleHostPasswordAbout"), quiet, TEXT_WIDTH)),
                row(new JLabel(TEXT.getMessage("lblWebConsoleBrowser")), Box.createHorizontalStrut(12), browserBox, Box.createHorizontalStrut(12),
                        ownWindow, Box.createHorizontalGlue()),
                openOnStart, quitWhenEmpty);
        final JPanel foot = row(Box.createHorizontalGlue(), link(TEXT.getMessage("lblExportLogs"), this::exportLogs));
        // A row left centred would push every left-aligned row in by half its width
        foot.setAlignmentX(0f);
        main.add(foot);

        frame = new JFrame(TEXT.getMessage("lblWebConsoleTitle"));
        frame.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(final WindowEvent e) {
                if (up && service.playersHere() > 0 && !confirmed("lblWebConsoleCloseAsk", "lblWebConsoleCloseForge")) {
                    return;
                }
                quit();
            }
        });
        // The rows sit at the top of a scrolling pane. They keep their own heights, and a screen that is too short can still scroll to them all
        final JPanel top = new JPanel(new BorderLayout());
        top.add(main, BorderLayout.NORTH);
        final JScrollPane scroll = new JScrollPane(top, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(null);
        frame.getContentPane().add(scroll, BorderLayout.CENTER);
        frame.setLocationByPlatform(true);
        refit();
        frame.setVisible(true);

        new Timer(1000, e -> {
            final int here = service == null ? 0 : service.playersHere();
            players.setText(up ? TEXT.getMessage("lblWebConsolePlayersConnected", here) : " ");
        }).start();
    }

    /** Sizes the window to fit what it shows. That changes as the help is shown and hidden. */
    private void refit() {
        fit();
        // The gap under a part is shown by an event that runs after the part's own event, so the window is fitted again after it
        SwingUtilities.invokeLater(this::fit);
    }

    private void fit() {
        // Use the width of the widest part, shown or not, so the window keeps one width as help is shown and hidden
        for (final Component part : main.getComponents()) {
            widest = Math.max(widest, part.getPreferredSize().width + main.getInsets().left + main.getInsets().right);
        }
        frame.pack();
        frame.setSize(frame.getWidth(), Math.min(frame.getHeight(), GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds().height));
    }

    /** A group's heading, a size above the labels inside the group. */
    private static JLabel title(final String words) {
        final JLabel label = heading(words);
        label.setFont(label.getFont().deriveFont(label.getFont().getSize2D() + 1f));
        return label;
    }

    /** The password box is only as wide as a password needs, not the width of the window. */
    private static JPanel passwordBox() {
        final JPanel box = field(hostPasswordField());
        box.setMaximumSize(box.getPreferredSize());
        return box;
    }

    /** Kept when the player presses Enter or leaves the field, so a half-typed password is never saved. */
    private static JPasswordField hostPasswordField() {
        final JPasswordField field = new JPasswordField(ServerControl.hostPassword(), 18);
        field.setBorder(null);
        field.setOpaque(false);
        field.getAccessibleContext().setAccessibleName(TEXT.getMessage("lblWebConsoleHostPassword"));
        final Runnable keep = () -> ServerControl.hostPassword(new String(field.getPassword()));
        field.addActionListener(e -> keep.run());
        field.addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(final FocusEvent e) {
                keep.run();
            }
        });
        return field;
    }

    private void open(final String address) {
        try {
            ui.browseToUrl(address);
        } catch (final IOException | URISyntaxException e) {
            netLog.warn(e, "Open {} in a browser", address);
        }
    }

    private void quit() {
        if (quitting) {
            return;
        }
        quitting = true;
        onQuit.run();
    }

    @Override
    public void setDescription(final String s0) {
        SwingUtilities.invokeLater(() -> progress.setString(s0));
    }

    @Override
    public void setValue(final int value) {
        SwingUtilities.invokeLater(() -> progress.setValue(value));
    }

    @Override
    public void reset() {
        SwingUtilities.invokeLater(() -> progress.setValue(0));
    }

    @Override
    public void setShowETA(final boolean b0) {
    }

    @Override
    public void setShowCount(final boolean b0) {
    }

    @Override
    public void setPercentMode(final boolean percentMode0) {
    }

    @Override
    public int getMaximum() {
        return progress.getMaximum();
    }

    @Override
    public void setMaximum(final int maximum) {
        SwingUtilities.invokeLater(() -> {
            progress.setIndeterminate(maximum <= 0);
            progress.setMaximum(Math.max(1, maximum));
        });
    }

    public void close() {
        quitting = true;
        SwingUtilities.invokeLater(() -> {
            if (frame != null) {
                frame.dispose();
            }
        });
    }

    /** Shows the menu's heading as a label that cannot be chosen, and a line between the browsers found and the other entries. */
    private static final class BrowserRenderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(final JList<?> list, final Object value, final int index, final boolean selected, final boolean focused) {
            if (index < 0 || !(value instanceof BrowserChoice choice)) {
                return super.getListCellRendererComponent(list, value, index, selected, focused);
            }
            final boolean heading = choice.heading();
            final JLabel label = (JLabel) super.getListCellRendererComponent(list, value, index, selected && !heading, focused && !heading);
            if (heading) {
                label.setForeground(UIManager.getColor("Label.disabledForeground"));
                label.setFont(label.getFont().deriveFont(label.getFont().getSize2D() - 1f));
            } else {
                label.setBorder(BorderFactory.createEmptyBorder(1, 12, 1, 4));
            }
            if (WebMain.DEFAULT_BROWSER.equals(choice.program())) {
                label.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, UIManager.getColor("Separator.foreground")),
                        BorderFactory.createEmptyBorder(3, 12, 1, 4)));
            }
            return label;
        }
    }

    /** Most of a circle, ending in an arrowhead. */
    private static final class ResetIcon implements Icon {
        private static final int SIZE = 14;

        @Override
        public void paintIcon(final Component c, final Graphics g, final int x, final int y) {
            final Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.translate(x, y);
            g2.scale(SIZE / 16.0, SIZE / 16.0);
            g2.setColor(c.isEnabled() ? UIManager.getColor("Label.foreground") : UIManager.getColor("Label.disabledForeground"));
            g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.draw(new Arc2D.Double(2.5, 2.5, 11, 11, 0, -314, Arc2D.OPEN));
            final Path2D head = new Path2D.Double();
            head.moveTo(12.2, 1.2);
            head.lineTo(12.2, 4.3);
            head.lineTo(9.1, 4.3);
            g2.draw(head);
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

    /** A lamp, filled while lit and an empty ring while not. */
    private static final class Light extends JComponent {
        private static final int SIZE = 11;
        private boolean on;

        Light() {
            final Dimension size = new Dimension(SIZE, SIZE);
            setPreferredSize(size);
            setMinimumSize(size);
            setMaximumSize(size);
        }

        void lit(final boolean value) {
            on = value;
            repaint();
        }

        @Override
        protected void paintComponent(final Graphics g) {
            final Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(on ? LIT : DARK);
            if (on) {
                g2.fillOval(0, 0, SIZE - 1, SIZE - 1);
            } else {
                g2.drawOval(0, 0, SIZE - 1, SIZE - 1);
            }
            g2.dispose();
        }
    }
}
