package forge.assets;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Pixmap.Format;
import com.badlogic.gdx.graphics.TextureData;
import com.badlogic.gdx.utils.GdxRuntimeException;

/**
 * TextureData for selected card images (iOS downloaded images and Android card art), supplied to the AssetManager via
 * {@link com.badlogic.gdx.assets.loaders.TextureLoader.TextureParameter#textureData}. The stock
 * TextureLoader honours a preset textureData and ignores the resolved FileHandle, so the AssetManager
 * owns the whole lifecycle (load/get/unload/dispose/context-loss reload) while the actual decode stays
 * a plain java.io byte read — iOS can't reliably load a libGDX FileHandle from Documents, but reading
 * bytes directly is proven. Downscales to at most {@link #MAX_CARD_TEX_DIM}px on the longest side since
 * the battlefield draws thumbnails. Re-preparable (mirrors FileTextureData) so getpixelColor's
 * prepare/consumePixmap border sampling and GL context-loss reload both re-decode from disk.
 */
final class CardTextureData implements TextureData {
    private static final int MAX_CARD_TEX_DIM = 512;
    private static final int SHARPEN_AMOUNT_PERCENT = 35;
    private static final int SHARPEN_NOISE_THRESHOLD = 2;

    private final String path;
    private final boolean useRgb565;
    private final boolean preserveOriginalQuality;
    private final boolean sharpenDownscaled;
    private int cachedBorderSampleColor;
    private boolean hasCachedBorderSampleColor;
    private int width, height;
    private Format format = Format.RGBA8888; // real format set in prepare(); safe default pre-prepare
    private Pixmap pixmap;
    private boolean prepared;

    CardTextureData(String path) {
        this(path, false, false, false);
    }

    CardTextureData(String path, boolean useRgb565) {
        this(path, useRgb565, false, false);
    }

    CardTextureData(String path, boolean useRgb565, boolean preserveOriginalQuality) {
        this(path, useRgb565, preserveOriginalQuality, false);
    }

    CardTextureData(String path, boolean useRgb565, boolean preserveOriginalQuality, boolean sharpenDownscaled) {
        this.path = path;
        this.useRgb565 = useRgb565;
        this.preserveOriginalQuality = preserveOriginalQuality;
        this.sharpenDownscaled = sharpenDownscaled;
    }

    String getPath() {
        return path;
    }

    @Override
    public TextureDataType getType() {
        return TextureDataType.Pixmap;
    }

    @Override
    public boolean isPrepared() {
        return prepared;
    }

    @Override
    public void prepare() {
        if (prepared)
            throw new GdxRuntimeException("Already prepared");
        Pixmap p = downscale(GreyscaleTextureLoader.toRgb(decodeFromDisk(path), path),
                useRgb565, preserveOriginalQuality, sharpenDownscaled);
        pixmap = p;
        width = p.getWidth();
        height = p.getHeight();
        format = p.getFormat();
        cacheBorderSampleColor(p);
        prepared = true;
    }

    /**
     * Returns whether prepare() has already captured the border-color pixel from the
     * final texture pixmap. ImageCache uses this after upload instead of decoding and
     * processing the same source image a second time.
     */
    boolean hasCachedBorderSampleColor() {
        return hasCachedBorderSampleColor;
    }

    int getCachedBorderSampleColor() {
        return cachedBorderSampleColor;
    }

    private void cacheBorderSampleColor(Pixmap source) {
        int sampleX = 1;
        int sampleY = 1;
        // Keep this coordinate calculation in sync with ImageCache.croppedBorderImage().
        if (path.contains(".fullborder.") || path.contains("tokens")) {
            int regionWidth = Math.round(source.getWidth() * 0.96f);
            int regionHeight = Math.round(source.getHeight() * 0.96f);
            int regionX = Math.round((source.getWidth() - regionWidth) / 2f);
            int regionY = Math.round((source.getHeight() - regionHeight) / 2f) - 2;
            sampleX += regionX;
            sampleY += regionY;
        }
        cachedBorderSampleColor = source.getPixel(sampleX, sampleY);
        hasCachedBorderSampleColor = true;
    }

    @Override
    public Pixmap consumePixmap() {
        if (!prepared)
            throw new GdxRuntimeException("Call prepare() before consumePixmap()");
        // mirror FileTextureData: hand off the pixmap and un-prepare so the data can be re-prepared
        // (getpixelColor border sampling, GL context-loss reload)
        prepared = false;
        Pixmap p = pixmap;
        pixmap = null;
        return p;
    }

    @Override
    public boolean disposePixmap() {
        return true; // the CPU pixmap is freed right after GPU upload; nothing retained
    }

    @Override
    public int getWidth() {
        return width;
    }

    @Override
    public int getHeight() {
        return height;
    }

    @Override
    public Format getFormat() {
        return format;
    }

    @Override
    public boolean useMipMaps() {
        return false;
    }

    @Override
    public boolean isManaged() {
        return true; // enables libGDX's own context-loss reload via prepare()
    }

    @Override
    public void consumeCustomData(int target) {
        throw new GdxRuntimeException("CardTextureData does not upload custom data");
    }

    // Proven iOS read: java.io bytes, not a libGDX FileHandle.
    private static Pixmap decodeFromDisk(String path) {
        File f = new File(path);
        byte[] bytes = new byte[(int) f.length()];
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(f);
            int off = 0, n;
            while (off < bytes.length && (n = fis.read(bytes, off, bytes.length - off)) > 0)
                off += n;
        } catch (IOException e) {
            throw new GdxRuntimeException("Failed reading card image: " + path, e);
        } finally {
            if (fis != null) {
                try { fis.close(); } catch (IOException ignored) {}
            }
        }
        return new Pixmap(bytes, 0, bytes.length);
    }

    // Cap the longest side at MAX_CARD_TEX_DIM. Android JPEG card art is also converted to RGB565
    // when it is already within the size limit; PNG/alpha-capable art keeps its original alpha.
    // Original-quality mode bypasses both transformations.
    // Any failure falls back to the decoded source so a format conversion cannot prevent card display.
    private static Pixmap downscale(Pixmap src, boolean useRgb565, boolean preserveOriginalQuality,
                                    boolean sharpenDownscaled) {
        if (preserveOriginalQuality)
            return src;
        Pixmap dst = null;
        try {
            int w = src.getWidth();
            int h = src.getHeight();
            int maxSide = Math.max(w, h);
            boolean wasDownscaled = maxSide > MAX_CARD_TEX_DIM;
            if (maxSide <= MAX_CARD_TEX_DIM && !useRgb565)
                return src;
            float s = wasDownscaled ? (float) MAX_CARD_TEX_DIM / (float) maxSide : 1f;
            int nw = Math.max(1, Math.round(w * s));
            int nh = Math.max(1, Math.round(h * s));
            Pixmap.Format targetFormat = useRgb565 ? Pixmap.Format.RGB565 : Pixmap.Format.RGBA8888;
            dst = new Pixmap(nw, nh, targetFormat);
            dst.setFilter(Pixmap.Filter.BiLinear);
            dst.drawPixmap(src, 0, 0, w, h, 0, 0, nw, nh);

            // Restore a little edge contrast lost during the 512px bilinear reduction.
            // This is deliberately done on the final-format pixmap: no second full-size
            // pixmap is allocated, so RGB565 keeps its memory advantage. The row buffers
            // below use at most 3 * 512 * 4 bytes (about 6 KB).
            if (wasDownscaled && sharpenDownscaled) {
                try {
                    sharpenInPlace(dst);
                } catch (Exception ignored) {
                    // Sharpening is cosmetic. Keep the successfully downscaled pixmap
                    // rather than falling back to the original full-resolution image.
                }
            }

            src.dispose();
            return dst;
        } catch (Exception e) {
            if (dst != null) {
                dst.dispose();
            }
            return src;
        }
    }

    /**
     * Applies a mild 3x3 unsharp mask in place. It operates directly on the Pixmap's
     * pixel buffer and keeps only three scanlines in temporary Java memory. The output
     * format is the final upload format (RGBA8888 or RGB565), so no extra full image
     * allocation or persistent texture memory is introduced.
     */
    private static void sharpenInPlace(Pixmap pixmap) {
        final int width = pixmap.getWidth();
        final int height = pixmap.getHeight();
        if (width < 3 || height < 3) {
            return;
        }

        final Format format = pixmap.getFormat();
        final boolean rgb565 = format == Format.RGB565;
        if (!rgb565 && format != Format.RGBA8888) {
            return;
        }

        // Pixmap's RGB565 data is native-endian; RGBA8888 is stored as R, G, B, A bytes.
        final ByteBuffer pixels = pixmap.getPixels();
        pixels.order(ByteOrder.nativeOrder());

        int[] previous = new int[width];
        int[] current = new int[width];
        int[] next = new int[width];
        readRow(pixels, width, 0, rgb565, previous);
        readRow(pixels, width, 0, rgb565, current);
        readRow(pixels, width, 1, rgb565, next);

        for (int y = 0; y < height; y++) {
            if (y > 0 && y < height - 1) {
                sharpenRow(pixels, width, y, rgb565, previous, current, next);
            }

            if (y + 1 < height) {
                int[] swap = previous;
                previous = current;
                current = next;
                next = swap;
                readRow(pixels, width, Math.min(y + 2, height - 1), rgb565, next);
            }
        }
    }

    /** Reads one scanline as packed 8-bit RGBA values (RGB565 is expanded for processing). */
    private static void readRow(ByteBuffer pixels, int width, int y, boolean rgb565, int[] row) {
        final int bytesPerPixel = rgb565 ? 2 : 4;
        final int rowOffset = y * width * bytesPerPixel;
        for (int x = 0; x < width; x++) {
            final int offset = rowOffset + x * bytesPerPixel;
            if (rgb565) {
                int packed = pixels.getShort(offset) & 0xffff;
                int r5 = (packed >>> 11) & 0x1f;
                int g6 = (packed >>> 5) & 0x3f;
                int b5 = packed & 0x1f;
                int r = (r5 << 3) | (r5 >>> 2);
                int g = (g6 << 2) | (g6 >>> 4);
                int b = (b5 << 3) | (b5 >>> 2);
                row[x] = (r << 24) | (g << 16) | (b << 8) | 0xff;
            } else {
                int r = pixels.get(offset) & 0xff;
                int g = pixels.get(offset + 1) & 0xff;
                int b = pixels.get(offset + 2) & 0xff;
                int a = pixels.get(offset + 3) & 0xff;
                row[x] = (r << 24) | (g << 16) | (b << 8) | a;
            }
        }
    }

    private static void sharpenRow(ByteBuffer pixels, int width, int y, boolean rgb565,
                                   int[] previous, int[] current, int[] next) {
        final int bytesPerPixel = rgb565 ? 2 : 4;
        final int rowOffset = y * width * bytesPerPixel;

        for (int x = 1; x < width - 1; x++) {
            final int center = current[x];
            // Leave transparent/partially transparent pixels untouched. Transparent
            // neighbours are replaced with the center color to avoid bright/dark halos.
            if (!rgb565 && (center & 0xff) < 250) {
                continue;
            }

            final int p00 = opaqueOrCenter(previous[x - 1], center, rgb565);
            final int p01 = opaqueOrCenter(previous[x], center, rgb565);
            final int p02 = opaqueOrCenter(previous[x + 1], center, rgb565);
            final int p10 = opaqueOrCenter(current[x - 1], center, rgb565);
            final int p11 = center;
            final int p12 = opaqueOrCenter(current[x + 1], center, rgb565);
            final int p20 = opaqueOrCenter(next[x - 1], center, rgb565);
            final int p21 = opaqueOrCenter(next[x], center, rgb565);
            final int p22 = opaqueOrCenter(next[x + 1], center, rgb565);

            // Gaussian 3x3 weights: 1 2 1 / 2 4 2 / 1 2 1 (sum = 16).
            final int redSum = (p00 >>> 24) + 2 * (p01 >>> 24) + (p02 >>> 24)
                    + 2 * (p10 >>> 24) + 4 * (p11 >>> 24) + 2 * (p12 >>> 24)
                    + (p20 >>> 24) + 2 * (p21 >>> 24) + (p22 >>> 24);
            final int greenSum = ((p00 >>> 16) & 0xff) + 2 * ((p01 >>> 16) & 0xff)
                    + ((p02 >>> 16) & 0xff) + 2 * ((p10 >>> 16) & 0xff)
                    + 4 * ((p11 >>> 16) & 0xff) + 2 * ((p12 >>> 16) & 0xff)
                    + ((p20 >>> 16) & 0xff) + 2 * ((p21 >>> 16) & 0xff)
                    + ((p22 >>> 16) & 0xff);
            final int blueSum = ((p00 >>> 8) & 0xff) + 2 * ((p01 >>> 8) & 0xff)
                    + ((p02 >>> 8) & 0xff) + 2 * ((p10 >>> 8) & 0xff)
                    + 4 * ((p11 >>> 8) & 0xff) + 2 * ((p12 >>> 8) & 0xff)
                    + ((p20 >>> 8) & 0xff) + 2 * ((p21 >>> 8) & 0xff)
                    + ((p22 >>> 8) & 0xff);

            int r = sharpenChannel((center >>> 24) & 0xff, (redSum + 8) >>> 4);
            int g = sharpenChannel((center >>> 16) & 0xff, (greenSum + 8) >>> 4);
            int b = sharpenChannel((center >>> 8) & 0xff, (blueSum + 8) >>> 4);
            int offset = rowOffset + x * bytesPerPixel;

            if (rgb565) {
                int r5 = (r * 31 + 127) / 255;
                int g6 = (g * 63 + 127) / 255;
                int b5 = (b * 31 + 127) / 255;
                pixels.putShort(offset, (short) ((r5 << 11) | (g6 << 5) | b5));
            } else {
                pixels.put(offset, (byte) r);
                pixels.put(offset + 1, (byte) g);
                pixels.put(offset + 2, (byte) b);
                // Preserve the original alpha byte.
            }
        }
    }

    private static int opaqueOrCenter(int sample, int center, boolean rgb565) {
        return rgb565 || (sample & 0xff) >= 250 ? sample : center;
    }

    private static int sharpenChannel(int center, int blurred) {
        int difference = center - blurred;
        if (Math.abs(difference) < SHARPEN_NOISE_THRESHOLD) {
            return center;
        }
        int adjustment = difference >= 0
                ? (difference * SHARPEN_AMOUNT_PERCENT + 50) / 100
                : -((-difference * SHARPEN_AMOUNT_PERCENT + 50) / 100);
        return Math.max(0, Math.min(255, center + adjustment));
    }
}
