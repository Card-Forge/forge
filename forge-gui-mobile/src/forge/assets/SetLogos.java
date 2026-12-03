package forge.assets;

import java.util.HashMap;
import java.util.Map;

import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.badlogic.gdx.graphics.g2d.TextureRegion;

import forge.Forge;
import forge.card.CardEdition;
import forge.model.FModel;

/**
 * The single colour set logos of setlogo.atlas. A region is named by the lower case code of its set, as Forge
 * knows it; a few are only found by the Scryfall or the second code of the set, which several sets share (all the
 * Mythic Editions use "med").
 */
public final class SetLogos {
    private static final Map<String, TextureRegion> CACHE = new HashMap<>();
    private static final TextureRegion NONE = new TextureRegion();
    /** Region used for a set the atlas has no logo for. */
    private static final String FALLBACK = "dpa";

    private SetLogos() {
    }

    /** @return the logo of the set or else the fallback one; null only without an atlas: draw something else then */
    public static TextureRegion get(final String setCode) {
        if (setCode == null || setCode.isEmpty())
            return null;
        final TextureRegion cached = CACHE.get(setCode);
        if (cached != null)
            return cached == NONE ? null : cached;
        final TextureAtlas atlas = Forge.getAssets().getSetLogoAtlas();
        if (atlas == null)
            return null; // not cached: the atlas may be there later
        TextureRegion region = find(atlas, setCode.toLowerCase());
        if (region == null) {
            final CardEdition edition = FModel.getMagicDb().getEditions().get(setCode);
            if (edition != null) {
                region = find(atlas, edition.getScryfallCode());
                if (region == null && edition.getCode2() != null)
                    region = find(atlas, edition.getCode2().toLowerCase());
            }
        }
        if (region == null) {
            region = find(atlas, FALLBACK); // a set without a logo of its own gets the one of Duels of the Planeswalkers
        }
        CACHE.put(setCode, region == null ? NONE : region);
        return region;
    }

    private static TextureRegion find(final TextureAtlas atlas, final String name) {
        if (name == null || name.isEmpty())
            return null;
        final TextureRegion region = atlas.findRegion(name);
        // "con" is not a file name on Windows, the atlas calls that one "con_"
        return region != null ? region : atlas.findRegion(name + "_");
    }

    /** Forget the regions, they belong to a texture that is gone. */
    public static void clear() {
        CACHE.clear();
    }
}
