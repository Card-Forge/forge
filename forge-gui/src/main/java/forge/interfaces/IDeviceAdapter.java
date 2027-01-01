package forge.interfaces;

import org.apache.commons.lang3.tuple.Pair;
import org.jupnp.UpnpServiceConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Consumer;

public interface IDeviceAdapter {
    boolean isConnectedToInternet();
    boolean isConnectedToWifi();
    boolean isTablet();
    String getDownloadsDir();
    String getVersionString();
    String getLatestChanges(String commitsAtom, Date buildDateOriginal, Date maxDate);
    String getReleaseTag(String releaseAtom);
    boolean openFile(String filename);
    void setLandscapeMode(boolean landscapeMode);
    void preventSystemSleep(boolean preventSleep);
    void restart();
    void exit();
    void closeSplashScreen();
    void convertToJPEG(InputStream input, OutputStream output) throws IOException;
    void convertToPNG(InputStream input, OutputStream output) throws IOException;
    Pair<Integer, Integer> getRealScreenSize(boolean real);
    ArrayList<String> getGamepads();
    UpnpServiceConfiguration getUpnpPlatformService();

    // true when files this install did not create can only be reached through pickFile
    default boolean useSystemFilePicker() {
        return false;
    }

    // passes a private copy of the chosen file to onPicked on the game thread, not called on cancel
    default void pickFile(String copyName, Consumer<File> onPicked) {
    }

    // where to save a downloaded app update
    default String getUpdateDownloadDir() {
        return getDownloadsDir();
    }

    /**
     * Decodes a WebP image, which libGDX cannot read, into the buffer {@code rgba} returns for its width and
     * height: four bytes per pixel in R, G, B, A order, rows from the top.
     */
    void decodeWebp(File file, BiFunction<Integer, Integer, ByteBuffer> rgba) throws IOException;

    /** Confine the mouse cursor to the window (desktop LibGDX only). Default no-op. */
    default void setMouseConfined(boolean confined) {
    }

    // whether a fullscreen window minimizes when it loses focus (desktop only)
    default void setAutoIconify(boolean autoIconify) {
    }

    /** The font families installed on the device, each with its font file. Empty where none can be offered. */
    default Map<String, String> getSystemFonts() {
        return Collections.emptyMap();
    }

    Set<String> LWJGL_SUPPORTED_AUDIO_TYPES = Set.of(".wav", ".mp3", ".ogg");
    default boolean isSupportedAudioFormat(File file) {
        String path = file.getPath().toLowerCase();
        return LWJGL_SUPPORTED_AUDIO_TYPES.stream().anyMatch(path::endsWith);
    }
}
