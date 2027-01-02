package forge.web;

import forge.gamemodes.net.NetworkLogConfig;
import forge.gamemodes.net.server.PortForward;
import forge.localinstance.properties.ForgeNetPreferences.FNetPref;
import forge.model.FModel;
import forge.util.IHasForgeLog;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.function.Consumer;

/** The web server, in a form the console can stop and start again. The join token is kept between launches, so links and bookmarks keep working until the host resets it. */
public final class ServerControl implements IHasForgeLog {
    /** Set at launch to keep the server running after its browsers leave, for example when there is no console to change the option in. */
    public static final boolean KEEP_OPEN = Boolean.getBoolean("forge.web.keepOpen");
    private final WebGuiBase ui;
    private final long idleMillis;
    private final Runnable onQuit;
    /** True when a console is on screen. The console itself shows that Forge is running and waiting. */
    private final boolean consoleShown;
    private String token;
    private WebServer server;
    private volatile WebHub sessions;
    private boolean quitWhenEmpty = quitsWhenEmpty();
    private volatile PortForward forward;
    private volatile Forwarding forwarding = Forwarding.OFF;
    private volatile Consumer<Forwarding> onForwarding = f -> { };

    /** The state of the request to the router to forward the port. */
    public enum Forwarding { OFF, ASKING, FORWARDED, REFUSED }

    ServerControl(final WebGuiBase ui, final long idleMillis, final Runnable onQuit, final boolean consoleShown) {
        this.ui = ui;
        this.idleMillis = idleMillis;
        this.onQuit = onQuit;
        this.consoleShown = consoleShown;
        token = FModel.getNetPreferences().getPref(FNetPref.WEB_JOIN_TOKEN);
        if (token.isEmpty()) {
            resetToken();
        }
    }

    /** Makes a new join token and keeps it, so every link made before stops working. Pages already open are given the new token. */
    public synchronized void resetToken() {
        token = newToken();
        FModel.getNetPreferences().setPref(FNetPref.WEB_JOIN_TOKEN, token);
        FModel.getNetPreferences().save();
        if (server != null) {
            server.token(token);
        }
    }

    private static String newToken() {
        final byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    public synchronized boolean running() {
        return server != null;
    }

    /** Binds the port. Does nothing if it is already bound. */
    public synchronized void start() throws InterruptedException {
        if (server != null) {
            return;
        }
        // One log for the whole time the port is bound, starting before the first table
        NetworkLogConfig.activateNetworkLogging();
        final WebHub fresh = new WebHub(ui, idleMillis, onQuit);
        final WebServer bound;
        try {
            bound = new WebServer(fresh, token);
        } catch (final Exception e) {
            // Otherwise the sessions' idle timer would quit Forge a few seconds after the port failed to bind
            fresh.shutdown();
            throw e;
        }
        fresh.setServer(bound);
        if (consoleShown) {
            fresh.visibleElsewhere();
        }
        fresh.quitWhenEmpty(quitWhenEmpty);
        sessions = fresh;
        server = bound;
        // The address carries the link token, and netLog also writes this line to the network log file
        netLog.info("Forge web UI: {}", bound.url());
        netLog.info("The web server has started on port {}.", bound.port());
        if (forwardPort()) {
            openForward();
        }
    }

    /** Closes the port and drops every seat. Does nothing if it is already stopped. */
    public synchronized void stop() {
        if (server == null) {
            return;
        }
        closeForward();
        sessions.shutdown();
        server.close();
        sessions = null;
        server = null;
        netLog.info("The web server has stopped.");
        NetworkLogConfig.deactivateNetworkLogging();
    }

    /** Whether Forge closes when every player has left, as the host last chose. */
    public static boolean quitsWhenEmpty() {
        return !KEEP_OPEN && FModel.getNetPreferences().getPrefBoolean(FNetPref.WEB_QUIT_WHEN_EMPTY);
    }

    /** Kept between runs. */
    public synchronized void quitWhenEmpty(final boolean value) {
        FModel.getNetPreferences().setPref(FNetPref.WEB_QUIT_WHEN_EMPTY, value);
        FModel.getNetPreferences().save();
        quitWhenEmpty = value;
        if (sessions != null) {
            sessions.quitWhenEmpty(value);
        }
    }

    /** Whether the router is asked to forward the port whenever the server starts. This is desktop's UPnP preference, and only ALWAYS forwards because the console cannot ask the host each time. */
    public boolean forwardPort() {
        return "ALWAYS".equalsIgnoreCase(FModel.getNetPreferences().getPref(FNetPref.UPnP));
    }

    public synchronized void forwardPort(final boolean value) {
        FModel.getNetPreferences().setPref(FNetPref.UPnP, value ? "ALWAYS" : "NEVER");
        FModel.getNetPreferences().save();
        if (!value) {
            closeForward();
        } else if (server != null) {
            openForward();
        } else {
            onForwarding.accept(forwarding);
        }
    }

    /** The listener is called at once with the current state and then on every change, on the caller's thread except for the router's answer, which arrives on a UPnP thread. */
    public synchronized void onForwarding(final Consumer<Forwarding> listener) {
        onForwarding = listener;
        listener.accept(forwarding);
    }

    private void openForward() {
        if (forward != null) {
            forward.close();
        }
        final int port = server.port();
        final PortForward asking = new PortForward(port);
        forward = asking;
        setForwarding(Forwarding.ASKING);
        // The answer takes no lock. It arrives on a UPnP thread, and stop() may wait for that thread while holding this object's lock
        asking.open(accepted -> {
            if (forward == asking) {
                if (accepted) {
                    netLog.info("The router is forwarding port {}.", port);
                } else {
                    netLog.warn("The router did not forward port {}. Players on the internet cannot join until it is forwarded.", port);
                }
                setForwarding(accepted ? Forwarding.FORWARDED : Forwarding.REFUSED);
            }
        });
    }

    private void closeForward() {
        if (forward != null) {
            forward.close();
            forward = null;
        }
        setForwarding(Forwarding.OFF);
    }

    /** Whether a browser on another machine must give a password to take the host's seat. */
    public static boolean hostPasswordSet() {
        return !hostPassword().isEmpty();
    }

    /** The comparison takes constant time, so the time a guess takes reveals nothing about the password. */
    static boolean hostPasswordMatches(final String given) {
        return given != null && MessageDigest.isEqual(given.getBytes(StandardCharsets.UTF_8), hostPassword().getBytes(StandardCharsets.UTF_8));
    }

    public static String hostPassword() {
        return FModel.getNetPreferences().getPref(FNetPref.WEB_HOST_PASSWORD);
    }

    /** Kept between runs. An empty password lets anyone with the link take the host's seat. */
    public static void hostPassword(final String value) {
        FModel.getNetPreferences().setPref(FNetPref.WEB_HOST_PASSWORD, value);
        FModel.getNetPreferences().save();
    }

    private void setForwarding(final Forwarding value) {
        forwarding = value;
        if (sessions != null) {
            sessions.portForwarded(value == Forwarding.FORWARDED);
        }
        onForwarding.accept(value);
    }

    /** The host's own link, or null while stopped. */
    public synchronized String url() {
        return server == null ? null : server.url();
    }

    /** A link for another player at one of this machine's addresses, or null while stopped. */
    public synchronized String inviteUrl(final String address) {
        return server == null ? null : server.inviteUrl(address);
    }

    /** Takes no lock, so the console can call it on the event thread while a stop is in progress. */
    public int playersHere() {
        final WebHub now = sessions;
        return now == null ? 0 : now.playersHere();
    }

    /** The port the browser connects on. While stopped, the port that the next start will use. */
    public synchronized int port() {
        return server == null ? WebServer.configuredPort() : server.port();
    }
}
