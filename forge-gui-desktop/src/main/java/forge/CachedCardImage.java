package forge;

import java.awt.image.BufferedImage;

import forge.game.card.CardView;
import forge.game.player.PlayerView;
import forge.util.ImageFetcher;
import forge.util.SwingImageFetcher;
import org.tinylog.Logger;

public abstract class CachedCardImage implements ImageFetcher.Callback {
    final CardView card;
    final Iterable<PlayerView> viewers;
    final int width;
    final int height;
    /** When set, drawn in place of the card's current face (e.g. the real face of a face-down card the viewer may look at). */
    final String imageKeyOverride;

    static final SwingImageFetcher fetcher = new SwingImageFetcher();

    public CachedCardImage(final CardView card, final Iterable<PlayerView> viewers, final int width, final int height) {
        this(card, viewers, width, height, null);
    }

    public CachedCardImage(final CardView card, final Iterable<PlayerView> viewers, final int width, final int height, final String imageKeyOverride) {
        this.card = card;
        this.viewers = viewers;
        this.width = width;
        this.height = height;
        this.imageKeyOverride = imageKeyOverride;
        if (ImageCache.isSupportedImageSize(width, height)) {
            BufferedImage image = imageKeyOverride != null
                    ? ImageCache.scaleImage(imageKeyOverride, width, height, false, card)
                    : ImageCache.getImageNoDefault(card, viewers, width, height);
            if (image == null) {
                String key = imageKeyOverride != null ? imageKeyOverride : card.getCurrentState().getImageKey(viewers);
                Logger.debug("Fetch due to missing key: " + key + " for " + card);
                fetcher.fetchImage(key, this);
            }
        }
    }

    public BufferedImage getImage() {
        if (imageKeyOverride != null) {
            return ImageCache.scaleImage(imageKeyOverride, width, height, true, card);
        }
        return ImageCache.getImage(card, viewers, width, height);
    }

    public abstract void onImageFetched();
}
