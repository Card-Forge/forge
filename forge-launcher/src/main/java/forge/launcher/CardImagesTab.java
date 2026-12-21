package forge.launcher;

import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.Color;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

/** Holds the CardImagesPanel, which runs on an installed client's classes because this jar carries no card data. */
final class CardImagesTab extends JPanel {
    private final Consumer<String> status;
    private URLClassLoader client;
    /** The current opening of the tab, or null while closed. An earlier one may still be running. */
    private SwingWorker<URLClassLoader, Void> opening;

    CardImagesTab(Consumer<String> status) {
        super(new BorderLayout());
        setBackground(Color.WHITE);
        this.status = status;
    }

    /** @param clientJar finds the jar of an installed client */
    void open(Path installDir, Callable<Path> clientJar) {
        if (opening != null) {
            return;
        }
        opening = new SwingWorker<URLClassLoader, Void>() {
            @Override
            protected URLClassLoader doInBackground() throws Exception {
                // a copy, since Windows could not update the installed jar while it is in use
                URL copy = Main.tempCopy(clientJar.call(), "forge-client-").toUri().toURL();
                URL launcher = Main.class.getProtectionDomain().getCodeSource().getLocation();
                return new URLClassLoader(new URL[]{launcher, copy}, ClassLoader.getPlatformClassLoader());
            }

            @Override
            protected void done() {
                try {
                    URLClassLoader loaded = get();
                    if (opening != this) {
                        loaded.close();
                        return;
                    }
                    client = loaded;
                    Consumer<String> statusWhileOpen = text -> {
                        if (opening == this) {
                            status.accept(text);
                        }
                    };
                    add((JComponent) client.loadClass(CardImagesPanel.class.getName())
                            .getConstructor(Path.class, Consumer.class).newInstance(installDir, statusWhileOpen));
                } catch (Exception | LinkageError e) {
                    if (opening != this) {
                        return;
                    }
                    add(new JLabel("Could not open card images: " + LauncherFrame.rootMessage(e), JLabel.CENTER));
                }
                revalidate();
                repaint();
            }
        };
        opening.execute();
    }

    /** Drops the loaded cards, so the tab reads them again after an update or a change of folder. */
    void close() {
        removeAll();
        opening = null;
        if (client != null) {
            try {
                client.close();
            } catch (IOException e) {
                // only the temp copy stays open
            }
            client = null;
        }
    }
}
