package forge.adventure.world;

import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.utils.Disposable;
import forge.adventure.pointofintrest.PointOfInterest;
import forge.adventure.util.Serializer;
import forge.util.ScreenUtil;

import java.io.IOException;
import java.util.Date;

/**
 * Header information for the save file like a preview image, save name and saved date.
 */
public class WorldSaveHeader implements java.io.Serializable, Disposable {
    /*
     * Keep the serialVersionUID used before snapshotForAsyncSave() was added.
     * Without an explicit value, adding that public method changes Java's
     * computed UID and makes existing Adventure save headers unreadable.
     */
    private static final long serialVersionUID = 7676320057945211217L;
    public static int previewImageWidth = 512; // may cause serialization error when removed..
    public Pixmap preview;
    public String name;
    public Date saveDate;

    // Used only by a detached save snapshot. Never serialized as a field.
    private transient byte[] previewPng;

    /**
     * Must be called on the LibGDX render thread.
     * The returned header can be serialized on a worker thread.
     */
    public WorldSaveHeader snapshotForAsyncSave() throws IOException {
        WorldSaveHeader snapshot = new WorldSaveHeader();
        snapshot.name = name;
        snapshot.saveDate = saveDate == null
                ? null : new Date(saveDate.getTime());

        if (preview != null) {
            snapshot.previewPng =
                    Serializer.EncodePixmap(preview, false);
        } else {
            // Preserve the old behavior: a missing preview is saved as
            // a valid 1x1 transparent Pixmap rather than a zero-length PNG.
            Pixmap blank = new Pixmap(1, 1, Pixmap.Format.RGBA8888);
            try {
                snapshot.previewPng =
                        Serializer.EncodePixmap(blank, false);
            } finally {
                blank.dispose();
            }
        }

        return snapshot;
    }

    private void writeObject(java.io.ObjectOutputStream out) throws IOException {

        out.writeUTF(name);
        if (previewPng != null) {
            Serializer.WritePixmapData(out, previewPng);
        } else {
            if (preview == null)
                preview = new Pixmap(1, 1, Pixmap.Format.RGBA8888);
            Serializer.WritePixmap(out, preview, false);
        }
        out.writeObject(saveDate);
    }

    private void readObject(java.io.ObjectInputStream in) throws IOException, ClassNotFoundException {
        name = in.readUTF();
        if(preview!=null)
            preview.dispose();
        preview = Serializer.ReadPixmap(in);
        saveDate = (Date) in.readObject();

    }

    public void dispose() {
        preview.dispose();
    }

    /**
     * Builds a fixed size preview from the mini map, centred on the player, so it does
     * not depend on what is on screen or on the screen layout.
     *
     * @param xRatio player position from the left of the world, 0 to 1
     * @param yRatio player position from the bottom of the world, 0 to 1
     */
    public void createMapPreview(World world, float xRatio, float yRatio) {
        final Pixmap biomeImage = world.getBiomeImage();
        final int width = 256, height = 256, zoom = 2;
        final int sourceWidth = width / zoom, sourceHeight = height / zoom;
        final int playerX = (int) (xRatio * biomeImage.getWidth());
        final int playerY = (int) ((1 - yRatio) * biomeImage.getHeight());
        // keep the crop inside the map near its edges
        final int x = Math.max(0, Math.min(playerX - sourceWidth / 2, biomeImage.getWidth() - sourceWidth));
        final int y = Math.max(0, Math.min(playerY - sourceHeight / 2, biomeImage.getHeight() - sourceHeight));

        Pixmap pixmap = new Pixmap(width, height, Pixmap.Format.RGBA8888);
        pixmap.setFilter(Pixmap.Filter.NearestNeighbour);
        pixmap.drawPixmap(biomeImage, x, y, sourceWidth, sourceHeight, 0, 0, width, height);
        drawPointsOfInterest(world, pixmap, x, y, zoom);

        // player marker: red square with a white border
        final int markerX = (playerX - x) * zoom, markerY = (playerY - y) * zoom;
        pixmap.setColor(1, 1, 1, 1);
        pixmap.fillRectangle(markerX - 4, markerY - 4, 9, 9);
        pixmap.setColor(1, 0, 0, 1);
        pixmap.fillRectangle(markerX - 2, markerY - 2, 5, 5);

        if (preview != null)
            preview.dispose();
        preview = pixmap;
    }

    private static void drawPointsOfInterest(World world, Pixmap pixmap, int mapX, int mapY, int zoom) {
        Pixmap markers = World.getMapMarkerPixmap();
        for (PointOfInterest poi : world.getActivePointsOfInterest()) {
            TextureAtlas.AtlasRegion marker = world.getMapMarker(poi);
            if (marker == null)
                continue;
            int w = marker.getRegionWidth(), h = marker.getRegionHeight();
            Vector2 position = world.getMiniMapPosition(poi);
            pixmap.drawPixmap(markers, marker.getRegionX(), marker.getRegionY(), w, h,
                    ((int) position.x - w / 2 - mapX) * zoom, ((int) position.y - h / 2 - mapY) * zoom, w * zoom, h * zoom);
        }
        markers.dispose();
    }

    public void createPreview() {
        try {
            if (preview != null)
                preview.dispose();
            preview = ScreenUtil.getInstance().getThumbnailPreview();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}