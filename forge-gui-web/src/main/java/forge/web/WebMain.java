package forge.web;

import forge.error.ExceptionHandler;
import forge.gui.GuiBase;
import forge.gui.error.BugReporter;
import forge.localinstance.properties.ForgeConstants;
import forge.localinstance.properties.ForgeNetPreferences.FNetPref;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.util.IHasForgeLog;
import forge.util.Localizer;
import forge.util.OperatingSystem;
import forge.web.console.ServerConsole;

import java.io.File;
import java.io.IOException;
import java.lang.ProcessBuilder.Redirect;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** The program's entry point. It loads Forge, opens the server window, starts the web service and opens its link in the host's browser. */
public final class WebMain implements IHasForgeLog {
    /** How long the process waits after the last browser leaves before it quits, unless the console is set to keep it open. */
    private static final long IDLE_MILLIS = 15_000;

    private WebMain() {}

    public static void main(final String[] args) throws Exception {
        BugReporter.initSentry();
        final WebGuiBase ui = new WebGuiBase();
        GuiBase.setInterface(ui);
        ExceptionHandler.registerErrorHandling();
        GuiBase.logHWInfo();
        final CountDownLatch quit = new CountDownLatch(1);
        // The console uses the player's language, which is known before FModel loads the rest
        Localizer.getInstance().initialize(FModel.getPreferences().getPref(FPref.UI_LANGUAGE), ForgeConstants.LANG_DIR);
        // The console opens before the cards are read, because reading them takes long enough to look like a failure
        final ServerConsole console = ServerConsole.open(ui, quit::countDown);
        FModel.initialize(console, prefs -> null, false);
        // The server starts without the data for card-based deck generation, which takes seconds to load and is not loaded at all with lazy card loading
        if (!FModel.getPreferences().getPrefBoolean(FPref.LOAD_CARD_SCRIPTS_LAZILY)) {
            final Thread deckGen = new Thread(FModel::loadDeckGenMatrix, "DeckGenData");
            deckGen.setDaemon(true);
            deckGen.start();
        }
        final ServerControl service = new ServerControl(ui, IDLE_MILLIS, quit::countDown, console != null);
        // Ctrl+C or a machine shutdown skips the finally below, and without this hook a forwarded port would stay open on the router
        Runtime.getRuntime().addShutdownHook(new Thread(service::stop, "ForgeWebShutdown"));
        try {
            if (console != null) {
                console.starting(Localizer.getInstance().getMessage("lblStartingServer"));
            }
            Exception failure = null;
            try {
                service.start();
            } catch (final Exception e) {
                // The console stays open to show the error and let the host start again, but without a console there is nothing to wait for
                if (console == null) {
                    throw e;
                }
                netLog.error(e, "Could not start the server");
                failure = e;
            }
            if (console != null) {
                console.attach(service, failure);
            }
            if (service.running() && !Boolean.getBoolean("forge.web.noBrowser") && FModel.getNetPreferences().getPrefBoolean(FNetPref.WEB_OPEN_BROWSER)) {
                openBrowser(service.url(), ui);
            }
            quit.await();
        } finally {
            service.stop();
            if (console != null) {
                console.close();
            }
        }
        // Some engine and netplay threads are not daemons
        System.exit(0);
    }

    /** A browser found on this computer. program is a path, or an app name on macOS. */
    public record Browser(String name, String program) {
    }

    /** Whether the program is a Chromium browser, which has a window without tabs or an address bar. */
    public static boolean hasOwnWindow(final String program) {
        final String lower = new File(program).getName().toLowerCase(Locale.ROOT);
        return lower.contains("edge") || lower.contains("chrom") || lower.contains("brave") || lower.contains("vivaldi");
    }

    /** The WEB_BROWSER value that opens the system's default browser in an ordinary tab. */
    public static final String DEFAULT_BROWSER = "default";

    /** The browser the host chose, or DEFAULT_BROWSER. Until the host chooses, it is the first browser found. */
    public static String chosenBrowser() {
        final String chosen = FModel.getNetPreferences().getPref(FNetPref.WEB_BROWSER);
        if (!chosen.isEmpty()) {
            return chosen;
        }
        final List<Browser> found = browsers();
        // A browser with its own window looks like an app, so one is preferred
        return found.stream().filter(b -> hasOwnWindow(b.program())).findFirst().or(() -> found.stream().findFirst())
                .map(Browser::program).orElse(DEFAULT_BROWSER);
    }

    public static void chooseBrowser(final String program) {
        FModel.getNetPreferences().setPref(FNetPref.WEB_BROWSER, program);
        FModel.getNetPreferences().save();
    }

    public static void openBrowser(final String url, final WebGuiBase ui) {
        final String chosen = chosenBrowser();
        if (!DEFAULT_BROWSER.equals(chosen)) {
            final boolean ownWindow = hasOwnWindow(chosen) && FModel.getNetPreferences().getPrefBoolean(FNetPref.WEB_BROWSER_OWN_WINDOW);
            if (launch(command(chosen, url, ownWindow), OperatingSystem.isMac())) {
                return;
            }
        }
        try {
            ui.browseToUrl(url);
        } catch (final IOException | URISyntaxException e) {
            netLog.warn(e, "Open {} in a browser", url);
        }
    }

    /** On macOS the command is open, which starts the app through the system as a click would, wherever it is installed. */
    private static List<String> command(final String program, final String url, final boolean ownWindow) {
        if (OperatingSystem.isMac()) {
            return ownWindow ? List.of("open", "-na", program, "--args", "--app=" + url) : List.of("open", "-a", program, url);
        }
        return List.of(program, ownWindow ? "--app=" + url : url);
    }

    /**
     * Starts a browser. open exits at once with a non-zero code when there is no such app. If it is still running after the wait, the app is starting.
     */
    private static boolean launch(final List<String> command, final boolean checkExit) {
        try {
            // Nothing reads the browser's output, and a browser that fills the pipe stops
            final Process process = new ProcessBuilder(command).redirectOutput(Redirect.DISCARD).redirectError(Redirect.DISCARD).start();
            return !checkExit || !process.waitFor(5, TimeUnit.SECONDS) || process.exitValue() == 0;
        } catch (final IOException e) {
            netLog.warn(e, "Could not start {}", command.get(0));
            return false;
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** The browsers installed on this computer, Chromium browsers first. */
    public static List<Browser> browsers() {
        final List<Browser> found = new ArrayList<>();
        if (OperatingSystem.isMac()) {
            for (final String app : new String[]{"Google Chrome", "Microsoft Edge", "Chromium", "Brave Browser", "Firefox", "Safari"}) {
                if (new File("/Applications/" + app + ".app").isDirectory()
                        || new File(System.getProperty("user.home"), "Applications/" + app + ".app").isDirectory()) {
                    found.add(new Browser(app, app));
                }
            }
        } else if (OperatingSystem.isWindows()) {
            final String[][] known = {{"Microsoft Edge", "Microsoft\\Edge\\Application\\msedge.exe"}, {"Google Chrome", "Google\\Chrome\\Application\\chrome.exe"},
                    {"Brave", "BraveSoftware\\Brave-Browser\\Application\\brave.exe"}, {"Firefox", "Mozilla Firefox\\firefox.exe"}};
            for (final String[] browser : known) {
                for (final String base : new String[]{System.getenv("ProgramFiles(x86)"), System.getenv("ProgramFiles"), System.getenv("LOCALAPPDATA")}) {
                    if (base != null && new File(base, browser[1]).isFile()) {
                        found.add(new Browser(browser[0], new File(base, browser[1]).getPath()));
                        break;
                    }
                }
            }
        } else {
            final String[][] known = {{"Chromium", "chromium"}, {"Chromium", "chromium-browser"}, {"Google Chrome", "google-chrome"},
                    {"Microsoft Edge", "microsoft-edge"}, {"Brave", "brave-browser"}, {"Firefox", "firefox"}};
            for (final String[] browser : known) {
                for (final String dir : System.getenv().getOrDefault("PATH", "").split(File.pathSeparator)) {
                    final File program = new File(dir, browser[1]);
                    if (program.isFile() && found.stream().noneMatch(b -> b.name().equals(browser[0]))) {
                        found.add(new Browser(browser[0], program.getPath()));
                        break;
                    }
                }
            }
        }
        return found;
    }
}
