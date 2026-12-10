package forge.adventure.util;

import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.TextureData;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.ObjectIntMap;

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
        if (regions.isEmpty())
            return null;
        Texture source = regions.first().getTexture();
        // wide enough for a grid sheet to keep its column count
        int cell = regions.first().getRegionWidth();
        int width = Math.min(MAX_SIZE, Math.max(source.getWidth() / cell * (cell + 2 * PAD), cell + 2 * PAD));

        // shelf layout, regions covering the same pixels share one slot
        ObjectIntMap<String> slots = new ObjectIntMap<>();
        String[] keys = new String[regions.size];
        int[] left = new int[regions.size];
        int[] top = new int[regions.size];
        int x = 0, y = 0, shelf = 0;
        for (int i = 0; i < regions.size; i++) {
            TextureRegion r = regions.get(i);
            keys[i] = r.getRegionX() + "," + r.getRegionY() + "," + r.getRegionWidth() + "," + r.getRegionHeight();
            int slot = slots.get(keys[i], -1);
            if (slot >= 0) {
                left[i] = left[slot];
                top[i] = top[slot];
                continue;
            }
            slots.put(keys[i], i);
            int w = r.getRegionWidth() + 2 * PAD;
            int h = r.getRegionHeight() + 2 * PAD;
            if (w > width)
                return null;
            if (x + w > width) {
                x = 0;
                y += shelf;
                shelf = 0;
            }
            left[i] = x + PAD;
            top[i] = y + PAD;
            x += w;
            shelf = Math.max(shelf, h);
        }
        int height = y + shelf;
        if (height > MAX_SIZE)
            return null;

        TextureData data = source.getTextureData();
        if (!data.isPrepared())
            data.prepare();
        Pixmap from = data.consumePixmap();
        Pixmap to = new Pixmap(width, height, Pixmap.Format.RGBA8888);
        to.setBlending(Pixmap.Blending.None);
        for (int i = 0; i < regions.size; i++) {
            TextureRegion r = regions.get(i);
            copyExtruded(from, to, r.getRegionX(), r.getRegionY(), r.getRegionWidth(), r.getRegionHeight(), left[i], top[i]);
        }
        if (data.disposePixmap())
            from.dispose();

        Texture padded = new Texture(to);
        to.dispose();
        padded.setFilter(source.getMinFilter() == Texture.TextureFilter.Linear ? Texture.TextureFilter.Linear : Texture.TextureFilter.Nearest,
                source.getMagFilter());

        for (int i = 0; i < regions.size; i++) {
            TextureRegion r = regions.get(i);
            int w = r.getRegionWidth();
            int h = r.getRegionHeight();
            r.setTexture(padded);
            r.setRegion(left[i], top[i], w, h);
        }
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
