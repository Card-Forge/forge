package forge.toolbox.imaging;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;

import javax.imageio.ImageIO;

import forge.card.CardEdition;
import forge.localinstance.properties.ForgeConstants;
import forge.model.FModel;

/**
 * The single colour set logos of setlogo.atlas, the desktop counterpart of the mobile forge.assets.SetLogos. A region
 * is named by the lower case code of its set, as Forge knows it; a few are only found by the Scryfall or the second
 * code of the set, which several sets share (all the Mythic Editions use "med").
 */
final class SetLogos {
    /** Region used for a set the atlas has no logo for. */
    private static final String FALLBACK = "dpa";
    private static final Color FILL = new Color(0.10f, 0.10f, 0.10f);
    /** The part of its box a logo is drawn in. */
    private static final float SCALE = 0.8f;

    private static final Map<String, Rectangle> REGIONS = new HashMap<>();
    /** One entry per set code, null for a set without any logo. */
    private static final Map<String, BufferedImage> CACHE = new HashMap<>();
    private static BufferedImage sheet;
    private static boolean loaded;

    private SetLogos() {
    }

    /** @return the logo of the set or else the fallback one; null only without an atlas: draw something else then */
    static synchronized BufferedImage get(final String setCode) {
        // no set to name, as on a face down card: not even the fallback logo
        if (setCode == null || setCode.isEmpty() || CardEdition.UNKNOWN_CODE.equals(setCode)) {
            return null;
        }
        load();
        if (sheet == null) {
            return null;
        }
        if (!CACHE.containsKey(setCode)) {
            CACHE.put(setCode, cut(findRegion(setCode)));
        }
        return CACHE.get(setCode);
    }

    /** Draws a logo as large as fits in the box, keeping its proportions. */
    static void draw(final Graphics2D g, final BufferedImage logo, final int x, final int y, final int w, final int h) {
        final float scale = Math.min((float) w / logo.getWidth(), (float) h / logo.getHeight()) * SCALE;
        final int logoWidth = Math.max(1, Math.round(logo.getWidth() * scale));
        final int logoHeight = Math.max(1, Math.round(logo.getHeight() * scale));

        // halve large logos step by step first: a single large downscale leaves jagged edges
        BufferedImage image = logo;
        while (image.getWidth() >= 2 * logoWidth && image.getHeight() >= 2 * logoHeight) {
            image = resize(image, image.getWidth() / 2, image.getHeight() / 2);
        }

        final Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g2.drawImage(image, x + (w - logoWidth) / 2 - logoWidth / 32, y + (h - logoHeight) / 2, logoWidth, logoHeight, null);
        g2.dispose();
    }

    private static BufferedImage resize(final BufferedImage source, final int w, final int h) {
        final BufferedImage result = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        final Graphics2D g = result.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(source, 0, 0, w, h, null);
        g.dispose();
        return result;
    }

    private static void load() {
        if (loaded) {
            return;
        }
        loaded = true;
        final File atlas = new File(ForgeConstants.DEFAULT_SKINS_DIR + "setlogo.atlas");
        if (!atlas.exists()) {
            return;
        }
        try {
            // the libGDX atlas format: the name of the page image and its settings, then for every region a line with
            // its name and a line "bounds:x,y,width,height"
            String page = null;
            String name = null;
            for (final String raw : Files.readAllLines(atlas.toPath(), StandardCharsets.UTF_8)) {
                final String line = raw.trim();
                if (line.isEmpty()) {
                    continue;
                }
                if (page == null) {
                    page = line;
                } else if (line.startsWith("bounds:")) {
                    final String[] v = line.substring("bounds:".length()).split(",");
                    if (name != null) {
                        REGIONS.put(name, new Rectangle(Integer.parseInt(v[0].trim()), Integer.parseInt(v[1].trim()),
                                Integer.parseInt(v[2].trim()), Integer.parseInt(v[3].trim())));
                    }
                } else if (line.indexOf(':') < 0) {
                    name = line;
                }
            }
            if (page != null) {
                sheet = ImageIO.read(new File(atlas.getParentFile(), page));
            }
        } catch (final IOException | RuntimeException e) {
            System.err.println("Failed to load setlogo.atlas: " + e.getMessage());
        }
    }

    private static Rectangle findRegion(final String setCode) {
        Rectangle region = find(setCode.toLowerCase());
        if (region == null) {
            final CardEdition edition = FModel.getMagicDb().getEditions().get(setCode);
            if (edition != null) {
                region = find(edition.getScryfallCode());
                if (region == null && edition.getCode2() != null) {
                    region = find(edition.getCode2().toLowerCase());
                }
            }
        }
        // a set without a logo of its own gets the one of Duels of the Planeswalkers
        return region != null ? region : find(FALLBACK);
    }

    private static Rectangle find(final String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        final Rectangle region = REGIONS.get(name);
        // "con" is not a file name on Windows, the atlas calls that one "con_"
        return region != null ? region : REGIONS.get(name + "_");
    }

    /** Copies a region out of the sheet, painted in one colour: only the alpha of the logo counts. */
    private static BufferedImage cut(final Rectangle region) {
        if (region == null) {
            return null;
        }
        final BufferedImage logo = new BufferedImage(region.width, region.height, BufferedImage.TYPE_INT_ARGB);
        final int rgb = FILL.getRGB() & 0x00ffffff;
        for (int x = 0; x < region.width; x++) {
            for (int y = 0; y < region.height; y++) {
                logo.setRGB(x, y, sheet.getRGB(region.x + x, region.y + y) & 0xff000000 | rgb);
            }
        }
        return logo;
    }
}
