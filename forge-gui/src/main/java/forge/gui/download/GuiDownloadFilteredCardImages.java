package forge.gui.download;

import com.google.common.collect.Iterables;
import forge.ImageKeys;
import forge.StaticData;
import forge.card.CardEdition;
import forge.card.CardRules;
import forge.gui.FThreads;
import forge.gui.GuiBase;
import forge.item.IPaperCard;
import forge.item.PaperCard;
import forge.item.PaperToken;
import forge.localinstance.properties.ForgeConstants;
import forge.localinstance.properties.ForgePreferences;
import forge.model.FModel;
import forge.util.ImageFetcher;
import forge.util.ImageUtil;
import forge.util.ScryfallRateLimiter;
import forge.util.TextUtil;
import org.apache.commons.lang3.StringUtils;

import java.io.File;
import java.io.UnsupportedEncodingException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * Downloads card images for all cards matching the predicate.
 * Per face: CDN via {@link CdnUuidCache}, then the rate-limited Scryfall API, then cardforge.
 * Optionally also downloads the tokens of the sets those cards belong to, and can replace images
 * that already exist.
 */
public class GuiDownloadFilteredCardImages extends GuiDownloadService {

    private final Predicate<PaperCard> filter;
    private final Predicate<CardEdition> editionFilter;
    private final boolean includeTokens;
    private final boolean overwrite;
    private final Map<String, String> cardNames = new HashMap<>(); // local path -> card

    /** How many images a set of cards has, counting each face, and how many of them are saved. */
    public record Count(int total, int saved) { }

    private record CardImage(PaperCard card, String face, String key, boolean saved) { }

    /**
     * @param filter        picks the cards
     * @param editionFilter says whether an edition is selected; only asked for editions that have no cards of their
     *                      own (Old Border Custom, Duelist Magazine), which no card filter can ever select
     */
    public GuiDownloadFilteredCardImages(Predicate<PaperCard> filter, Predicate<CardEdition> editionFilter,
                                         boolean includeTokens, boolean overwrite) {
        this.filter = filter;
        this.editionFilter = editionFilter;
        this.includeTokens = includeTokens;
        this.overwrite = overwrite;
    }

    @Override
    public String getTitle() {
        return "Download Card Images";
    }

    @Override
    protected int getThreadCount() {
        return parallelDownloads(); // Scryfall's CDN has no rate limit; the API and paced hosts are still held back by ScryfallRateLimiter
    }

    @Override
    public void run() {
        super.run();
        if (overwrite) {
            // images were replaced on disk, so drop the copies that are already loaded
            FThreads.invokeInEdtLater(() -> GuiBase.getInterface().clearImageCache());
        }
    }

    @Override
    protected Map<String, String> getNeededFiles() throws UnsupportedEncodingException {
        final Map<String, String> downloads = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

        final List<PaperCard> matches = matchingCards(filter);
        final TreeSet<String> scryfallSetCodes = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (final PaperCard c : matches) {
            CardEdition edition = StaticData.instance().getEditions().get(c.getEdition());
            if (edition != null && !StringUtils.isBlank(edition.getScryfallCode())) {
                scryfallSetCodes.add(edition.getScryfallCode());
            }
        }

        // token sets are synced with the card sets, so tokens find the CDN even when they are not downloaded now;
        // they are the sets of the editions that hold the tokens (PM14 uses those of M14), and an edition whose
        // tokens a site other than Scryfall hosts (Old Border, Duelist) has no token set there
        final Set<CardEdition> tokenEditions = tokenEditions(matches, editionFilter);
        for (final CardEdition edition : tokenEditions) {
            scryfallSetCodes.addAll(getScryfallTokenSetCodes(edition));
        }

        // Warm the CDN UUID cache for every needed set before resolving URLs below, so this run
        // prefers the unthrottled CDN path over the rate-limited Scryfall API. Skip sets already
        // cached (e.g. by a prior bulk-data sync).
        final List<String> needSync = new ArrayList<>();
        for (String setCode : scryfallSetCodes) {
            if (!CdnUuidCache.isSetCached(setCode)) {
                needSync.add(setCode);
            }
        }
        if (needSync.isEmpty() && !scryfallSetCodes.isEmpty()) {
            reportStatus("All " + scryfallSetCodes.size() + " needed sets already cached.");
        } else if (!needSync.isEmpty()) {
            int alreadyCached = scryfallSetCodes.size() - needSync.size();
            if (alreadyCached > 0) {
                reportStatus(alreadyCached + "/" + scryfallSetCodes.size() + " sets already cached; syncing the remaining " + needSync.size() + "...");
            }
        }

        // Syncing sets one at a time against the rate-limited Scryfall API is fine for a handful
        // of sets, but with a cold cache (dozens/hundreds of missing sets) it can take minutes of
        // sequential requests while barely updating the UI. Past a threshold, do it in one shot
        // via the bulk-data export instead -- the same mechanism as the "Descarga masiva" button.
        final int BULK_SYNC_THRESHOLD = 15;
        if (needSync.size() > BULK_SYNC_THRESHOLD) {
            reportStatus(needSync.size() + " sets need syncing; using bulk data sync instead of "
                    + "one-by-one requests...");
            int setCount = ScryfallBulkDataSync.sync("en",
                    (message, fraction) -> reportStatus(message), () -> cancel);
            if (setCount < 0 && !cancel) {
                reportStatus("Bulk sync failed; falling back to per-set sync...");
                syncSetsOneByOne(needSync);
            }
        } else {
            syncSetsOneByOne(needSync);
        }

        for (final CardImage image : images(matches)) {
            if (overwrite || !image.saved()) {
                addDownload(image, downloads);
            }
        }

        if (includeTokens) {
            for (final CardEdition edition : tokenEditions) {
                addMissingTokens(edition, downloads);
            }
        }
        return downloads;
    }

    /** The cards whose images were not saved, and why. */
    public Map<String, Failure> failedCards() {
        final Map<String, Failure> cards = new LinkedHashMap<>();
        failures.forEach((path, failure) -> cards.put(cardNames.getOrDefault(path, new File(path).getName()), failure));
        return cards;
    }

    /**
     * The images of a selection as the download handles them: every face of the chosen cards and, with includeTokens,
     * the token images that go with them. The arguments are those of the constructor.
     */
    public static Count count(Predicate<PaperCard> filter, Predicate<CardEdition> editionFilter, boolean includeTokens) {
        final List<PaperCard> matches = matchingCards(filter);
        final Set<String> total = new HashSet<>();
        final Set<String> saved = new HashSet<>();
        for (final CardImage image : images(matches)) {
            total.add(image.key());
            if (image.saved()) {
                saved.add(image.key());
            }
        }
        if (!includeTokens) {
            return new Count(total.size(), saved.size());
        }
        final Count tokens = countTokenImages(tokenEditions(matches, editionFilter));
        return new Count(total.size() + tokens.total(), saved.size() + tokens.saved());
    }

    private static List<PaperCard> matchingCards(Predicate<PaperCard> filter) {
        final List<PaperCard> matches = new ArrayList<>();
        for (final PaperCard c : Iterables.concat(
                FModel.getMagicDb().getCommonCards().getAllCards(),
                FModel.getMagicDb().getVariantCards().getAllCards())) {
            final String setCode = c.getEdition();
            if (filter.test(c) && !StringUtils.isBlank(setCode) && !CardEdition.UNKNOWN_CODE.equals(setCode)) {
                matches.add(c);
            }
        }
        return matches;
    }

    private static List<CardImage> images(List<PaperCard> cards) {
        // Grouped by edition so only one edition's folder listings are held at a time
        cards.sort(Comparator.comparing(PaperCard::getEdition));
        final List<CardImage> images = new ArrayList<>();
        final Map<String, Set<String>> folderFiles = new HashMap<>();
        String edition = null;
        for (final PaperCard c : cards) {
            if (!c.getEdition().equals(edition)) {
                folderFiles.clear();
                edition = c.getEdition();
            }
            for (final String face : c.hasBackFace() ? List.of("", "back") : List.of("")) {
                final String key = ImageUtil.getImageKey(c, face, true);
                if (key != null) {
                    images.add(new CardImage(c, face, key, ImageKeys.hasSavedCardImage(key, folderFiles)));
                }
            }
        }
        return images;
    }

    private void syncSetsOneByOne(List<String> needSync) throws UnsupportedEncodingException {
        int setIndex = 0;
        for (String setCode : needSync) {
            if (cancel) break;
            setIndex++;
            reportStatus("Syncing card data from an online source: set " + setIndex + "/" + needSync.size()
                    + " (" + setCode.toUpperCase() + ")...");
            ScryfallRateLimiter.awaitCooldownCleared(() -> cancel, this::reportStatus);
            if (cancel) break;
            ScryfallSetSync.sync(setCode);
        }
    }

    // -------------------------------------------------------------------------

    private void addDownload(CardImage image, Map<String, String> downloads) {
        final String imageKey = image.key();
        final File destFull = new File(ForgeConstants.CACHE_CARD_PICS_DIR, imageKey + ".jpg");
        final String fbKey = TextUtil.fastReplace(imageKey, ".full", ".fullborder") +
                             (!imageKey.contains(".full") ? ".fullborder" : "");
        final File destFb = new File(ForgeConstants.CACHE_CARD_PICS_DIR, fbKey + ".jpg");

        if (downloads.containsKey(destFull.getAbsolutePath())) return;
        if (downloads.containsKey(destFb.getAbsolutePath())) return;

        final String url = buildUrl(image.card(), image.face());
        if (url == null) return;

        // ImageKeys loads .full before .fullborder, so that is the file to replace if it is there
        final String dest = (overwrite && destFull.exists() ? destFull : destFb).getAbsolutePath();
        cardNames.put(dest, ImageUtil.getNameToUse(image.card(), image.face())
                + " (" + image.card().getEdition() + " " + image.card().getCollectorNumber() + ")");
        downloads.put(dest, url);
    }

    /**
     * True if the edition has token images to download: tokens or named extras, its own or those of the editions its
     * TokenFallbackCode leads to (Magic 2014 Promos uses the tokens of Magic 2014), and they are not of a custom set.
     */
    static boolean hasTokenImages(final CardEdition edition) {
        for (final CardEdition source : getTokenSources(edition)) {
            if (hasOwnTokenImages(source)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasOwnTokenImages(final CardEdition edition) {
        return edition.getType() != CardEdition.Type.CUSTOM_SET && !(edition.getTokens().isEmpty() && edition.getOther().isEmpty());
    }

    /** The edition, then the editions its TokenFallbackCode leads to: where CardEdition.getTokenSet looks for a token, in that order. */
    private static List<CardEdition> getTokenSources(final CardEdition edition) {
        final List<CardEdition> sources = new ArrayList<>();
        CardEdition source = edition;
        while (source != null && !sources.contains(source)) {
            sources.add(source);
            final String fallback = source.getTokenFallbackCode();
            source = fallback == null ? null : StaticData.instance().getCardEdition(fallback);
        }
        return sources;
    }

    /**
     * The editions whose token images go with the cards: theirs, and the editions that have token images but no cards
     * of their own (Old Border Custom, Duelist Magazine, Magic Player Rewards 2002) and that the filter accepts. No
     * card of those can match a card filter, so their tokens are only reached this way.
     */
    private static Set<CardEdition> tokenEditions(final List<PaperCard> cards, final Predicate<CardEdition> editionFilter) {
        final Set<CardEdition> editions = new HashSet<>();
        for (final PaperCard c : cards) {
            final CardEdition edition = StaticData.instance().getEditions().get(c.getEdition());
            if (hasTokenImages(edition)) {
                editions.add(edition);
            }
        }
        for (final CardEdition edition : StaticData.instance().getEditions()) {
            if (hasTokenImages(edition) && edition.getAllCardsInSet().isEmpty() && editionFilter.test(edition)) {
                editions.add(edition);
            }
        }
        return editions;
    }

    /** How many token images the editions have, and how many of them are saved. */
    static Count countTokenImages(final Collection<CardEdition> editions) {
        // by file: an edition and the one it falls back on (PM14 and M14) can both be selected and share their images
        final Map<String, TokenImage> images = new HashMap<>();
        for (final CardEdition edition : editions) {
            images.putAll(getTokenImages(edition));
        }
        int saved = 0;
        for (final TokenImage image : images.values()) {
            if (image.file.exists()) {
                saved++;
            }
        }
        return new Count(images.size(), saved);
    }

    /** A token image of an edition and the file it is saved as. */
    private static final class TokenImage {
        /** The edition whose token list or extras hold the image: the edition itself or one its TokenFallbackCode leads to. */
        final CardEdition source;
        final String collectorNumber;
        final boolean back;
        final File file;
        /** Where a site other than Scryfall hosts this token (token-images.txt), or null. */
        final String hostedUrl;

        TokenImage(final CardEdition source, final String collectorNumber, final String imageKey) {
            this.source = source;
            this.collectorNumber = collectorNumber;
            this.back = imageKey.endsWith(ImageKeys.BACKFACE_POSTFIX);
            final String filename = ImageFetcher.getTokenFilename(imageKey);
            this.file = new File(ForgeConstants.CACHE_TOKEN_PICS_DIR, filename);
            final String hosted = ImageFetcher.getHostedTokenUrl(filename);
            this.hostedUrl = hosted != null && !ImageFetcher.isHostedDownloadDisabled(hosted) ? hosted : null;
        }
    }

    /** The Scryfall token sets that hold the token images of an edition; none for an image hosted elsewhere, Scryfall has no token set for it. */
    private static Set<String> getScryfallTokenSetCodes(final CardEdition edition) {
        final Set<String> codes = new TreeSet<>();
        for (final TokenImage image : getTokenImages(edition).values()) {
            if (image.hostedUrl == null) {
                codes.add(image.source.getTokensCode());
            }
        }
        return codes;
    }

    /**
     * The token images of an edition's cards, by file: the token list (with the back faces of double-faced tokens) and
     * the named extras, i.e. what StaticData.getOtherImageKey finds for a token that is a copy of a card
     * (CopyPermanent with DefinedName, like Tarmogoyf or Mutavault) or for the Monarch and the like. A token the
     * edition does not have itself is the one of the edition its TokenFallbackCode leads to, and is saved under
     * that edition, as CardEdition.getTokenSet and getOtherSet say.
     */
    private static Map<String, TokenImage> getTokenImages(final CardEdition edition) {
        final Map<String, TokenImage> images = new LinkedHashMap<>();
        final Map<String, CardRules> tokenRules = StaticData.instance().getAllTokens().getRules();
        for (final CardEdition source : getTokenSources(edition)) {
            if (!hasOwnTokenImages(source)) continue;

            for (final CardEdition.EditionEntry t : source.getTokens().values()) {
                if (StringUtils.isBlank(t.collectorNumber()) || !source.getCode().equals(edition.getTokenSet(t.name()))) continue;

                addTokenImage(images, source, t.collectorNumber(), tokenKey(source, t));
                final CardRules rules = tokenRules.get(t.name());
                if (rules != null) {
                    final PaperToken token = new PaperToken(rules, source, t.name(), t.collectorNumber(), t.artistName());
                    if (token.hasBackFace()) {
                        addTokenImage(images, source, t.collectorNumber(), token.getCardAltImageKey());
                    }
                }
            }
            for (final CardEdition.EditionEntry o : source.getOther().values()) {
                if (StringUtils.isBlank(o.collectorNumber()) || !source.getCode().equals(edition.getOtherSet(o.name()))) continue;

                addTokenImage(images, source, o.collectorNumber(), tokenKey(source, o));
            }
        }
        return images;
    }

    /** Same key format as StaticData.getOtherImageKey. */
    private static String tokenKey(final CardEdition edition, final CardEdition.EditionEntry entry) {
        return ImageKeys.getTokenKey(String.format("%s|%s|%s", entry.name(), edition.getCode(), entry.collectorNumber()));
    }

    private static void addTokenImage(final Map<String, TokenImage> images, final CardEdition source, final String collectorNumber, final String imageKey) {
        final TokenImage image = new TokenImage(source, collectorNumber, imageKey);
        images.putIfAbsent(image.file.getAbsolutePath(), image);
    }

    private void addMissingTokens(final CardEdition edition, final Map<String, String> downloads) {
        for (final Map.Entry<String, TokenImage> entry : getTokenImages(edition).entrySet()) {
            final TokenImage image = entry.getValue();
            if ((!overwrite && image.file.exists()) || downloads.containsKey(entry.getKey())) continue;

            final List<String> urls = new ArrayList<>();
            if (image.hostedUrl != null) {
                urls.add(image.hostedUrl); // not a Scryfall token (Old Border, Duelist): asked first, paced by ScryfallRateLimiter
            }
            // the CDN url comes first when the token set is cached, otherwise the Scryfall API
            ImageFetcher.addScryfallTokenUrl(image.source, image.collectorNumber, image.back ? "back" : "", urls);

            downloads.put(entry.getKey(), String.join(URL_SEPARATOR, urls));
        }
    }

    /**
     * The download URLs for one face, in the order to try them: CDN, then the Scryfall API in the wanted language,
     * then the API without a language (what Scryfall considers the default, for prints with no English version);
     * cardforge only if there is nothing else.
     */
    private static String buildUrl(PaperCard c, String face) {
        final String collectorNum = c.getCollectorNumber();
        final boolean hasCollectorNum = !IPaperCard.NO_COLLECTOR_NUMBER.equals(collectorNum)
                && !"0".equals(collectorNum)
                && !StringUtils.isBlank(collectorNum);

        CardEdition edition = hasCollectorNum
                ? StaticData.instance().getEditions().get(c.getEdition()) : null;
        String scryfallCode = (edition != null) ? edition.getScryfallCode() : null;
        boolean hasScryfallCode = !StringUtils.isBlank(scryfallCode);
        String preferredLang = FModel.getPreferences().getPref(ForgePreferences.FPref.UI_CARD_DOWNLOAD_LANG);
        String langCode = (edition != null && hasScryfallCode)
                ? CdnUuidCache.resolvePreferredLangCode(preferredLang, scryfallCode, collectorNum, edition.getCardsLangCode())
                : null;

        final List<String> urls = new ArrayList<>();

        // 1. CDN -- read-only (see CdnUuidCache.getCdnUrlIfCached()); it answers for the wanted language,
        // else English, else the language the print exists in. Only when it knows nothing about the print
        // (or the warm-up loop above didn't resolve this set) does the API below get asked.
        if (edition != null && hasCollectorNum && hasScryfallCode) {
            String cdnUrl = CdnUuidCache.getCdnUrlIfCached(
                    c, scryfallCode, langCode, face, "normal");
            if (cdnUrl != null) urls.add(cdnUrl);
        }

        // 2. Scryfall API
        if (hasCollectorNum && edition != null && hasScryfallCode) {
            String apiPath = ImageUtil.getScryfallDownloadUrl(
                    c, face, scryfallCode, langCode, false);
            if (apiPath != null) {
                urls.add(ForgeConstants.URL_PIC_SCRYFALL_DOWNLOAD + apiPath);
                String defaultLangPath = ImageUtil.getScryfallDownloadUrl(c, face, scryfallCode, "", false);
                if (defaultLangPath != null && !defaultLangPath.equals(apiPath)) {
                    urls.add(ForgeConstants.URL_PIC_SCRYFALL_DOWNLOAD + defaultLangPath);
                }
            }
        }

        // 3. Cardforge
        if (urls.isEmpty()) {
            String cardforgeUrl = ImageUtil.getDownloadUrl(c, face);
            if (cardforgeUrl != null) urls.add(ForgeConstants.URL_PIC_DOWNLOAD + cardforgeUrl);
        }
        return urls.isEmpty() ? null : String.join(URL_SEPARATOR, urls);
    }
}
