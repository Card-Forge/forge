package forge.adventure.world;

import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.Sprite;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.ObjectMap;
import forge.adventure.data.BiomeSpriteData;
import forge.adventure.util.Config;
import forge.adventure.util.TexturePadding;

/**
 * class to load and buffer map sprites
 */
public class BiomeSprites implements Disposable {
    private final ObjectMap<String, Array<Sprite>> spriteBuffer = new ObjectMap<>();
    public String textureAtlas;
    public BiomeSpriteData[] sprites;

    private TextureAtlas paddedAtlas;

    /** The sprite sheet is packed without gaps, so draw from a padded copy, see {@link TexturePadding}. */
    private TextureAtlas atlas() {
        if (paddedAtlas == null) {
            TextureAtlas source = Config.instance().getAtlas(textureAtlas);
            // copies, as the atlas itself is shared and cached by the asset manager
            paddedAtlas = new TextureAtlas();
            Array<TextureRegion> regions = new Array<>();
            for (TextureAtlas.AtlasRegion region : source.getRegions()) {
                TextureAtlas.AtlasRegion copy = new TextureAtlas.AtlasRegion(region);
                paddedAtlas.getRegions().add(copy);
                regions.add(copy);
            }
            // a single page is all the map sprites use, anything else is left as it is
            if (source.getTextures().size == 1) {
                Texture padded = TexturePadding.pad(regions);
                if (padded != null)
                    paddedAtlas.getTextures().add(padded);
            }
        }
        return paddedAtlas;
    }

    public Sprite getSprite(String name, int seed) {
        if (!spriteBuffer.containsKey(name)) {
            spriteBuffer.put(name, new Array<>());
        }
        Array<Sprite> sprites = spriteBuffer.get(name);
        if (sprites.isEmpty()) {
            sprites.addAll(atlas().createSprites(name));
        }
        int index = seed % sprites.size;
        if (index >= sprites.size || index < 0) {
            System.err.println("Invalid index: " + index + " [" + name + "]");
            return null;
        }
        return sprites.get(index);
    }

    @Override
    public void dispose() {
        // only the padded copy belongs to this atlas, the source stays with the asset manager
        if (paddedAtlas != null)
            paddedAtlas.dispose();
        paddedAtlas = null;
        spriteBuffer.clear();
    }

    public BiomeSpriteData getSpriteData(String name) {
        for (BiomeSpriteData data : sprites) {
            if (data.name.equals(name))
                return data;
        }
        return null;
    }
}
