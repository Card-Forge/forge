package forge.adventure.util;

import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.TextureData;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.math.GridPoint2;
import com.badlogic.gdx.utils.Array;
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
        int x = 0, y = 0, shelf = 0, signature = 1;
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
            signature = 31 * signature + Long.hashCode(rect);
            x += w;
            shelf = Math.max(shelf, h);
        }
        int height = y + shelf;
        if (height > MAX_SIZE)
            return null;

        String key = "padded:" + name + ":" + slots.size + ":" + signature;
        Texture padded = cache.get(key);
        if (padded == null) {
            padded = copy(source, slots, width, height);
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

    private static Texture copy(Texture source, LongMap<GridPoint2> slots, int width, int height) {
        TextureData data = source.getTextureData();
        if (!data.isPrepared())
            data.prepare();
        Pixmap from = data.consumePixmap();
        Pixmap to = new Pixmap(width, height, Pixmap.Format.RGBA8888);
        to.setBlending(Pixmap.Blending.None);
        for (LongMap.Entry<GridPoint2> slot : slots) {
            long rect = slot.key;
            copyExtruded(from, to, (int) (rect >>> 32 & 0xffff), (int) (rect >>> 48), width(rect), height(rect),
                    slot.value.x, slot.value.y);
        }
        if (data.disposePixmap())
            from.dispose();

        Texture padded = new Texture(to);
        to.dispose();
        padded.setFilter(source.getMinFilter() == Texture.TextureFilter.Linear ? Texture.TextureFilter.Linear : Texture.TextureFilter.Nearest,
                source.getMagFilter());

        return padded;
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
}
