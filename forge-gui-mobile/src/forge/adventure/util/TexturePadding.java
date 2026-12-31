package forge.adventure.util;

import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.TextureData;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.math.GridPoint2;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.GdxRuntimeException;
import com.badlogic.gdx.utils.LongMap;
import com.badlogic.gdx.utils.ObjectMap;

import java.util.Arrays;

/**
 * Copies tightly packed regions of a texture into a new texture, surrounding each one with a copy of its own
 * edge pixels. Without that border, a camera or sprite at a fractional position can sample the neighbouring
 * region, which shows up as thin lines (more often on mobile GPUs with low texture coordinate precision).
 */
public final class TexturePadding {
    private static final int PAD = 1;
    private static final int MAX_SIZE = 4096;

    private TexturePadding() {
    }

    /**
     * Moves the given regions, which must all share one texture, onto a new padded copy of it.
     *
     * @return the new texture, owned by the caller, or null if the regions were left unchanged
     */
    public static Texture pad(Array<TextureRegion> regions) {
        return pad(regions, new ObjectMap<>(), "");
    }

    /**
     * Like {@link #pad(Array)}, but reuses the copy made by an earlier call for the same part of the same image.
     *
     * @param cache owns the padded textures and is responsible for disposing them
     * @param name  identifies the source image across loads, such as its file path
     */
    public static Texture pad(Array<TextureRegion> regions, ObjectMap<String, Texture> cache, String name) {
        if (regions.isEmpty())
            return null;
        Texture source = regions.first().getTexture();

        // remembered up front: an animated tile hands out the same region object as its current frame
        long[] original = new long[regions.size];
        for (int i = 0; i < regions.size; i++)
            original[i] = rect(regions.get(i));
        // the layout must not depend on the order of the regions, which differs between maps
        long[] rects = original.clone();
        Arrays.sort(rects);

        // wide enough for a grid sheet to keep its column count
        int cell = width(rects[0]);
        int width = Math.min(MAX_SIZE, Math.max(source.getWidth() / cell * (cell + 2 * PAD), cell + 2 * PAD));

        // shelf layout, regions covering the same pixels share one slot
        LongMap<GridPoint2> slots = new LongMap<>();
        int x = 0, y = 0, shelf = 0;
        // lists every region in layout order, so that different layouts of one image never share a cache entry
        StringBuilder layout = new StringBuilder();
        for (long rect : rects) {
            if (slots.containsKey(rect))
                continue;
            int w = width(rect) + 2 * PAD;
            int h = height(rect) + 2 * PAD;
            if (w > width)
                return null;
            if (x + w > width) {
                x = 0;
                y += shelf;
                shelf = 0;
            }
            slots.put(rect, new GridPoint2(x + PAD, y + PAD));
            layout.append(':').append(Long.toString(rect, Character.MAX_RADIX));
            x += w;
            shelf = Math.max(shelf, h);
        }
        int height = y + shelf;
        if (height > MAX_SIZE)
            return null;

        String key = "padded:" + name + layout;
        Texture padded = cache.get(key);
        if (padded == null) {
            padded = new Texture(new PaddedTextureData(source.getTextureData(), slots, width, height));
            padded.setFilter(source.getMinFilter() == Texture.TextureFilter.Linear ? Texture.TextureFilter.Linear : Texture.TextureFilter.Nearest,
                    source.getMagFilter());
            cache.put(key, padded);
        }

        for (int i = 0; i < regions.size; i++) {
            TextureRegion r = regions.get(i);
            GridPoint2 slot = slots.get(original[i]);
            r.setTexture(padded);
            r.setRegion(slot.x, slot.y, width(original[i]), height(original[i]));
        }
        return padded;
    }

    /** Packs a region's bounds into one value, ordered top to bottom and then left to right. */
    private static long rect(TextureRegion r) {
        return (long) r.getRegionY() << 48 | (long) r.getRegionX() << 32 | (long) r.getRegionHeight() << 16 | r.getRegionWidth();
    }

    private static int width(long rect) {
        return (int) (rect & 0xffff);
    }

    private static int height(long rect) {
        return (int) (rect >>> 16 & 0xffff);
    }

    private static void copyExtruded(Pixmap from, Pixmap to, int sx, int sy, int w, int h, int dx, int dy) {
        to.drawPixmap(from, dx, dy, sx, sy, w, h);
        // edges
        to.drawPixmap(from, dx, dy - PAD, sx, sy, w, PAD);
        to.drawPixmap(from, dx, dy + h, sx, sy + h - PAD, w, PAD);
        to.drawPixmap(from, dx - PAD, dy, sx, sy, PAD, h);
        to.drawPixmap(from, dx + w, dy, sx + w - PAD, sy, PAD, h);
        // corners
        to.drawPixmap(from, dx - PAD, dy - PAD, sx, sy, PAD, PAD);
        to.drawPixmap(from, dx + w, dy - PAD, sx + w - PAD, sy, PAD, PAD);
        to.drawPixmap(from, dx - PAD, dy + h, sx, sy + h - PAD, PAD, PAD);
        to.drawPixmap(from, dx + w, dy + h, sx + w - PAD, sy + h - PAD, PAD, PAD);
    }

    /**
     * Builds the padded image from the source file whenever it is uploaded. Being managed, libGDX uploads it again
     * after a lost GL context, and no copy of the pixels has to be kept in memory for that.
     */
    private static final class PaddedTextureData implements TextureData {
        private final TextureData source;
        private final LongMap<GridPoint2> slots;
        private final int width;
        private final int height;
        private Pixmap pixmap;

        PaddedTextureData(TextureData source, LongMap<GridPoint2> slots, int width, int height) {
            this.source = source;
            this.slots = slots;
            this.width = width;
            this.height = height;
        }

        @Override
        public void prepare() {
            if (pixmap != null)
                throw new GdxRuntimeException("Already prepared");
            if (!source.isPrepared())
                source.prepare();
            Pixmap from = source.consumePixmap();
            pixmap = new Pixmap(width, height, Pixmap.Format.RGBA8888);
            pixmap.setBlending(Pixmap.Blending.None);
            for (LongMap.Entry<GridPoint2> slot : slots) {
                long rect = slot.key;
                copyExtruded(from, pixmap, (int) (rect >>> 32 & 0xffff), (int) (rect >>> 48), width(rect), height(rect),
                        slot.value.x, slot.value.y);
            }
            if (source.disposePixmap())
                from.dispose();
        }

        @Override
        public boolean isPrepared() {
            return pixmap != null;
        }

        @Override
        public Pixmap consumePixmap() {
            if (pixmap == null)
                throw new GdxRuntimeException("Call prepare() first");
            Pixmap result = pixmap;
            pixmap = null;
            return result;
        }

        @Override
        public boolean disposePixmap() {
            return true;
        }

        @Override
        public boolean isManaged() {
            return true;
        }

        @Override
        public TextureDataType getType() {
            return TextureDataType.Pixmap;
        }

        @Override
        public void consumeCustomData(int target) {
            throw new GdxRuntimeException("This TextureData uses a Pixmap");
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
        public Pixmap.Format getFormat() {
            return Pixmap.Format.RGBA8888;
        }

        @Override
        public boolean useMipMaps() {
            return false;
        }
    }
}
