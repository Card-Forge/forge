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
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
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

    private static final int TIMEOUT_MS = 15_000;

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
    protected final Map<String, Failure> failures = Collections.synchronizedMap(new LinkedHashMap<>()); // local path -> why it was not saved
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

        int count = 0;
        int totalCount = files.size();

        for (Entry<String, String> kv : files.entrySet()) {
            boolean isJPG = true;
            boolean isLogged = false;
            boolean fullborder = false;
            if (cancel) {//stop prevent sleep
                GuiBase.getInterface().preventSystemSleep(false);
                break; }

            count++;
            Failure failure = Failure.OTHER;
            String url = kv.getValue();

            final String decodedKey = decodeURL(kv.getKey());
            final String filePath = new File(decodedKey).getPath();
            final String subLastIndex = filePath.contains("pics") ? "\\pics\\" : filePath.contains("skins") ? "\\"+FileUtil.getParent(filePath)+"\\" : "\\db\\";

            System.out.println(index + "/" + files.size() + " - .." + filePath.substring(filePath.lastIndexOf(subLastIndex)+1));

            try {
                final File base = fileDest.getParentFile();
                if (ScryfallRateLimiter.isApiUrl(url)) {
                    // Wait out an active cooldown rather than skipping -- this is a background,
                    // cancelable bulk run, so it's worth pausing to actually finish downloading
                    // instead of racing through the rest of a large queue in skip-only mode.
                    ScryfallRateLimiter.awaitCooldownCleared(() -> cancel, this::reportStatus);
                }
                if (!cancel && FileUtil.ensureDirectoryExists(base)) { //ensure destination directory exists
                    HttpURLConnection conn = openConnection(url, p);
                    // only allow redirections to consume Scryfall API
                    if (ScryfallRateLimiter.isApiUrl(url)) {
                        conn.setInstanceFollowRedirects(true);
                        ScryfallRateLimiter.acquire(url);
                    }
                    conn.connect();

                    //if .full file is not found try fullborder
                    if ((conn.getResponseCode() == HttpURLConnection.HTTP_NOT_FOUND) && (url.contains(".full.jpg")))
                    {
                        fullborder = true;
                        conn.disconnect();
                        url = TextUtil.fastReplace(url, ".full.jpg", ".fullborder.jpg");
                        conn = openConnection(url, p);
                        conn.connect();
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
                        conn = openConnection(TextUtil.fastReplace(url, ".fullborder.", ".full."), p);
                        conn.connect();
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
                        return false;
                    }
                }

                    switch (conn.getResponseCode()) {
                    case HttpURLConnection.HTTP_OK:
                        // moved into place once complete, so closing Forge mid-file leaves no cut-off image
                        final Path tmp = Paths.get(fileDest.getPath() + ".part");
                        try (InputStream inputStream = conn.getInputStream()) {
                            Files.copy(inputStream, tmp, StandardCopyOption.REPLACE_EXISTING);
                        }
                        Files.move(tmp, fileDest.toPath(), StandardCopyOption.REPLACE_EXISTING);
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
                        conn.disconnect();
                        System.out.println("  Connection failed for url: " + url);
                        break;
                    }
                    fos.close();
                    fos = null;
                    if (!isWholeDownload(tmpDest, fileDest.getName(), conn.getContentLengthLong())) {
                        throw new IOException("Not a whole image: " + fileDest.getName() + " (" + received + " bytes)");
                    }
                    Files.move(tmpDest.toPath(), fileDest.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    saved = true;
                    break;
                case HttpURLConnection.HTTP_NOT_FOUND:
                    conn.disconnect();
                    if(url.contains("/images/") && !isJPG && !isLogged)
                        System.out.println("File not found: .." + url.substring(url.lastIndexOf("/images/")+1));
                    break;
                case 429:
                    ScryfallRateLimiter.noteIfRateLimited(429, url, conn.getHeaderField("Retry-After"));
                    conn.disconnect();
                    break;
                default:
                    // a paced third-party host answers 503 when it wants to be left alone for a while
                    ScryfallRateLimiter.noteIfRateLimited(conn.getResponseCode(), url, conn.getHeaderField("Retry-After"));
                    conn.disconnect();
                    System.out.println("  Connection failed for url: " + url);
                    break;
                }
            } else if (!cancel) {
                System.out.println("  Can't create folder: " + base.getAbsolutePath());
            }
            catch (final ConnectException ce) {
                failure = Failure.NO_CONNECTION;
                System.out.println("  Connection refused for url: " + url);
            }
            if (tmpDest != null) {
                tmpDest.delete(); //only still there if the transfer failed
            }
            catch (final SocketException | SocketTimeoutException | UnknownHostException ex) {
                failure = Failure.NO_CONNECTION;
                Logger.error(ex, "Error downloading pictures");
            }
            catch (final FileNotFoundException fnfe) {
                String formatStr = "  Error - the LQ picture %s could not be found on the server. [%s] - %s";
                System.out.printf((formatStr) + "%n", fileDest.getName(), url, fnfe.getMessage());
            }
            final byte[] head = new byte[PNG_SIGNATURE.length];
            in.readFully(head);
            final boolean jpeg = head[0] == (byte) 0xFF && head[1] == (byte) 0xD8;
            if (!jpeg && !Arrays.equals(head, PNG_SIGNATURE)) {
                return false;
            }

            if (failure != null) {
                failures.put(kv.getKey(), failure);
            }
            update(count);
        }
        conn.connect();
        return conn;
    }

    private synchronized void finishItem(final boolean cardSkipped) {
        if (cardSkipped) {
            skipped++;
        }
        update(++completed); //posted while holding the lock so progress reaches the EDT in order
    }

    private static HttpURLConnection openConnection(String url, Proxy proxy) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection(proxy);
        // Scryfall asks for a descriptive User-Agent and rate-limits harder without one.
        conn.setRequestProperty("User-Agent", GuiBase.getInterface().getUserAgent());
        // don't allow redirections here -- they indicate 'file not found' on the server
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(TIMEOUT_MS);
        conn.setReadTimeout(TIMEOUT_MS);
        return conn;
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
