package forge.assets;

import java.io.IOException;
import java.io.InputStream;
import java.util.zip.CRC32;

import com.badlogic.gdx.files.FileHandle;

/**
 * Identifies the content of a font file, to tell if cached fonts were made from another one.
 * <p>
 * The content is read instead of trusting the time of the file: unpacking the assets again writes a new time on an
 * unchanged file, and files bundled in the app have no usable time.
 */
final class FontFingerprint {
    private FontFingerprint() {
    }

    /** @return the length and CRC-32 of the file */
    static String of(final FileHandle file) throws IOException {
        final CRC32 crc = new CRC32();
        final byte[] buffer = new byte[8192];
        long length = 0;
        try (InputStream in = file.read()) {
            int count;
            while ((count = in.read(buffer)) != -1) {
                crc.update(buffer, 0, count);
                length += count;
            }
        }
        return length + "-" + Long.toHexString(crc.getValue());
    }
}
