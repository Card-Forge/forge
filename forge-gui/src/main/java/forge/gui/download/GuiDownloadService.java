/*
 * Forge: Play Magic: the Gathering.
 * Copyright (C) 2011  Forge Team
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package forge.gui.download;

import org.tinylog.Logger;

import forge.gui.FThreads;
import forge.gui.GuiBase;
import forge.gui.UiCommand;
import forge.gui.error.BugReporter;
import forge.gui.interfaces.IButton;
import forge.gui.interfaces.IProgressBar;
import forge.gui.interfaces.ITextField;
import forge.localinstance.properties.ForgeConstants;
import forge.util.FileUtil;
import forge.util.HttpUtil;
import forge.util.ScryfallRateLimiter;
import forge.util.TextUtil;
import org.apache.commons.lang3.tuple.Pair;

import java.io.*;
import java.net.*;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@SuppressWarnings("serial")
public abstract class GuiDownloadService implements Runnable {
    public static final Proxy.Type[] TYPES = Proxy.Type.values();

    public enum Failure { NOT_FOUND, RATE_LIMITED, SERVER_ERROR, NO_CONNECTION, OTHER }

    //Components passed from GUI component displaying download
    private ITextField txtAddress;
    private ITextField txtPort;
    protected IProgressBar progressBar;
    private IButton btnStart;
    private UiCommand cmdClose;
    private Runnable onUpdate;
    private boolean clearImageCache = false;

    private final UiCommand cmdStartDownload = new UiCommand() {
        @Override
        public void run() {
            //invalidate image cache so newly downloaded images will be loaded
            if (clearImageCache)
                GuiBase.getInterface().clearImageCache();
            FThreads.invokeInBackgroundThread(GuiDownloadService.this);
            btnStart.setEnabled(false);
        }
    };

    // Proxy info
    private int type;

    // Progress variables
    private Map<String, String> files; // local path -> url
    protected volatile boolean cancel;
    private final long[] times = { 0, 0, 0, 0, 0, 0, 0, 0, 0, 0 };
    private int tptr = 0;
    /**
     * How many images a desktop fetches at the same time from a host that has no rate limit (the Scryfall CDN); requests
     * to the Scryfall API and to paced hosts still go one after the other through {@link ScryfallRateLimiter}.
     * Speed grows with the worker count until the connection is full, and the workers needed for that are about
     * 1.35 x (images per second the connection carries) x (round trip + time to first byte). Measured on a desktop JVM
     * through an emulated network with 90 KB images: 20 workers reach the full speed of every path up to 100 Mbit at
     * 100 ms or 300 Mbit at 30 ms (16 reach only 85-92% there) and more workers add nothing, only longer or faster paths gain.
     */
    private static final int PARALLEL_DOWNLOADS = 20;
    /**
     * Mobile ports fetch fewer at a time. The measurement above says nothing about what a phone gains from more
     * connections, while each one costs memory and CPU that a phone has little of and shares a single radio.
     */
    private static final int MOBILE_PARALLEL_DOWNLOADS = 6;
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 30_000;
    /** Separates alternative urls in a value of {@link #getNeededFiles()}; they are tried in order until one saves the file. */
    public static final String URL_SEPARATOR = "\n";
    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};
    /** The last bytes of every PNG: its empty IEND chunk (length, type, CRC). */
    private static final byte[] PNG_END = {0, 0, 0, 0, 'I', 'E', 'N', 'D', (byte) 0xAE, 0x42, 0x60, (byte) 0x82};

    protected final Map<String, Failure> failures = Collections.synchronizedMap(new LinkedHashMap<>()); // local path -> why it was not saved
    private int completed = 0;
    private final AtomicInteger started = new AtomicInteger();
    private long lTime = System.currentTimeMillis();

    protected GuiDownloadService() {
    }

    public void initialize(ITextField txtAddress0, ITextField txtPort0, IProgressBar progressBar0, IButton btnStart0, UiCommand cmdClose0, final Runnable onReadyToStart, Runnable onUpdate0) {
        txtAddress = txtAddress0;
        txtPort = txtPort0;
        progressBar = progressBar0;
        btnStart = btnStart0;
        cmdClose = cmdClose0;
        onUpdate = onUpdate0;
        clearImageCache = txtAddress0.getText().contains(".jpg") || txtAddress0.getText().contains(".png");

        String startOverrideDesc = getStartOverrideDesc();
        if (startOverrideDesc == null) {
            // Free up the EDT by assembling card list on a background thread
            FThreads.invokeInBackgroundThread(() -> {
                try {
                    files = getNeededFiles();
                }
                catch (Exception e) {
                    e.printStackTrace();
                }
                FThreads.invokeInEdtLater(() -> {
                    if (onReadyToStart != null) {
                        onReadyToStart.run();
                    }
                    readyToStart();
                });
            });
        } else {
            //handle special case of zip service
            if (onReadyToStart != null) {
                onReadyToStart.run();
            }
            progressBar.setDescription("Click \"Start\" to download and extract " + startOverrideDesc);
            btnStart.setCommand(cmdStartDownload);
            btnStart.setEnabled(true);

            FThreads.invokeInEdtLater(() -> btnStart.requestFocusInWindow());
        }
    }

    /** Finds and downloads the files on the calling thread, for a GUI with no download dialog. */
    public void run(final IProgressBar progressBar0) throws UnsupportedEncodingException {
        progressBar = progressBar0;
        files = getNeededFiles();
        progressBar.setMaximum(files.size());
        run();
    }

    public int getFailureCount() {
        return failures.size();
    }

    protected String getStartOverrideDesc() {
        return null;
    }

    /** Updates the visible progress description from a background thread. */
    protected void reportStatus(String message) {
        FThreads.invokeInEdtLater(() -> progressBar.setDescription(message));
    }

    private void readyToStart() {
        if (files == null) {
            progressBar.setDescription("Connection error?");
            btnStart.setText("OK");
            btnStart.setCommand(cmdClose);
        } else if (files.isEmpty()) {
            progressBar.setDescription("All items have been downloaded.");
            btnStart.setText("OK");
            btnStart.setCommand(cmdClose);
        } else {
            progressBar.setMaximum(files.size());
            progressBar.setDescription(files.size() == 1 ? "1 item found." : files.size() + " items found.");
            //for(Entry<String, String> kv : cards.entrySet()) System.out.printf("Will get %s from %s%n", kv.getKey(), kv.getValue());
            btnStart.setCommand(cmdStartDownload);
        }
        btnStart.setEnabled(true);

        FThreads.invokeInEdtLater(() -> btnStart.requestFocusInWindow());
    }

    public void setType(int type0) {
        type = type0;
    }

    public void setCancel(boolean cancel0) {
        cancel = cancel0;
    }

    protected final int getAverageTimePerObject() {
        int numNonzero = 10;

        if (tptr > 9) {
            tptr = 0;
        }

        times[tptr] = System.currentTimeMillis() - lTime;
        lTime = System.currentTimeMillis();

        int tTime = 0;
        for (int i = 0; i < 10; i++) {
            tTime += times[i];
            if (times[i] == 0) {
                numNonzero--;
            }
        }

        tptr++;
        return tTime / Math.max(1, numNonzero);
    }

    private void update(final int count) {
        FThreads.invokeInEdtLater(() -> {
            if (onUpdate != null) {
                onUpdate.run();
            }

            final StringBuilder sb = new StringBuilder();

            final int a = getAverageTimePerObject();

            if (count != files.size()) {
                sb.append(count).append("/").append(files.size()).append(" - ");

                long t2Go = (files.size() - count) * a;

                if (t2Go > 3600000) {
                    sb.append(String.format("%02d:", t2Go / 3600000));
                    t2Go = t2Go % 3600000;
                }
                if (t2Go > 60000) {
                    sb.append(String.format("%02d:", t2Go / 60000));
                    t2Go = t2Go % 60000;
                } else {
                    sb.append("00:");
                }

                sb.append(String.format("%02d remaining.", t2Go / 1000));
            } else {
                sb.append(String.format("%d of %d items finished! Skipped " + failures.size() + " items. Please close!",
                        count, files.size()));
                finish();
            }

            progressBar.setValue(count);
            progressBar.setDescription(sb.toString());
        });
    }

    protected void finish() {
        if (btnStart == null) {
            return;
        }
        btnStart.setText("OK");
        btnStart.setCommand(cmdClose);
        btnStart.setEnabled(true);
        btnStart.requestFocusInWindow();
    }

    /** How many images are fetched at the same time from a host that has no rate limit: {@link #PARALLEL_DOWNLOADS}, fewer on a mobile port. */
    public static int parallelDownloads() {
        return GuiBase.isMobile() ? MOBILE_PARALLEL_DOWNLOADS : PARALLEL_DOWNLOADS;
    }

    /** How many files are downloaded at once. Only services that fetch from a host without rate limits should raise this. */
    protected int getThreadCount() {
        return 1;
    }

    @Override
    public void run() {
        GuiBase.getInterface().preventSystemSleep(true); //prevent system from going into sleep mode while downloading

        final Proxy p = getProxy();
        final Iterator<Entry<String, String>> queue = files.entrySet().iterator();
        final int threads = Math.min(getThreadCount(), files.size());

        if (threads > 1) {
            // sized by the request, not by the CPU count: these threads spend their time waiting on the network
            final ExecutorService pool = Executors.newFixedThreadPool(threads, r -> {
                Thread t = new Thread(r);
                t.setDaemon(true);
                return t;
            });
            for (int i = 0; i < threads; i++) {
                pool.execute(() -> downloadQueued(queue, p));
            }
            pool.shutdown();
            try {
                pool.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
            } catch (InterruptedException e) {
                pool.shutdownNow();
                Thread.currentThread().interrupt();
            }
        } else {
            downloadQueued(queue, p);
        }

        GuiBase.getInterface().preventSystemSleep(false);
    }

    /** Downloads files taken from the shared queue until it is empty or the download is cancelled. */
    private void downloadQueued(final Iterator<Entry<String, String>> queue, final Proxy p) {
        byte[] buffer = new byte[8192];

        while (true) {
            final Entry<String, String> kv;
            synchronized (queue) {
                if (!queue.hasNext()) {
                    break;
                }
                kv = queue.next();
            }
            if (cancel) {//stop prevent sleep
                GuiBase.getInterface().preventSystemSleep(false);
                break; }

            final int index = started.incrementAndGet();

            final String decodedKey = decodeURL(kv.getKey());
            final String filePath = new File(decodedKey).getPath();
            final String subLastIndex = filePath.contains("pics") ? "\\pics\\" : filePath.contains("skins") ? "\\"+FileUtil.getParent(filePath)+"\\" : "\\db\\";

            System.out.println(index + "/" + files.size() + " - .." + filePath.substring(filePath.lastIndexOf(subLastIndex)+1));

            // the urls of a file are alternatives: the first one that delivers it wins
            Failure failure = Failure.OTHER; //assume skipped unless saved successfully
            for (final String url : kv.getValue().split(URL_SEPARATOR)) {
                if (failure == null || cancel) {
                    break;
                }
                failure = downloadFile(decodedKey, url, p, buffer);
            }

            finishItem(kv.getKey(), failure);
        }
    }

    /** Downloads one file from one url. Returns why it was not saved, or null if it was. */
    private Failure downloadFile(final String decodedKey, String url, final Proxy p, final byte[] buffer) {
        Failure failure = Failure.OTHER;
        int bufferLength;
        boolean isJPG = true;
        boolean isLogged = false;
        boolean fullborder = false;
        File fileDest = new File(decodedKey);

        FileOutputStream fos = null;
        File tmpDest = null;
        try {
            final File base = fileDest.getParentFile();
            if (!cancel && FileUtil.ensureDirectoryExists(base)) { //ensure destination directory exists
                // don't allow redirections here -- they indicate 'file not found' on the server
                // only allow redirections to consume Scryfall API
                HttpURLConnection conn = connect(url, p, ScryfallRateLimiter.isApiUrl(url));
                if (conn == null) {
                    return Failure.OTHER; //cancelled while waiting for its turn
                }

                //if .full file is not found try fullborder
                if ((conn.getResponseCode() == HttpURLConnection.HTTP_NOT_FOUND) && (url.contains(".full.jpg")))
                {
                    fullborder = true;
                    conn.disconnect();
                    url = TextUtil.fastReplace(url, ".full.jpg", ".fullborder.jpg");
                    conn = connect(url, p, false);
                    if (conn == null) {
                        return Failure.OTHER;
                    }
                }

                // if file is not found and this is a JPG, give PNG a shot...
                if ((conn.getResponseCode() == HttpURLConnection.HTTP_NOT_FOUND) && (url.endsWith(".jpg"))) {
                    fullborder = false;
                    isJPG = false;
                    conn.disconnect();
                    if(url.contains("/images/")){
                        isLogged = true;
                        System.out.println("File not found: .." + url.substring(url.lastIndexOf("/images/")+1));
                    }
                    url = url.substring(0,url.length() - 4) + ".png";
                    conn = connect(TextUtil.fastReplace(url, ".fullborder.", ".full."), p, false);
                    if (conn == null) {
                        return Failure.OTHER;
                    }
                }

                if (fullborder) {
                    fileDest = new File(TextUtil.fastReplace(decodedKey, ".full.jpg", ".fullborder.jpg"));
                }

                switch (conn.getResponseCode()) {
                case HttpURLConnection.HTTP_OK:
                    tmpDest = new File(fileDest.getPath() + ".tmp");
                    fos = new FileOutputStream(tmpDest);
                    long received = 0;
                    try (InputStream inputStream = conn.getInputStream()) {
                        while ((bufferLength = inputStream.read(buffer)) > 0) {
                            fos.write(buffer, 0, bufferLength);
                            received += bufferLength;
                        }
                    }
                    fos.close();
                    fos = null;
                    if (!isWholeDownload(tmpDest, fileDest.getName(), conn.getContentLengthLong())) {
                        throw new IOException("Not a whole image: " + fileDest.getName() + " (" + received + " bytes)");
                    }
                    Files.move(tmpDest.toPath(), fileDest.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    failure = null;
                    break;
                case HttpURLConnection.HTTP_NOT_FOUND:
                    failure = Failure.NOT_FOUND;
                    conn.disconnect();
                    if(url.contains("/images/") && !isJPG && !isLogged)
                        System.out.println("File not found: .." + url.substring(url.lastIndexOf("/images/")+1));
                    break;
                case 429:
                    failure = Failure.RATE_LIMITED;
                    ScryfallRateLimiter.noteIfRateLimited(429, url, conn.getHeaderField("Retry-After"));
                    conn.disconnect();
                    break;
                default:
                    failure = conn.getResponseCode() >= 500 ? Failure.SERVER_ERROR
                            : conn.getResponseCode() < 400 ? Failure.NOT_FOUND : Failure.OTHER;
                    // a paced third-party host answers 503 when it wants to be left alone for a while
                    ScryfallRateLimiter.noteIfRateLimited(conn.getResponseCode(), url, conn.getHeaderField("Retry-After"));
                    conn.disconnect();
                    System.out.println("  Connection failed for url: " + url);
                    break;
                }
            } else if (!cancel) {
                System.out.println("  Can't create folder: " + base.getAbsolutePath());
            }
        }
        catch (final ConnectException ce) {
            failure = Failure.NO_CONNECTION;
            System.out.println("  Connection refused for url: " + url);
        }
        catch (final MalformedURLException mURLe) {
            System.out.println("  Error - possibly missing URL for: " + fileDest.getName());
        }
        catch (final SocketException | SocketTimeoutException | UnknownHostException ex) {
            failure = Failure.NO_CONNECTION;
            Logger.error(ex, "Error downloading pictures");
        }
        catch (final FileNotFoundException fnfe) {
            String formatStr = "  Error - the LQ picture %s could not be found on the server. [%s] - %s";
            System.out.printf((formatStr) + "%n", fileDest.getName(), url, fnfe.getMessage());
        }
        catch (final Exception ex) {
            Logger.error(ex, "Error downloading pictures");
        }
        finally {
            if (fos != null) {
                try {
                    fos.close();
                }
                catch (IOException e) {
                    System.out.println("  Error closing output stream");
                }
            }
            if (tmpDest != null) {
                tmpDest.delete(); //only still there if the transfer failed
            }
        }


        return failure;
    }

    /**
     * Whether a file received over HTTP is the whole file its name says, for every download that saves an image (the
     * bulk download and the on-demand fetch of every platform). A dropped connection ends the stream like a finished
     * one, so it must have the length the server promised ({@code contentLength}, negative if it promised none). An
     * image must also start like a JPEG or a PNG, which tells it from the error page a server may answer with a 200,
     * and without a promised length it must end like one too: a JPEG with the end-of-image marker, a PNG with its IEND
     * chunk. Other files have nothing more to check.
     */
    public static boolean isWholeDownload(final File received, final String name, final long contentLength) throws IOException {
        final boolean lengthKnown = contentLength >= 0;
        if (lengthKnown && received.length() != contentLength) {
            return false;
        }
        final String lowerName = name.toLowerCase(Locale.ROOT);
        if (!lowerName.endsWith(".jpg") && !lowerName.endsWith(".jpeg") && !lowerName.endsWith(".png")) {
            return true;
        }
        try (RandomAccessFile in = new RandomAccessFile(received, "r")) {
            final long length = in.length();
            if (length < PNG_END.length) {
                return false;
            }
            final byte[] head = new byte[PNG_SIGNATURE.length];
            in.readFully(head);
            final boolean jpeg = head[0] == (byte) 0xFF && head[1] == (byte) 0xD8;
            if (!jpeg && !Arrays.equals(head, PNG_SIGNATURE)) {
                return false;
            }
            if (lengthKnown) {
                return true;
            }
            final byte[] tail = new byte[PNG_END.length];
            in.seek(length - tail.length);
            in.readFully(tail);
            return jpeg ? tail[tail.length - 2] == (byte) 0xFF && tail[tail.length - 1] == (byte) 0xD9 : Arrays.equals(tail, PNG_END);
        }
    }

    /**
     * Saves the body of an answered connection as {@code dest}, for the on-demand fetch of every platform: it is written
     * to {@code dest}.tmp and installed over {@code dest} only if {@link #isWholeDownload} says it is whole, so a cut-off
     * transfer or an error page never becomes the image and an image that is there stays. The temporary file is gone
     * afterwards. Returns whether {@code dest} was installed; the folder of {@code dest} has to exist.
     */
    public static boolean saveWholeDownload(final URLConnection conn, final File dest) throws IOException {
        final File tmp = new File(dest.getPath() + ".tmp");
        try {
            try (InputStream in = conn.getInputStream()) {
                Files.copy(in, tmp.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            if (!isWholeDownload(tmp, dest.getName(), conn.getContentLengthLong())) {
                return false;
            }
            Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return true;
        } finally {
            tmp.delete(); //only still there if the transfer failed
        }
    }

    /**
     * Opens a connection to the url and connects it once it is this download's turn on the url's host.
     * Returns null if the run was cancelled while waiting.
     */
    private HttpURLConnection connect(final String url, final Proxy p, final boolean followRedirects) throws IOException {
        final HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection(p);
        // Scryfall asks for a descriptive User-Agent and rate-limits harder without one.
        conn.setRequestProperty("User-Agent", GuiBase.getInterface().getUserAgent());
        // a transfer that stalls has to end, or its worker and the dialog's "finished" wait for it forever
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setInstanceFollowRedirects(followRedirects);
        do {
            // Wait out an active cooldown rather than skipping -- this is a background, cancelable bulk run,
            // so it's worth pausing to actually finish downloading instead of racing through the rest of a
            // large queue in skip-only mode. Does nothing for urls that are not rate limited.
            ScryfallRateLimiter.awaitCooldownCleared(url, () -> cancel, this::reportStatus);
            if (cancel || Thread.currentThread().isInterrupted()) {
                return null; // cancelled while waiting: do not queue for a turn on the host as well
            }
            ScryfallRateLimiter.acquire(url); // waits for its turn on the Scryfall API and on paced hosts
            // Queuing for the turn can take a while with many workers, and a 429 may have come in meanwhile:
            // check again so that the workers already in line stop too.
        } while (!cancel && !Thread.currentThread().isInterrupted() && ScryfallRateLimiter.isCoolingDown(url));
        if (cancel || Thread.currentThread().isInterrupted()) {
            return null;
        }
        conn.connect();
        return conn;
    }

    private synchronized void finishItem(final String key, final Failure failure) {
        if (failure != null) {
            failures.put(key, failure);
        }
        update(++completed); //posted while holding the lock so progress reaches the EDT in order
    }

    @SuppressWarnings("deprecation")
    private static String decodeURL(String key) {
        /*
         * decode URL Key, Reverted to old version,
         * on Android 6.0 it throws an error
         *  when you download the card price
         */
        return URLDecoder.decode(key);
    }

    protected Proxy getProxy() {
        if (type == 0) {
            return Proxy.NO_PROXY;
        }
        try {
            return new Proxy(TYPES[type], new InetSocketAddress(txtAddress.getText(), Integer.parseInt(txtPort.getText())));
        } catch (final Exception ex) {
            BugReporter.reportException(ex,
                    "Proxy connection could not be established!\nProxy address: %s\nProxy port: %s",
                    txtAddress.getText(), txtPort.getText());
        }
        return null;
    }

    public abstract String getTitle();
    protected abstract Map<String, String> getNeededFiles() throws UnsupportedEncodingException;

    protected static void addMissingItems(Map<String, String> list, String nameUrlFile, String dir) {
        addMissingItems(list, nameUrlFile, dir, false);
    }
    protected static void addMissingItems(Map<String, String> list, String nameUrlFile, String dir, boolean includeParent) {
        for (Pair<String, String> nameUrlPair : FileUtil.readNameUrlFile(nameUrlFile)) {
            File f = new File(includeParent? dir+FileUtil.getParent(nameUrlPair.getRight()) : dir , decodeURL(nameUrlPair.getLeft()));
            if (!f.exists()) {
                list.put(f.getAbsolutePath(), nameUrlPair.getRight());
            }
        }
    }

    protected static HashSet<String> retrieveManifestDirectory() {
        String manifestUrl = ForgeConstants.URL_PIC_DOWNLOAD;
        HashSet<String> existingSets = new HashSet<>();

        String response = HttpUtil.getURL(manifestUrl);

        if (response == null) return null;

        String[] strings = response.split("<a href=\"");
        
        // Use regex to find all directory paths and capture things using groups...
        Pattern pattern = Pattern.compile(">([A-Z0-9_]+)/<");
        Matcher matcher;
        
        for (String s : strings) {
            matcher = pattern.matcher(s);
            if (matcher.find()) {
                existingSets.add(matcher.group(1));
            }
        }

        return existingSets;
    }
}
