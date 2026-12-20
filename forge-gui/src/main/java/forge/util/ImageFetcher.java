package forge.util;

import forge.ImageKeys;
import forge.StaticData;
import forge.card.CardEdition;
import forge.card.CardSplitType;
import forge.gui.FThreads;
import forge.gui.download.CdnUuidCache;
import forge.gui.download.GuiDownloadService;
import forge.item.IPaperCard;
import forge.item.PaperCard;
import forge.localinstance.properties.ForgeConstants;
import forge.localinstance.properties.ForgePreferences;
import forge.model.FModel;
import org.apache.commons.lang3.StringUtils;

import java.io.File;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

public abstract class ImageFetcher {
    // see https://scryfall.com/docs/api/languages and
    // https://en.wikipedia.org/wiki/List_of_ISO_639-1_codes
    private static final HashMap<String, String> langCodeMap = new HashMap<>();
    protected static final boolean disableHostedDownload = true;
    private static final HashSet<String> fetching = new HashSet<>();

    static {
        langCodeMap.put("en-US", "en");
        langCodeMap.put("es-ES", "es");
        langCodeMap.put("fr-FR", "fr");
        langCodeMap.put("de-DE", "de");
        langCodeMap.put("it-IT", "it");
        langCodeMap.put("pt-BR", "pt");
        langCodeMap.put("ja-JP", "ja");
        langCodeMap.put("ko-KR", "ko");
        langCodeMap.put("ru-RU", "ru");
        langCodeMap.put("zh-CN", "zhs");
        langCodeMap.put("zh-HK", "zht");
    }

    /** token-images.txt as file name (lower case) -> url; read again only when the file changes. */
    private static volatile Map<String, String> hostedTokenUrls = null;
    private static volatile long hostedTokenListStamp = 0;

    private HashMap<String, HashSet<Callback>> currentFetches = new HashMap<>();

    /** True for a url on Forge's own host while downloads from it are switched off. */
    public static boolean isHostedDownloadDisabled(String url) {
        return disableHostedDownload && url != null && url.startsWith(ForgeConstants.URL_CARDFORGE);
    }

    /**
     * The url token-images.txt gives for a token file name (relative to the token pics dir), or null.
     * Those are tokens a site other than Scryfall hosts, so the hosts that are not Forge's own are
     * handed to {@link ScryfallRateLimiter}: nothing is known about how often they may be asked.
     */
    public static String getHostedTokenUrl(String filename) {
        final String path = ForgeConstants.IMAGE_LIST_TOKENS_FILE;
        final long stamp = new File(path).lastModified();
        Map<String, String> urls = hostedTokenUrls;
        if (urls == null || stamp != hostedTokenListStamp) {
            urls = new HashMap<>();
            for (org.apache.commons.lang3.tuple.Pair<String, String> pair : FileUtil.readNameUrlFile(path)) {
                if (urls.putIfAbsent(pair.getLeft().toLowerCase(Locale.ROOT), pair.getRight()) == null
                        && !pair.getRight().startsWith(ForgeConstants.URL_CARDFORGE)) {
                    ScryfallRateLimiter.paceHost(pair.getRight());
                }
            }
            hostedTokenUrls = urls;
            hostedTokenListStamp = stamp;
        }
        return urls.get(filename.toLowerCase(Locale.ROOT));
    }

    /**
     * Scrolling a card list asks for many images at once, and the shared service pool only has as many threads as the
     * machine has cores although a download mostly waits for the network. Give the downloads as many workers as the
     * bulk downloader uses; the ones that are idle for a while end. The pool is made when the first image is fetched,
     * not when this class loads: GuiMobile builds its fetcher before Forge.create() tells GuiBase which platform this is.
     */
    private static final class DownloadPool {
        private static final ExecutorService INSTANCE = newDownloadPool();
    }

    static ExecutorService newDownloadPool() {
        final int workers = GuiDownloadService.parallelDownloads();
        final ThreadPoolExecutor pool = new ThreadPoolExecutor(workers, workers,
                30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> {
            Thread t = new Thread(r, "image-download");
            t.setDaemon(true);
            return t;
        });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    private String getScryfallDownloadURL(PaperCard c, String face, boolean useArtCrop, boolean hasSetLookup, String imagePath, ArrayList<String> downloadUrls) {
        StaticData data = StaticData.instance();
        CardEdition edition = data.getEditions().get(c.getEdition());
        if (edition == null) // Edition does not exist - some error occurred with card data
            return null;

        if (hasSetLookup) {
            // Always try the requested print first. The old fallback skipped it
            // entirely and went straight to alternate prints, which can fetch
            // the wrong frame.
            addScryfallUrl(c, face, useArtCrop, downloadUrls);

            List<PaperCard> clones = StaticData.instance().getCommonCards().getAllCards(c);
            for (PaperCard pc : clones) {
                if (c.getEdition().equalsIgnoreCase(pc.getEdition())) {
                    continue;
                }
                if (!shouldTryScryfallSetLookupCandidate(c, pc)) {
                    continue;
                }
                addScryfallUrl(pc, face, useArtCrop, downloadUrls);
            }
        } else {
            addScryfallUrl(c, face, useArtCrop, downloadUrls);
        }
        return null;
    }

    private void addScryfallUrl(PaperCard card, String face, boolean useArtCrop, ArrayList<String> downloadUrls) {
        CardEdition edition = StaticData.instance().getEditions().get(card.getEdition());
        if (edition == null) return;

        String setCode = edition.getScryfallCode();
        String preferredLang = FModel.getPreferences().getPref(ForgePreferences.FPref.UI_CARD_DOWNLOAD_LANG);
        String langCode = CdnUuidCache.resolvePreferredLangCode(preferredLang, setCode, card.getCollectorNumber(), edition.getCardsLangCode());

        // Specialize variants are separate Scryfall cards (16w, 16u, ...). The CDN cache is
        // keyed by the base collector number, so it would return the base card's image.
        boolean specVariant = card.getRules().getSplitType() == CardSplitType.Specialize
                && face != null && !face.isEmpty() && !"back".equals(face);

        if (!specVariant && !StringUtils.isBlank(setCode)) {
            String size = useArtCrop ? "art_crop" : "normal";
            String cdnUrl = CdnUuidCache.getCdnUrlIfCached(setCode, card.getCollectorNumber(), langCode, face, size);
            if (cdnUrl != null && !downloadUrls.contains(cdnUrl)) downloadUrls.add(cdnUrl);
        }

        String primaryUrl = ForgeConstants.URL_PIC_SCRYFALL_DOWNLOAD
                + ImageUtil.getScryfallDownloadUrl(card, face, setCode, langCode, useArtCrop);
        if (!downloadUrls.contains(primaryUrl)) downloadUrls.add(primaryUrl);

        // Some prints exist in no English version (Neon Dynasty 293 is Japanese, 428 Phyrexian). Asking for no
        // language at all gets the one Scryfall considers the default, so this covers those as well.
        String defaultLangUrl = ForgeConstants.URL_PIC_SCRYFALL_DOWNLOAD
                + ImageUtil.getScryfallDownloadUrl(card, face, setCode, "", useArtCrop);
        if (!downloadUrls.contains(defaultLangUrl)) downloadUrls.add(defaultLangUrl);
    }

    public static void addScryfallTokenUrl(CardEdition edition, String collectorNumber, String face, List<String> downloadUrls) {
        String tokenCode = edition.getTokensCode();
        String preferredLang = FModel.getPreferences().getPref(ForgePreferences.FPref.UI_CARD_DOWNLOAD_LANG);
        String langCode = CdnUuidCache.resolvePreferredLangCode(preferredLang, tokenCode, collectorNumber, edition.getCardsLangCode());

        String cdnUrl = CdnUuidCache.getCdnUrlIfCached(tokenCode, collectorNumber, langCode, face, "normal");
        if (cdnUrl != null && !downloadUrls.contains(cdnUrl)) downloadUrls.add(cdnUrl);

        downloadUrls.add(ForgeConstants.URL_PIC_SCRYFALL_DOWNLOAD + ImageUtil.getScryfallTokenDownloadUrl(collectorNumber, tokenCode, langCode, face));
        // ... and the print Scryfall considers the default, for tokens that exist in no English version
        String defaultLangUrl = ForgeConstants.URL_PIC_SCRYFALL_DOWNLOAD + ImageUtil.getScryfallTokenDownloadUrl(collectorNumber, tokenCode, "", face);
        if (!downloadUrls.contains(defaultLangUrl)) downloadUrls.add(defaultLangUrl);
    }

    /** Cache file name, relative to the token pics dir, of a token image key. */
    public static String getTokenFilename(String imageKey) {
        String tmp = imageKey;
        String face = "";
        if (tmp.endsWith(ImageKeys.BACKFACE_POSTFIX)) {
            face = "back";
            tmp = tmp.substring(0, tmp.length() - ImageKeys.BACKFACE_POSTFIX.length());
        }
        String[] tempdata = tmp.substring(2).split("\\|");

        StringBuilder sb = new StringBuilder();
        if (tempdata.length > 1) {
            sb.append(tempdata[1]).append("/");
        }
        if (tempdata.length > 2) {
            sb.append(tempdata[2]).append("_");
        }
        sb.append(tempdata[0]);
        if (tempdata.length <= 2 && !face.isEmpty()) {
            sb.append("_").append(face);
        }
        sb.append(".jpg");
        return sb.toString();
    }

    protected boolean shouldTryScryfallSetLookupCandidate(PaperCard requestedCard, PaperCard candidate) {
        return true;
    }

    public static String getPlanechaseFilename(final String cardName) {
        return cardName.replace(" ", "_").replace("'", "")
                .replace("-", "").replace("!", "").replace(":", "") + ".jpg";
    }

    public void fetchImage(final String imageKey, final Callback callback) {
        FThreads.assertExecutedByEdt(true);

        if (FModel.getPreferences().getPrefBoolean(ForgePreferences.FPref.UI_DISABLE_CARD_IMAGES))
            return;

        if (!FModel.getPreferences().getPrefBoolean(ForgePreferences.FPref.UI_ENABLE_ONLINE_IMAGE_FETCHER))
            return;

        // Fake card (like the ante prompt) trying to be "fetched"
        if (imageKey.length() < 2)
            return;
        if (imageKey.startsWith(ImageKeys.BOOSTER_PREFIX)) {
            final ArrayList<String> downloadUrls = new ArrayList<>();
            final String filename = imageKey.substring(ImageKeys.BOOSTER_PREFIX.length());
            // Look up the download URL from booster-images.txt
            final List<String> boosterFileContent = FileUtil.readFile(ForgeConstants.IMAGE_LIST_QUEST_BOOSTERS_FILE);

            // Only build the "name + any extension" matcher when the key has no extension, and only once.
            final boolean filenameHasNoExtension = filename.lastIndexOf('.') == -1;
            final Pattern withExtension = filenameHasNoExtension
                    ? Pattern.compile(".*" + Pattern.quote(filename) + "\\.[^.]+$") : null;

            for (String line : boosterFileContent) {
                boolean exactMatch = line.endsWith(filename);

                if (exactMatch || (withExtension != null && withExtension.matcher(line).matches())) {
                    if (line.startsWith("http")) {
                        downloadUrls.add(line);
                    } else {
                        downloadUrls.add(ForgeConstants.GITHUB_ASSETS_BASE + "images/boosters/" + line);
                    }
                    break;
                }
            }

            if (downloadUrls.isEmpty()) {
                System.err.println("No booster image URL found for: " + filename);
                return;
            }

            FileUtil.ensureDirectoryExists(ForgeConstants.CACHE_BOOSTER_PICS_DIR);
            File destFile = new File(ForgeConstants.CACHE_BOOSTER_PICS_DIR, filename);
            System.out.println("Destination File " + destFile.getAbsolutePath() + " exists: " + destFile.exists());
            if (destFile.exists())
                return;
            setupObserver(destFile.getAbsolutePath(), callback, downloadUrls);
            return;
        }
        if (imageKey.equalsIgnoreCase("t:null"))
            return;

        // PlanechaseBG file...
        final ArrayList<String> downloadUrls = new ArrayList<>();
        if (imageKey.startsWith("PLANECHASEBG:")) {
            final String cardName = imageKey.substring("PLANECHASEBG:".length());
            PaperCard pc = StaticData.instance().getVariantCards().getCard(cardName);
            if (pc != null) {
                CardEdition ed = StaticData.instance().getEditions().get(pc.getEdition());
                if (ed != null) {
                    String setCode = ed.getScryfallCode();
                    String preferredLang = FModel.getPreferences().getPref(ForgePreferences.FPref.UI_CARD_DOWNLOAD_LANG);
                    String langCode = CdnUuidCache.resolvePreferredLangCode(preferredLang, setCode, pc.getCollectorNumber(), ed.getCardsLangCode());
                    downloadUrls.add("PLANECHASEBG:" + ForgeConstants.URL_PIC_SCRYFALL_DOWNLOAD + ImageUtil.getScryfallDownloadUrl(pc, "", setCode, langCode, true));
                    FileUtil.ensureDirectoryExists(ForgeConstants.CACHE_PLANECHASE_PICS_DIR);
                    File destFile = new File(ForgeConstants.CACHE_PLANECHASE_PICS_DIR, getPlanechaseFilename(cardName));
                    if (destFile.exists())
                        return;

                    setupObserver(destFile.getAbsolutePath(), callback, downloadUrls);
                    return;
                }
            }
            return;
        }

        boolean useArtCrop = "Crop".equals(FModel.getPreferences().getPref(ForgePreferences.FPref.UI_CARD_ART_FORMAT));
        final String prefix = imageKey.substring(0, 2);
        File destFile = null;
        String face = "";
        if (prefix.equals(ImageKeys.CARD_PREFIX)) {
            PaperCard paperCard = ImageUtil.getPaperCardFromImageKey(imageKey);
            if (paperCard == null) {
                System.err.println("Paper card not found for: " + imageKey);
                return;
            }
            // Skip fetching if it's a custom user card.
            if (paperCard.getRules().isCustom()) {
                return;
            }
            // Skip fetching if artist info is not available for art crop
            if (useArtCrop && paperCard.getArtist().isEmpty())
                return;
            String imagePath = ImageUtil.getImageRelativePath(paperCard, "", true, false);
            final boolean hasSetLookup = ImageKeys.hasSetLookup(imagePath);
            if (imageKey.endsWith(ImageKeys.BACKFACE_POSTFIX)) {
                face = "back";
            } else if (imageKey.endsWith(ImageKeys.SPECFACE_W)) {
                face = "white";
            } else if (imageKey.endsWith(ImageKeys.SPECFACE_U)) {
                face = "blue";
            } else if (imageKey.endsWith(ImageKeys.SPECFACE_B)) {
                face = "black";
            } else if (imageKey.endsWith(ImageKeys.SPECFACE_R)) {
                face = "red";
            } else if (imageKey.endsWith(ImageKeys.SPECFACE_G)) {
                face = "green";
            }
            String filename;
            if (face.equals("back")) {
                filename = paperCard.getCardAltImageKey();
            } else if (!face.isEmpty()) {
                filename = ImageUtil.getImageKey(paperCard, face, true);
            } else {
                filename = paperCard.getCardImageKey();
            }
            if (useArtCrop) {
                filename = TextUtil.fastReplace(filename, ".full", ".artcrop");
            }

            boolean updateLink = false;
            if ("back".equals(face)) { // Seems getimage relative path don't process variants for back faces.
                try {
                    filename = TextUtil.fastReplace(filename, "1.full", imageKey.substring(imageKey.lastIndexOf('|') + 1, imageKey.indexOf('$')) + ".full");
                    updateLink = true;
                } catch (Exception e) {
                    filename = paperCard.getCardAltImageKey();
                }
            }
            destFile = new File(ForgeConstants.CACHE_CARD_PICS_DIR, filename + ".jpg");

            // Skip ftp if using art crop
            if (!useArtCrop) {
                // Move priority of ftp image here
                StringBuilder setDownload = new StringBuilder(ForgeConstants.URL_PIC_DOWNLOAD);
                if (!hasSetLookup) {
                    if (!updateLink) {
                        setDownload.append(ImageUtil.getDownloadUrl(paperCard, face));
                    } else {
                        String url = ImageUtil.getDownloadUrl(paperCard, face);
                        setDownload.append(TextUtil.fastReplace(url, "1.full", imageKey.substring(imageKey.lastIndexOf('|') + 1, imageKey.indexOf('$')) + ".full"));
                    }
                    downloadUrls.add(setDownload.toString());
                } else {
                    List<PaperCard> clones = StaticData.instance().getCommonCards().getAllCards(paperCard);
                    for (PaperCard pc : clones) {
                        if (clones.size() > 1) {//clones only
                            if (!paperCard.getEdition().equalsIgnoreCase(pc.getEdition())) {
                                downloadUrls.add(ForgeConstants.URL_PIC_DOWNLOAD + ImageUtil.getDownloadUrl(pc, face));
                            }
                        } else {// original from set
                            downloadUrls.add(ForgeConstants.URL_PIC_DOWNLOAD + ImageUtil.getDownloadUrl(pc, face));
                        }
                    }
                }
            }
            final String cardCollectorNumber = paperCard.getCollectorNumber();
 
            if (cardCollectorNumber.equals(IPaperCard.NO_COLLECTOR_NUMBER)) {
                if (!ImageKeys.missingCards.contains(filename)) {
                    System.out.println("Card " + paperCard.getName() + " does not have a collector number, skipping scryfall download.");
                    ImageKeys.missingCards.add(filename);
                }
                
                return;
            }

            this.getScryfallDownloadURL(paperCard, face, useArtCrop, hasSetLookup, filename, downloadUrls);
        } else if (ImageKeys.getTokenKey(ImageKeys.HIDDEN_CARD).equals(imageKey)) {
            // Extra logic for hidden card to not clog the other logic
            final String filename = "hidden.png";
            if (ImageKeys.missingCards.contains(filename))
                return;
            // Scryfall only as png version
            downloadUrls.add("https://cards.scryfall.io/back.png");
            ImageKeys.missingCards.add(filename);
            destFile = new File(ForgeConstants.CACHE_TOKEN_PICS_DIR, filename);
        } else if (prefix.equals(ImageKeys.TOKEN_PREFIX)) {
            String tmp = imageKey;
            if (tmp.endsWith(ImageKeys.BACKFACE_POSTFIX)) {
                face = "back";
                tmp = tmp.substring(0, tmp.length() - ImageKeys.BACKFACE_POSTFIX.length());
            }
            String[] tempdata = tmp.substring(2).split("\\|"); // We want to check the edition first.
            String tokenName = tempdata[0];
            String setCode = tempdata.length > 1 ? tempdata[1] : CardEdition.UNKNOWN_CODE;

            final String filename = getTokenFilename(imageKey);
            destFile = new File(ForgeConstants.CACHE_TOKEN_PICS_DIR, filename);
            if (ImageKeys.missingCards.contains(filename)
                    || filename.equalsIgnoreCase("null.jpg")
                    || destFile.exists())
                return;

            // token-images.txt lets mods route specific tokens to hosted URLs.
            final String hostedUrl = getHostedTokenUrl(filename);
            if (hostedUrl != null) {
                downloadUrls.add(hostedUrl);
            }

            if (tempdata.length < 2) {
                if (!"planechase".equals(tempdata[0]))
                    System.err.println("Token image key is malformed: " + imageKey);
                ImageKeys.missingCards.add(filename);
                return;
            }

            // Load the paper token from filename + edition
            CardEdition edition = StaticData.instance().getEditions().get(setCode);
            if (edition == null || edition.getType() == CardEdition.Type.CUSTOM_SET) {
                // Custom/unknown set (e.g. TDLS/Duelist): rely on the URL map above.
                if (downloadUrls.isEmpty()) return;
                ImageKeys.missingCards.add(filename);
                setupObserver(destFile.getAbsolutePath(), callback, downloadUrls);
                return;
            }
            // PaperToken pt = StaticData.instance().getAllTokens().getToken(tokenName, setCode);
            Collection<CardEdition.EditionEntry> allTokens = edition.getTokens().get(tokenName);

            if (tempdata.length > 2) {
                // Just assume the CNr from the token image is valid
                addScryfallTokenUrl(edition, tempdata[2], face, downloadUrls);
            } else if (!allTokens.isEmpty()) {
                // This loop is going to try to download all the arts until it finds one
                // This is a bit wrong since it _should_ just be trying to get the one with the appropriate collector number
                // Since we don't have that for tokens, we'll just take the first one
                // Ideally we would have some mapping for generating card to determine which art indexed/collector number to try to fetch
                // Token art we're downloading and which location we're storing it in.
                // Once we're pulling from PaperTokens this section will change a bit
                Iterator<CardEdition.EditionEntry> it = allTokens.iterator();
                CardEdition.EditionEntry tis;
                while (it.hasNext()) {
                    tis = it.next();
                    if (tis.collectorNumber() == null || tis.collectorNumber().isEmpty()) {
                        continue;
                    }
                    addScryfallTokenUrl(edition, tis.collectorNumber(), face, downloadUrls);
                }
            }

            ImageKeys.missingCards.add(filename);
        }

        if (downloadUrls.isEmpty()) {
            System.err.println("No download URLs for: " + imageKey);
            if (destFile != null) {
                System.err.println("  You may put your own image in: " + destFile.getAbsolutePath());
            }
            return;
        }

        if (destFile.exists()) {
            // TODO: Figure out why this codepath gets reached.
            // Ideally, fetchImage() wouldn't be called if we already have the image.
            if (prefix.equals(ImageKeys.CARD_PREFIX)) {
                PaperCard paperCard = ImageUtil.getPaperCardFromImageKey(imageKey);
                if (paperCard != null)
                    paperCard.hasImage(true);
            }
            return;
        }

        setupObserver(destFile.getAbsolutePath(), callback, downloadUrls);
    }

    /**
     * Fetch the Scryfall art-crop image for a card image key and cache it as the player's deck
     * sleeve. Forces art_crop regardless of the user's UI_CARD_ART_FORMAT preference and caches
     * under CACHE_SLEEVE_PICS_DIR keyed by a hash of the image key.
     */
    public void fetchSleeveArt(final String sleeveArtKey, final Callback callback) {
        FThreads.assertExecutedByEdt(true);

        if (sleeveArtKey == null || sleeveArtKey.length() < 2 || !sleeveArtKey.startsWith(ImageKeys.CARD_PREFIX)) {
            return;
        }
        // Not gated on UI_ENABLE_ONLINE_IMAGE_FETCHER: that suppresses passive auto-download of card
        // art, but choosing a card-art sleeve is an explicit request, so fetch even when it's off
        final PaperCard paperCard = ImageUtil.getPaperCardFromImageKey(sleeveArtKey);
        if (paperCard == null || paperCard.getRules().isCustom() || paperCard.getArtist().isEmpty()) {
            return;
        }
        if (paperCard.getCollectorNumber().equals(IPaperCard.NO_COLLECTOR_NUMBER)) {
            return;
        }
        final File destFile = new File(ForgeConstants.CACHE_SLEEVE_PICS_DIR, SleeveArt.cacheFileName(sleeveArtKey));
        if (destFile.exists()) {
            return;
        }
        final ArrayList<String> downloadUrls = new ArrayList<>();
        final String imagePath = ImageUtil.getImageRelativePath(paperCard, "", true, false);
        final boolean hasSetLookup = ImageKeys.hasSetLookup(imagePath);
        getScryfallDownloadURL(paperCard, "", true, hasSetLookup, null, downloadUrls);
        if (downloadUrls.isEmpty()) {
            return;
        }
        FileUtil.ensureDirectoryExists(ForgeConstants.CACHE_SLEEVE_PICS_DIR);
        setupObserver(destFile.getAbsolutePath(), callback, downloadUrls);
    }

    private void setupObserver(final String destPath, final Callback callback, final ArrayList<String> downloadUrls) {
        // Skip before registering, nothing is queued that can only be dropped. Only when every candidate is
        // Scryfall - otherwise another source may still serve it (Scryfall's API and the third-party hosts
        // that are paced are the ones that back off).
        if (isCoolingDown(downloadUrls)) {
            return;
        }
        // Note: No synchronization is needed here because this is executed on
        // EDT thread (see assert on top) and so is the notification of observers.
        HashSet<Callback> observers = currentFetches.get(destPath);
        if (observers != null) {
            // Already in the queue, simply add the new observer.
            observers.add(callback);
            return;
        } else if (fetching.contains(destPath)) {
            // Already fetching, but somehow no observers?
            return;
        }

        observers = new HashSet<>();
        observers.add(callback);
        fetching.add(destPath);
        currentFetches.put(destPath, observers);

        final Runnable notifyObservers = () -> {
            FThreads.assertExecutedByEdt(true);

            for (Callback o : currentFetches.get(destPath)) {
                if (o != null)
                    o.onImageFetched();
            }
            currentFetches.remove(destPath);
        };
        try {
            final Runnable task = getDownloadTask(downloadUrls.toArray(new String[0]), destPath, notifyObservers);
            DownloadPool.INSTANCE.submit(() -> {
                task.run();
                if (isCoolingDown(downloadUrls)) {
                    // it waited in the queue while a cooldown began and was dropped for that, not because the image
                    // is missing: forget it, so that it is asked for again once the cooldown is over
                    FThreads.invokeInEdtLater(() -> {
                        currentFetches.remove(destPath);
                        fetching.remove(destPath);
                    });
                }
            });
        } catch (RejectedExecutionException re) {
            re.printStackTrace();
        }
    }

    /** True if every url is of a host that is being backed off from, so none of them can be asked now. */
    private static boolean isCoolingDown(final List<String> urls) {
        if (urls.isEmpty()) {
            return false;
        }
        for (final String url : urls) {
            if (!ScryfallRateLimiter.isCoolingDown(url)) {
                return false;
            }
        }
        return true;
    }

    protected abstract Runnable getDownloadTask(String[] toArray, String destPath, Runnable notifyObservers);

    public interface Callback {
        void onImageFetched();
    }
}
