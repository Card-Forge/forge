package forge.app;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Graphics;
import forge.gui.error.BugReporter;
import forge.interfaces.IDeviceAdapter;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.util.*;
import org.apache.commons.lang3.tuple.Pair;
import org.jupnp.UpnpServiceConfiguration;
import org.lwjgl.glfw.GLFW;

import javax.imageio.ImageIO;
import java.awt.Desktop;
import java.awt.Font;
import java.awt.SplashScreen;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Date;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.BiFunction;

public class Main {
    private static final String versionString = BuildInfo.getVersionString();
    public static void main(String[] args) {
        BugReporter.initSentry();
        if (!OperatingSystem.isWindows()) {
            /* Prevents crash on non Windows OS before creating the LWJGL3 window.
               It seems it defeats the purpose of having a splash image since
               this is an indicator if the LWJGL3 has booted up succesfully. */
            closeSplash();
        }
        new GameLauncher(versionString, args);
    }
    public static void closeSplash() {
        try {
            Optional.ofNullable(SplashScreen.getSplashScreen()).ifPresent(SplashScreen::close);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
    public static class DesktopAdapter implements IDeviceAdapter {
        private final String switchOrientationFile;
        private Map<String, String> systemFonts;

        DesktopAdapter(String switchOrientationFile0) {
            switchOrientationFile = switchOrientationFile0;
        }

        //just assume desktop always connected to wifi
        @Override
        public boolean isConnectedToInternet() {
            return true;
        }

        @Override
        public boolean isConnectedToWifi() {
            return true;
        }

        @Override
        public String getDownloadsDir() {
            return System.getProperty("user.home") + "/Downloads/";
        }

        @Override
        public String getVersionString() {
            return versionString;
        }

        @Override
        public String getLatestChanges(String commitsAtom, Date buildDateOriginal, Date max) {
            return RSSReader.getCommitLog(commitsAtom, buildDateOriginal, max);
        }

        @Override
        public String getReleaseTag(String releaseAtom) {
            return RSSReader.getLatestReleaseTag(releaseAtom);
        }

        @Override
        public boolean openFile(String filename) {
            try {
                File installer = new File(filename);
                if (installer.exists()) {
                    if (filename.endsWith(".jar")) {
                        installer.setExecutable(true, false);
                        Desktop.getDesktop().open(installer);
                    } else {
                        Desktop.getDesktop().open(installer.getParentFile());
                    }
                }
                return true;
            } catch (IOException e) {
                e.printStackTrace();
            }
            return false;
        }

        @Override
        public void restart() {
            if (RestartUtil.prepareForRestart()) {
                // Calls dispose()
                Gdx.app.exit();
                // Commented out System.exit(0) since the thread are set to daemon so the game will gracefully exit
                // while disposing assets. Non daemon threads and System.exit(0) will cause the exit code -1073740791 (0xC0000409)
                //System.exit(0);
            }
        }

        @Override
        public void exit() {
            // Calls dispose()
            Gdx.app.exit();
            // Commented out System.exit(0) since the thread are set to daemon so the game will gracefully exit
            // while disposing assets. Non daemon threads and System.exit(0) will cause the exit code -1073740791 (0xC0000409)
            //System.exit(0);
        }

        @Override
        public void closeSplashScreen() {
            closeSplash();
        }

        @Override
        public boolean isTablet() {
            return true; //treat desktop the same as a tablet
        }

        @Override
        public void setLandscapeMode(boolean landscapeMode) {
            //create file to indicate that landscape mode should be used
            if (landscapeMode) {
                FileUtil.writeFile(switchOrientationFile, "1");
            } else {
                FileUtil.deleteFile(switchOrientationFile);
            }
        }

        @Override
        public void preventSystemSleep(boolean preventSleep) {
            OperatingSystem.preventSystemSleep(preventSleep);
        }

        @Override
        public void convertToJPEG(InputStream input, OutputStream output) throws IOException {
            BufferedImage image = ImageIO.read(input);
            ImageIO.write(image, "jpg", output);
        }

        @Override
        public void convertToPNG(InputStream input, OutputStream output) throws IOException {
            BufferedImage image = ImageIO.read(input);
            ImageIO.write(image, "png", output);
        }

        @Override
        public void decodeWebp(File file, BiFunction<Integer, Integer, ByteBuffer> rgba) throws IOException {
            BufferedImage image = ImageIO.read(file);
            if (image == null)
                throw new IOException("Not a WebP image");
            int w = image.getWidth(), h = image.getHeight();
            byte[] pixels = new byte[w * h * 4];
            if (image.getType() == BufferedImage.TYPE_3BYTE_BGR) {
                // getRGB converts each pixel through the colour model, which costs more than this copy
                byte[] bgr = ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
                for (int i = 0, j = 0; j < bgr.length; i += 4, j += 3) {
                    pixels[i] = bgr[j + 2];
                    pixels[i + 1] = bgr[j + 1];
                    pixels[i + 2] = bgr[j];
                    pixels[i + 3] = (byte) 0xFF;
                }
            } else {
                int[] argb = image.getRGB(0, 0, w, h, null, 0, w);
                for (int i = 0; i < argb.length; i++)
                    argb[i] = argb[i] << 8 | argb[i] >>> 24;
                ByteBuffer.wrap(pixels).asIntBuffer().put(argb);
            }
            rgba.apply(w, h).put(pixels);
        }

        @Override
        public Pair<Integer, Integer> getRealScreenSize(boolean real) {
            return Pair.of(Gdx.graphics.getWidth(), Gdx.graphics.getHeight());
        }

        @Override
        public ArrayList<String> getGamepads() {
            return new ArrayList<>();
        }

        @Override
        public UpnpServiceConfiguration getUpnpPlatformService() {
            // shouldn't be reached
            return null;
        }

        @Override
        public void setMouseConfined(boolean confined) {
            if (!(Gdx.graphics instanceof Lwjgl3Graphics)) {
                return;
            }
            long handle = ((Lwjgl3Graphics) Gdx.graphics).getWindow().getWindowHandle();
            GLFW.glfwSetInputMode(handle, GLFW.GLFW_CURSOR,
                    confined ? GLFW.GLFW_CURSOR_CAPTURED : GLFW.GLFW_CURSOR_NORMAL);
        }

        @Override
        public void setAutoIconify(boolean autoIconify) {
            if (!(Gdx.graphics instanceof Lwjgl3Graphics)) {
                return;
            }
            long handle = ((Lwjgl3Graphics) Gdx.graphics).getWindow().getWindowHandle();
            GLFW.glfwSetWindowAttrib(handle, GLFW.GLFW_AUTO_ICONIFY,
                    autoIconify ? GLFW.GLFW_TRUE : GLFW.GLFW_FALSE);
        }

        @Override
        public synchronized Map<String, String> getSystemFonts() {
            if (systemFonts == null) {
                systemFonts = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
                final char langCheck = Lang.initInstance(FModel.getPreferences().getPref(FPref.UI_LANGUAGE)).canDisplayCheck();
                final String home = System.getProperty("user.home");
                final String windir = System.getenv("WINDIR");
                final String localAppData = System.getenv("LOCALAPPDATA");
                //the font folders of Windows, macOS and Linux, the ones of other systems are absent
                for (String dir : new String[] { windir == null ? null : windir + "/Fonts",
                        localAppData == null ? null : localAppData + "/Microsoft/Windows/Fonts",
                        "/System/Library/Fonts", "/Library/Fonts", home + "/Library/Fonts",
                        "/usr/share/fonts", "/usr/local/share/fonts", home + "/.local/share/fonts", home + "/.fonts" }) {
                    if (dir != null) {
                        addFonts(Paths.get(dir), langCheck);
                    }
                }
            }
            return systemFonts;
        }

        private void addFonts(Path dir, char langCheck) {
            if (!Files.isDirectory(dir)) {
                return;
            }
            try {
                Files.walkFileTree(dir, EnumSet.of(FileVisitOption.FOLLOW_LINKS), Integer.MAX_VALUE, new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                        //a .ttc collection holds several faces, and the map has no room for which one to use
                        final String name = file.toString().toLowerCase();
                        if (name.endsWith(".ttf") || name.endsWith(".otf")) {
                            addFont(file, langCheck);
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException e) {
                        return FileVisitResult.CONTINUE; //an unreadable folder or a link loop, its fonts are not offered
                    }
                });
            } catch (IOException e) {
                System.err.println("Could not list the fonts in " + dir + ": " + e.getMessage());
            }
        }

        private void addFont(Path file, char langCheck) {
            try {
                final Font font = Font.createFont(Font.TRUETYPE_FONT, file.toFile());
                final String family = font.getFamily();
                //the regular face, so a family isn't drawn bold or italic, and only if it can show the language
                final boolean regular = font.getFontName().equals(family) || font.getFontName().equals(family + " Regular");
                if (regular && font.canDisplay(langCheck)) {
                    systemFonts.putIfAbsent(family, file.toString());
                }
            } catch (Exception e) {
                //not a font Java can read, so not offered
            }
        }
    }
}
