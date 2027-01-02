/*
 * Forge: Play Magic: the Gathering.
 * Copyright (C) 2011  Forge Team
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package forge.gui.error;

import forge.game.ability.IllegalAbilityException;
import forge.gui.FThreads;
import forge.gui.GuiBase;
import forge.gui.util.SOptionPane;
import forge.localinstance.properties.ForgePreferences;
import forge.model.FModel;
import forge.util.BuildInfo;
import forge.util.Localizer;
import io.sentry.Sentry;

import java.io.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * The class ErrorViewer. Enables showing and saving error messages that
 * occurred in forge.
 *
 * @author Clemens Koza
 * @version V1.0 02.08.2009
 */
public class BugReporter {
    private static final int STACK_OVERFLOW_MAX_MESSAGE_LEN = 16 * 1024;

    private static Throwable exception;
    private static String message;


    /**
     * Shows exception information in a format ready to post to the forum as a
     * crash report. Uses the exception's message as the reason if message is
     * null.
     */
    public static void reportException(final Throwable ex, final String message) {
        if (ex == null) {
            return;
        }
        exception = ex;
        if (message != null) {
            System.err.printf("%s > %s%n", FThreads.debugGetCurrThreadId(), message);
        }
        System.err.print(FThreads.debugGetCurrThreadId() + " > ");
        ex.printStackTrace();

        final StringBuilder sb = new StringBuilder();
        if (null != message && !message.isEmpty()) {
            Sentry.addBreadcrumb(message);
            sb.append(FThreads.debugGetCurrThreadId()).append(" > ").append(message).append("\n");
        }

        final StringWriter sw = new StringWriter();
        final PrintWriter pw = new PrintWriter(sw);
        ex.printStackTrace(pw);

        final String swStr = sw.toString();
        if (ex instanceof StackOverflowError && swStr.length() >= STACK_OVERFLOW_MAX_MESSAGE_LEN) {
            // most likely a cycle.  only take first portion so the message
            // doesn't grow too large to post
            sb.append(swStr, 0, STACK_OVERFLOW_MAX_MESSAGE_LEN);
            sb.append("\n... (truncated)");
        }
        else {
            sb.append(swStr);
        }
        if ((!(exception instanceof IllegalAbilityException iae) || !iae.isCustom()) && isSentryEnabled()) {
            sendSentry();
        } else {
            GuiBase.getInterface().showBugReportDialog(Localizer.getInstance().getMessageorUseDefault("lblReportCrash", "Report a Crash"), sb.toString(), true);
        }
    }

    /**
     * Starts Sentry for a client that runs on a desktop JVM. Call it first in main, before the GUI is set.
     * <p>
     * Sentry chains to the default uncaught-exception handler it finds, and with none it reports a crash without
     * printing it. So this first installs a handler that prints, to keep a startup crash visible.
     * {@link forge.error.ExceptionHandler#registerErrorHandling()} cannot do this job: it needs the GUI to be set,
     * and setting the GUI can itself crash. It replaces this handler once it runs.
     */
    public static void initSentry() {
        Thread.setDefaultUncaughtExceptionHandler((t, ex) -> {
            System.err.println("Uncaught exception in thread " + t.getName() + ":");
            ex.printStackTrace();
            System.err.flush();
        });
        Sentry.init(options -> {
            options.setEnableExternalConfiguration(true);
            options.setRelease(BuildInfo.getVersionString());
            options.setEnvironment(System.getProperty("os.name"));
            options.setTag("Java Version", System.getProperty("java.version"));
            options.setShutdownTimeoutMillis(5000);
            // these belong to sentry.properties, but somehow some OS/Zip tool discards it?
            if (options.getDsn() == null || options.getDsn().isEmpty())
                options.setDsn("https://87bc8d329e49441895502737c069067b@sentry.asgardsrealm.net/3");
        }, true);
    }

    public static boolean isSentryEnabled() {
        return FModel.getPreferences().getPrefBoolean(ForgePreferences.FPref.USE_SENTRY);
    }
    /**
     * Alias for reportException(ex, null).
     */
    public static void reportException(final Throwable ex) {
        reportException(ex, null);
    }

    /**
     * Alias for reportException(ex, String.format(format, args)).
     */
    public static void reportException(final Throwable ex, final String format, final Object... args) {
        reportException(ex, String.format(format, args));
    }

    /**
     * Shows a forum post template for reporting a bug.
     */
    public static void reportBug(final String details) {
        final StringBuilder sb = new StringBuilder();
        if (null != details && !details.isEmpty()) {
            sb.append("\n\n");
            sb.append(details);
        }
        message = sb.toString();

        if (isSentryEnabled()) {
            sendSentry();
        } else {
            GuiBase.getInterface().showBugReportDialog(Localizer.getInstance().getMessageorUseDefault("btnReportBug", "Report a Bug"), message, false);
        }
    }

    public static void saveToFile(final String error) {
        File f;
        String text;
        if (GuiBase.getInterface().isLibgdxPort()) {
            text = GuiBase.getHWInfo() + "\n\n" + error;
            // Save in downloads directory instead for easy access without filepicker
            String filename = "forge-bug-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss")) + ".txt";
            f = new File(GuiBase.getDownloadsDir() + filename);
        } else {
            text = error;
            final long curTime = System.currentTimeMillis();
            for (int i = 0; ; i++) {
                final String name = String.format("%TF-%02d.txt", curTime, i);
                f = new File(name);
                if (!f.exists()) {
                    break;
                }
            }

            f = GuiBase.getInterface().getSaveFile(f);
        }

        try (BufferedWriter bw = new BufferedWriter(new FileWriter(f))){
            bw.write(text);
        } catch (final IOException ex) {
            SOptionPane.showMessageDialog(Localizer.getInstance().getMessage("lblThereErrorWasDuringSaving", ex),
            Localizer.getInstance().getMessage("lblErrorSavingFile"), SOptionPane.ERROR_ICON);
        }
    }

    public static void sendSentry() {
        try {
            if (exception != null) {
                Sentry.captureException(exception);
            } else if (message !=null) {
                Sentry.captureMessage(message);
            }
        } catch (Exception ignored) {}
    }

    /**
     * Private constructor to prevent instantiation.
     */
    private BugReporter() {
    }
}
