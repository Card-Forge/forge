package forge.adventure.stage;

import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.TextureData;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.Sprite;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.utils.Array;
import forge.adventure.data.BiomeSpriteData;
import forge.adventure.pointofintrest.PointOfInterest;
import forge.adventure.pointofintrest.PointOfInterestChanges;
import forge.adventure.scene.MapViewScene;
import forge.adventure.util.Config;
import forge.adventure.world.WorldSave;
import org.apache.commons.lang3.tuple.Pair;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Sprite actor that will render trees and rocks on the over world
 */
public class MapSprite extends Actor {

    static public int BackgroundLayer = -1;
    static public int SpriteLayer = 0;
    static private Sprite spriteStar = null;
    static private Sprite spriteMagnifier = null;
    static private Sprite spriteCleared = null;
    static private final Map<TextureRegion, Integer> leftEdges = new HashMap<>();
    TextureRegion texture;
    boolean isCaveDungeon, isOldorVisited, isBookmarked;
    // Looked up on every draw: leaving a floor, a quest reset or a new game can change or replace the changes object
    private String poiId;
    public MapSprite(Vector2 pos, TextureRegion sprite, PointOfInterest point) {
        // Lazy-initialize shared indicators exactly once
        if (spriteStar == null) {
            spriteStar = Config.instance().getItemSprite("Star");
        }
        if (spriteMagnifier == null) {
            spriteMagnifier = Config.instance().getItemSprite("Magnifier");
        }
        if (spriteCleared == null) {
            spriteCleared = Config.instance().getItemSprite("Cleared");
        }

        if (point != null) {
            poiId = point.getID();
            PointOfInterestChanges changes = WorldSave.getCurrentSave().getPointOfInterestChanges(poiId);
            setBookmarked(changes.isBookmarked(), point);
            isCaveDungeon = point.getData().isDungeon();
            if (point.getData().map != null && point.getID() != null) {
                isOldorVisited = changes.hasDeletedObjects();
            }
        } else {
            isBookmarked = false;
            isCaveDungeon = false;
            isOldorVisited = false;
        }
        texture = sprite;
        setPosition(pos.x, pos.y);
        setHeight(texture.getRegionHeight());
        setWidth(texture.getRegionWidth());
    }

    /** Transparent columns at the left of a region; mage towers have nine, most buildings none. */
    private static int leftEdge(TextureRegion region) {
        return leftEdges.computeIfAbsent(region, r -> {
            TextureData data = r.getTexture().getTextureData();
            if (!data.isPrepared())
                data.prepare();
            Pixmap pixmap = data.consumePixmap();
            int edge = 0;
            columns:
            for (; edge < r.getRegionWidth(); edge++) {
                for (int y = 0; y < r.getRegionHeight(); y++) {
                    if ((pixmap.getPixel(r.getRegionX() + edge, r.getRegionY() + y) & 0xff) != 0)
                        break columns;
                }
            }
            if (data.disposePixmap())
                pixmap.dispose();
            return edge;
        });
    }

    public void checkOut() {
        isOldorVisited = true;
    }

    public void setBookmarked(boolean val, PointOfInterest poi) {
        isBookmarked = val;
        if (poi != null) {
            if (isBookmarked)
                MapViewScene.instance().addBookmark(poi);
            else
                MapViewScene.instance().removeBookmark(poi);
        }
    }

    public static Array<Actor> getMapSprites(int chunkX, int chunkY, int layer) {
        Array<Actor> actorGroup = new Array<>();
        List<Pair<Vector2, Integer>> objects = WorldSave.getCurrentSave().getWorld().GetMapObjects(chunkX, chunkY);
        if (layer == SpriteLayer) {
            List<PointOfInterest> pointsOfInterest = WorldSave.getCurrentSave().getWorld().getPointsOfInterest(chunkX, chunkY);
            for (PointOfInterest poi : pointsOfInterest) {
                Actor sprite = new PointOfInterestMapSprite(poi);
                actorGroup.add(sprite);
            }
        }
        for (Pair<Vector2, Integer> entry : objects) {
            BiomeSpriteData data = WorldSave.getCurrentSave().getWorld().getObject(entry.getValue());
            if (data.layer != layer)
                continue;
            Sprite biomeSprite = WorldSave.getCurrentSave().getWorld().getData().GetBiomeSprites().getSprite(data.name, (int) entry.getKey().x + (int) entry.getKey().y * 11483);
            if (biomeSprite != null) { //null means invalid and will cause blackscreen, investigate why this would happen...
                Actor sprite = new MapSprite(entry.getKey(), biomeSprite, null);
                actorGroup.add(sprite);
            }
        }
        return actorGroup;
    }

    @Override
    public void draw(Batch batch, float parentAlpha) {
        if (texture == null)
            return;
        batch.draw(texture, getX(), getY());

        if (poiId != null && spriteCleared != null && WorldSave.getCurrentSave().getPointOfInterestChanges(poiId).isCleared()) {
            spriteCleared.setPosition(getX() + leftEdge(texture) - 7, getY() + 2);
            spriteCleared.draw(batch, parentAlpha);
        } else if (isCaveDungeon && !isOldorVisited && spriteMagnifier != null) {
            spriteMagnifier.setScale(0.7f, 0.7f);
            spriteMagnifier.setPosition(getX() - 7, getY() + 2);
            spriteMagnifier.draw(batch, parentAlpha);
        }
        if (isBookmarked && spriteStar != null) {
            spriteStar.setScale(0.7f, 0.7f);
            spriteStar.setPosition(getRight() - 8, getY() + getHeight() / 1.5f);
            spriteStar.draw(batch, parentAlpha);
        }
    }

}
