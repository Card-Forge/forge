package forge;

import java.awt.image.BufferedImage;

import forge.game.card.CardView;
import forge.game.card.CardView.CardStateView;
import forge.game.player.PlayerView;
import forge.util.ImageFetcher;
import forge.util.SwingImageFetcher;
import org.tinylog.Logger;

public abstract class CachedCardImage implements ImageFetcher.Callback {
    final CardView card;
    final Iterable<PlayerView> viewers;
    final int width;
    final int height;
    private final CardStateView revealedFace;

    static final SwingImageFetcher fetcher = new SwingImageFetcher();

    public CachedCardImage(final CardView card, final Iterable<PlayerView> viewers, final int width, final int height) {
        this(card, viewers, width, height, null);
    }

    public CachedCardImage(final CardView card, final Iterable<PlayerView> viewers, final int width, final int height, final CardStateView revealedFace) {
        this.card = card;
        this.viewers = viewers;
        this.width = width;
        this.height = height;
        this.revealedFace = revealedFace;
        if (ImageCache.isSupportedImageSize(width, height)) {
            final String key = getImageKey();
            if (ImageCache.scaleImage(key, width, height, false, card) == null) {
                Logger.debug("Fetch due to missing key: " + key + " for " + card);
                fetcher.fetchImage(key, this);
            }
        }
    }

    private String getImageKey() {
        return revealedFace == null ? card.getCurrentState().getImageKey(viewers) : revealedFace.getImageKey();
    }

    public BufferedImage getImage() {
        return ImageCache.scaleImage(getImageKey(), width, height, true, card);
    }

    public abstract void onImageFetched();
}
