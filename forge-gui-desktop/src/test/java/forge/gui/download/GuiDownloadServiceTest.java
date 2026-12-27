package forge.gui.download;

import forge.gui.GuiBase;
import forge.gui.download.GuiDownloadService.Failure;
import forge.gui.interfaces.IButton;
import forge.gui.interfaces.IGuiBase;
import forge.gui.interfaces.IProgressBar;
import forge.gui.interfaces.ITextField;
import forge.util.ScryfallRateLimiter;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.stream.Stream;

/**
 * Exercises {@link GuiDownloadService#run()} against a socket server that answers like a flaky image host, offline:
 * transfers cut off with and without a Content-Length, and what the download leaves on disk afterwards. The server
 * is a raw socket rather than com.sun.net.httpserver because that one always declares a length or chunks the body,
 * and the case under test is a body that simply ends when the connection closes (HttpURLConnection reports that
 * as a normal end of stream, indistinguishable from a finished transfer).
 */
@Test(groups = {"UnitTest"}, timeOut = 60000)
public class GuiDownloadServiceTest {

    /** Stands in for the image that is installed before a download runs. */
    private static final byte[] OLD_IMAGE = "image that was already installed".getBytes(StandardCharsets.UTF_8);

    @FunctionalInterface
    private interface Reply {
        void send(OutputStream out) throws IOException;
    }

    private IGuiBase previousInterface;
    private ServerSocket serverSocket;
    private String baseUrl;
    private final Map<String, Reply> routes = new ConcurrentHashMap<>();
    private File dir;
    private GuiDownloadService lastService;

    @BeforeClass
    public void setUp() throws IOException {
        previousInterface = GuiBase.getInterface();
        GuiBase.setInterface(stub(IGuiBase.class, (name, args) -> {
            switch (name) {
            case "getUserAgent":
                return "ForgeTest";
            case "invokeInEdtNow":
            case "invokeInEdtLater":
            case "invokeInEdtAndWait":
                ((Runnable) args[0]).run(); // no event thread in a test: progress updates run where they are posted
                return null;
            default:
                return null;
            }
        }));

        serverSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        baseUrl = "http://127.0.0.1:" + serverSocket.getLocalPort();
        final Thread acceptor = new Thread(() -> {
            while (!serverSocket.isClosed()) {
                try {
                    final Socket socket = serverSocket.accept();
                    final Thread handler = new Thread(() -> answer(socket));
                    handler.setDaemon(true);
                    handler.start();
                } catch (IOException e) {
                    return; // server closed
                }
            }
        });
        acceptor.setDaemon(true);
        acceptor.start();
    }

    @AfterClass
    public void tearDown() throws IOException {
        serverSocket.close();
        GuiBase.setInterface(previousInterface);
    }

    @BeforeMethod
    public void createDir() throws IOException {
        routes.clear();
        dir = Files.createTempDirectory("guidownload").toFile();
    }

    @AfterMethod
    public void deleteDir() throws IOException {
        try (Stream<Path> paths = Files.walk(dir.toPath())) {
            paths.sorted(Comparator.reverseOrder()).map(Path::toFile).forEach(File::delete);
        }
    }

    private void answer(final Socket client) {
        try (Socket socket = client) {
            final BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1));
            final String requestLine = in.readLine(); // "GET /path HTTP/1.1"
            String header;
            do {
                header = in.readLine();
            } while (header != null && !header.isEmpty());
            final Reply reply = routes.getOrDefault(requestLine.split(" ")[1], NOT_FOUND);
            final OutputStream out = socket.getOutputStream();
            reply.send(out);
            out.flush();
        } catch (IOException | RuntimeException e) {
            // the client hung up: nothing to answer
        }
    }

    private static final Reply NOT_FOUND = out -> out.write(
            "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));

    private static Reply status(final int code) {
        return out -> out.write(("HTTP/1.1 " + code + " Status\r\nContent-Length: 0\r\nRetry-After: 1\r\n"
                + "Connection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
    }

    /** A 200 answer that ends when its body does; a negative declaredLength leaves out the Content-Length header. */
    private static Reply ok(final byte[] body, final long declaredLength) {
        return out -> {
            final String length = declaredLength >= 0 ? "Content-Length: " + declaredLength + "\r\n" : "";
            out.write(("HTTP/1.1 200 OK\r\n" + length + "Connection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            out.write(body);
        };
    }

    private String serve(final String path, final Reply reply) {
        routes.put(path, reply);
        return baseUrl + path;
    }

    private static byte[] image(final String format, final long seed) throws IOException {
        final Random random = new Random(seed); // noise, so that a cut anywhere lands inside the image data
        final BufferedImage image = new BufferedImage(96, 96, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setRGB(x, y, random.nextInt(0x1000000));
            }
        }
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, format, out);
        return out.toByteArray();
    }

    private static byte[] firstHalf(final byte[] image) {
        return Arrays.copyOf(image, image.length / 2);
    }

    @SuppressWarnings("unchecked")
    private static <T> T stub(final Class<T> type, final BiFunction<String, Object[], Object> handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            final Object result = handler.apply(method.getName(), args);
            if (result != null) {
                return result;
            }
            final Class<?> returned = method.getReturnType();
            if (returned == boolean.class) {
                return false;
            }
            if (returned == int.class) {
                return 0;
            }
            if (returned == long.class) {
                return 0L;
            }
            return returned == String.class ? "" : null;
        });
    }

    /** Runs a download of the given files (path to url) and returns the final progress text. */
    private String download(final Map<String, String> files, final int threads) throws InterruptedException {
        final AtomicReference<String> finalText = new AtomicReference<>("");
        final IProgressBar progressBar = stub(IProgressBar.class, (name, args) -> {
            if (name.equals("setDescription") && ((String) args[0]).contains("finished")) {
                finalText.set((String) args[0]);
            }
            return null;
        });
        final ITextField field = stub(ITextField.class, (name, args) -> null);
        final IButton button = stub(IButton.class, (name, args) -> null);
        final CountDownLatch ready = new CountDownLatch(1);

        final GuiDownloadService service = new GuiDownloadService() {
            @Override
            public String getTitle() {
                return "Test download";
            }

            @Override
            protected Map<String, String> getNeededFiles() {
                return files;
            }

            @Override
            protected int getThreadCount() {
                return threads;
            }
        };
        service.initialize(field, field, progressBar, button, () -> { }, ready::countDown, null);
        Assert.assertTrue(ready.await(10, TimeUnit.SECONDS), "the list of files was not assembled");
        service.run();
        lastService = service;
        return finalText.get();
    }

    private String download(final File dest, final String url) throws InterruptedException {
        final Map<String, String> files = new LinkedHashMap<>();
        files.put(dest.getAbsolutePath(), url);
        return download(files, 1);
    }

    private void assertNoTempFiles() {
        final String[] leftovers = dir.list((parent, name) -> name.endsWith(".tmp"));
        Assert.assertEquals(leftovers.length, 0, "temporary files left behind: " + Arrays.toString(leftovers));
    }

    private static void assertSkipped(final String finalText, final int skipped) {
        Assert.assertTrue(finalText.contains("Skipped " + skipped + " items"), "unexpected result: " + finalText);
    }

    @DataProvider(name = "formats")
    public Object[][] formats() {
        return new Object[][] {{"jpg"}, {"png"}};
    }

    /** Every cut-off transfer: (declares its length, image format). */
    @DataProvider(name = "interruptions")
    public Object[][] interruptions() {
        return new Object[][] {{true, "jpg"}, {true, "png"}, {false, "jpg"}, {false, "png"}};
    }

    @DataProvider(name = "lengths")
    public Object[][] lengths() {
        return new Object[][] {{true}, {false}};
    }

    @Test(dataProvider = "formats")
    public void wholeDownloadWithContentLength_isSaved(final String format) throws Exception {
        final byte[] image = image(format, 1);
        final File dest = new File(dir, "card." + format);

        final String result = download(dest, serve("/card." + format, ok(image, image.length)));

        Assert.assertEquals(Files.readAllBytes(dest.toPath()), image);
        assertNoTempFiles();
        assertSkipped(result, 0);
    }

    @Test(dataProvider = "formats")
    public void wholeDownloadWithoutContentLength_isSaved(final String format) throws Exception {
        final byte[] image = image(format, 1);
        final File dest = new File(dir, "card." + format);

        final String result = download(dest, serve("/card." + format, ok(image, -1)));

        Assert.assertEquals(Files.readAllBytes(dest.toPath()), image);
        assertNoTempFiles();
        assertSkipped(result, 0);
    }

    @Test(dataProvider = "lengths")
    public void wholeDownload_replacesExistingImage(final boolean declareLength) throws Exception {
        final byte[] image = image("jpg", 1);
        final File dest = new File(dir, "card.jpg");
        Files.write(dest.toPath(), OLD_IMAGE);

        final String result = download(dest, serve("/card.jpg", ok(image, declareLength ? image.length : -1)));

        Assert.assertEquals(Files.readAllBytes(dest.toPath()), image);
        assertNoTempFiles();
        assertSkipped(result, 0);
    }

    @Test(dataProvider = "interruptions")
    public void interruptedDownload_isNotSaved(final boolean declareLength, final String format) throws Exception {
        final byte[] image = image(format, 1);
        final File dest = new File(dir, "card." + format);

        final String result = download(dest, serve("/card." + format, ok(firstHalf(image), declareLength ? image.length : -1)));

        Assert.assertFalse(dest.exists(), "a cut-off transfer was installed as the image");
        assertNoTempFiles();
        assertSkipped(result, 1);
    }

    @Test(dataProvider = "interruptions")
    public void interruptedDownload_keepsExistingImage(final boolean declareLength, final String format) throws Exception {
        final byte[] image = image(format, 1);
        final File dest = new File(dir, "card." + format);
        Files.write(dest.toPath(), OLD_IMAGE);

        final String result = download(dest, serve("/card." + format, ok(firstHalf(image), declareLength ? image.length : -1)));

        Assert.assertEquals(Files.readAllBytes(dest.toPath()), OLD_IMAGE);
        assertNoTempFiles();
        assertSkipped(result, 1);
    }

    /** Answers that are no image, whether or not they declare a length: (body, declares its length, name of the image it was meant to be). */
    @DataProvider(name = "notImages")
    public Object[][] notImages() {
        final byte[] errorPage = "<html>Service unavailable</html>".getBytes(StandardCharsets.UTF_8);
        return new Object[][] {
            {errorPage, true, "card.jpg"}, {errorPage, false, "card.jpg"},
            {errorPage, true, "card.png"}, {errorPage, false, "card.png"},
            {new byte[0], true, "card.jpg"}, {new byte[0], false, "card.jpg"}
        };
    }

    @Test(dataProvider = "notImages")
    public void bodyThatIsNoImage_keepsExistingImage(final byte[] body, final boolean declareLength, final String name) throws Exception {
        final File dest = new File(dir, name);
        Files.write(dest.toPath(), OLD_IMAGE);

        final String result = download(dest, serve("/" + name, ok(body, declareLength ? body.length : -1)));

        Assert.assertEquals(Files.readAllBytes(dest.toPath()), OLD_IMAGE);
        assertNoTempFiles();
        assertSkipped(result, 1);
    }

    @Test(dataProvider = "notImages")
    public void bodyThatIsNoImage_isNotSaved(final byte[] body, final boolean declareLength, final String name) throws Exception {
        final File dest = new File(dir, name);

        final String result = download(dest, serve("/" + name, ok(body, declareLength ? body.length : -1)));

        Assert.assertFalse(dest.exists(), "an answer that is no image was installed as the image");
        assertNoTempFiles();
        assertSkipped(result, 1);
    }

    @Test
    public void jpegWithBytesAfterTheEndMarker_withContentLength_isSaved() throws Exception {
        final byte[] image = image("jpg", 1);
        final byte[] padded = Arrays.copyOf(image, image.length + 16); // the byte count already says it is whole
        final File dest = new File(dir, "card.jpg");

        final String result = download(dest, serve("/card.jpg", ok(padded, padded.length)));

        Assert.assertEquals(Files.readAllBytes(dest.toPath()), padded);
        assertNoTempFiles();
        assertSkipped(result, 0);
    }

    @Test(dataProvider = "lengths")
    public void pngBehindAJpgName_isSaved(final boolean declareLength) throws Exception {
        final byte[] image = image("png", 1);
        final File dest = new File(dir, "card.jpg");
        serve("/card.png", ok(image, declareLength ? image.length : -1)); // nothing at /card.jpg: the png retry finds this

        final String result = download(dest, baseUrl + "/card.jpg");

        Assert.assertEquals(Files.readAllBytes(dest.toPath()), image);
        assertNoTempFiles();
        assertSkipped(result, 0);
    }

    @Test
    public void fileThatIsNoImage_withoutContentLength_isSaved() throws Exception {
        final byte[] prices = "Lightning Bolt=0.5".getBytes(StandardCharsets.UTF_8);
        final File dest = new File(dir, "prices.txt");

        final String result = download(dest, serve("/prices.txt", ok(prices, -1)));

        Assert.assertEquals(Files.readAllBytes(dest.toPath()), prices);
        assertNoTempFiles();
        assertSkipped(result, 0);
    }

    /**
     * Files as they were received, for the check that the mobile on-demand fetcher shares with the bulk download:
     * (body, length the server promised or -1, name it is saved under, whether it is whole).
     */
    @DataProvider(name = "receivedFiles")
    public Object[][] receivedFiles() throws IOException {
        final byte[] jpg = image("jpg", 1);
        final byte[] png = image("png", 1);
        final byte[] errorPage = "<html>Service unavailable</html>".getBytes(StandardCharsets.UTF_8);
        return new Object[][] {
            {jpg, (long) jpg.length, "card.jpg", true}, {jpg, -1L, "card.jpg", true},
            {png, (long) png.length, "card.png", true}, {png, -1L, "card.png", true},
            {png, -1L, "card.jpg", true}, // a PNG answered for a .jpg is still an image
            {firstHalf(jpg), (long) jpg.length, "card.jpg", false}, {firstHalf(jpg), -1L, "card.jpg", false},
            {firstHalf(png), (long) png.length, "card.png", false}, {firstHalf(png), -1L, "card.png", false},
            {errorPage, (long) errorPage.length, "card.jpg", false}, {errorPage, -1L, "card.png", false},
            {new byte[0], 0L, "card.jpg", false},
            {errorPage, -1L, "prices.txt", true}, // no image to look at
            {errorPage, errorPage.length + 5L, "prices.txt", false} // but the promised length still counts
        };
    }

    @Test(dataProvider = "receivedFiles")
    public void isWholeDownload_decidesOnTheReceivedFile(final byte[] body, final long promised, final String name, final boolean whole) throws Exception {
        final File received = new File(dir, name + ".tmp");
        Files.write(received.toPath(), body);

        Assert.assertEquals(GuiDownloadService.isWholeDownload(received, name, promised), whole);
    }

    /** Why a file was not saved: (status the server answers, what the download reports). */
    @DataProvider(name = "failureKinds")
    public Object[][] failureKinds() {
        return new Object[][] {
            {404, Failure.NOT_FOUND}, {302, Failure.NOT_FOUND}, // a redirect is not followed, so it leads nowhere
            {429, Failure.RATE_LIMITED}, {500, Failure.SERVER_ERROR}, {403, Failure.OTHER}
        };
    }

    @Test(dataProvider = "failureKinds")
    public void unsavedFile_isReportedWithItsReason(final int status, final Failure expected) throws Exception {
        final File dest = new File(dir, "card.jpg");

        download(dest, serve("/card.jpg", status(status)));

        Assert.assertEquals(lastService.failures, Map.of(dest.getAbsolutePath(), expected));
        Assert.assertEquals(lastService.getFailureCount(), 1);
    }

    @Test
    public void unreachableServer_isReportedAsNoConnection() throws Exception {
        final String closed;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closed = "http://127.0.0.1:" + socket.getLocalPort(); // nobody listens here once the socket is closed
        }
        final File dest = new File(dir, "card.jpg");

        download(dest, closed + "/card.jpg");

        Assert.assertEquals(lastService.failures, Map.of(dest.getAbsolutePath(), Failure.NO_CONNECTION));
    }

    @Test
    public void cutOffTransfer_isReportedAsOther() throws Exception {
        final byte[] image = image("jpg", 1);
        final File dest = new File(dir, "card.jpg");

        download(dest, serve("/card.jpg", ok(firstHalf(image), image.length)));

        Assert.assertEquals(lastService.failures, Map.of(dest.getAbsolutePath(), Failure.OTHER));
    }

    @Test
    public void severalUrls_reportTheFailureOfTheLastOne() throws Exception {
        final File dest = new File(dir, "card.jpg");

        download(dest, serve("/first.jpg", status(500)) + GuiDownloadService.URL_SEPARATOR + serve("/second.jpg", status(404)));

        Assert.assertEquals(lastService.failures, Map.of(dest.getAbsolutePath(), Failure.NOT_FOUND));
    }

    @Test
    public void savedFile_isNoFailure() throws Exception {
        final byte[] image = image("jpg", 1);
        final File dest = new File(dir, "card.jpg");

        download(dest, serve("/card.jpg", ok(image, image.length)));

        Assert.assertTrue(dest.exists());
        Assert.assertTrue(lastService.failures.isEmpty());
        Assert.assertEquals(lastService.getFailureCount(), 0);
    }

    /** The launcher has no download dialog: it hands over a progress bar and waits for the download to end. */
    @Test
    public void runWithoutADialog_downloadsOnTheCallingThreadAndCountsTheFailures() throws Exception {
        final byte[] image = image("jpg", 1);
        final File saved = new File(dir, "saved.jpg");
        final File broken = new File(dir, "broken.jpg");
        final Map<String, String> files = new LinkedHashMap<>();
        files.put(saved.getAbsolutePath(), serve("/saved.jpg", ok(image, image.length)));
        files.put(broken.getAbsolutePath(), serve("/broken.jpg", status(500)));
        final AtomicInteger maximum = new AtomicInteger();
        final AtomicInteger value = new AtomicInteger();
        final IProgressBar progressBar = stub(IProgressBar.class, (name, args) -> {
            if (name.equals("setMaximum")) {
                maximum.set((Integer) args[0]);
            } else if (name.equals("setValue")) {
                value.set((Integer) args[0]);
            }
            return null;
        });
        final GuiDownloadService service = new GuiDownloadService() {
            @Override
            public String getTitle() {
                return "Test download";
            }

            @Override
            protected Map<String, String> getNeededFiles() {
                return files;
            }

            @Override
            protected int getThreadCount() {
                return 2;
            }
        };

        service.run(progressBar);

        Assert.assertTrue(saved.exists());
        Assert.assertFalse(broken.exists());
        Assert.assertEquals(maximum.get(), 2);
        Assert.assertEquals(value.get(), 2);
        Assert.assertEquals(service.failures, Map.of(broken.getAbsolutePath(), Failure.SERVER_ERROR));
        Assert.assertEquals(service.getFailureCount(), 1);
    }

    @Test
    public void parallelDownloads_reportEachFailureUnderItsOwnFile() throws Exception {
        final byte[] image = image("jpg", 1);
        final Map<String, String> files = new LinkedHashMap<>();
        final HashSet<String> broken = new HashSet<>();
        for (int i = 0; i < 24; i++) {
            final String path = new File(dir, "card" + i + ".jpg").getAbsolutePath();
            if (i % 3 == 0) {
                broken.add(path);
                files.put(path, serve("/card" + i + ".jpg", status(500)));
            } else {
                files.put(path, serve("/card" + i + ".jpg", ok(image, image.length)));
            }
        }

        download(files, 6);

        Assert.assertEquals(new HashSet<>(lastService.failures.keySet()), broken);
        Assert.assertEquals(new HashSet<>(lastService.failures.values()), new HashSet<>(Arrays.asList(Failure.SERVER_ERROR)));
        Assert.assertEquals(lastService.getFailureCount(), broken.size());
    }

    @Test
    public void notFound_keepsExistingImage() throws Exception {
        final File dest = new File(dir, "card.jpg");
        Files.write(dest.toPath(), OLD_IMAGE);

        final String result = download(dest, baseUrl + "/missing.jpg"); // nothing is served there, nor at the .png retry

        Assert.assertEquals(Files.readAllBytes(dest.toPath()), OLD_IMAGE);
        assertNoTempFiles();
        assertSkipped(result, 1);
    }

    @Test
    public void interruptedFirstUrl_fallsBackToTheNextUrl() throws Exception {
        final byte[] image = image("jpg", 1);
        final File dest = new File(dir, "card.jpg");
        final String cutOff = serve("/cut.jpg", ok(firstHalf(image), -1));
        final String whole = serve("/whole.jpg", ok(image, image.length));

        final String result = download(dest, cutOff + GuiDownloadService.URL_SEPARATOR + whole);

        Assert.assertEquals(Files.readAllBytes(dest.toPath()), image);
        assertNoTempFiles();
        assertSkipped(result, 0);
    }

    @Test
    public void parallelDownloads_installOnlyWholeImages() throws Exception {
        final int count = 12;
        final byte[][] images = new byte[count][];
        final Map<String, String> files = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            images[i] = image("jpg", i);
            final boolean cutOff = i % 2 == 1; // odd ones are cut off, alternately with and without a declared length
            final boolean declared = i % 4 < 2;
            final String url = serve("/card" + i + ".jpg", ok(cutOff ? firstHalf(images[i]) : images[i], declared ? images[i].length : -1));
            final File dest = new File(dir, "card" + i + ".jpg");
            if (cutOff && i % 4 == 1) {
                Files.write(dest.toPath(), OLD_IMAGE); // half of the failing ones have an image to protect
            }
            files.put(dest.getAbsolutePath(), url);
        }

        final String result = download(files, 8);

        for (int i = 0; i < count; i++) {
            final File dest = new File(dir, "card" + i + ".jpg");
            if (i % 2 == 0) {
                Assert.assertEquals(Files.readAllBytes(dest.toPath()), images[i], "image " + i);
            } else if (i % 4 == 1) {
                Assert.assertEquals(Files.readAllBytes(dest.toPath()), OLD_IMAGE, "existing image " + i);
            } else {
                Assert.assertFalse(dest.exists(), "cut-off image " + i + " was installed");
            }
        }
        assertNoTempFiles();
        assertSkipped(result, count / 2);
    }

    @DataProvider(name = "mobilePorts")
    public Object[][] mobilePorts() {
        return new Object[][] {{true, false}, {false, true}}; // Android, iOS
    }

    /** Runs the check as the given platform, then puts the real flags back. */
    private static void onPlatform(final boolean android, final boolean ios, final Runnable check) {
        final boolean wasAndroid = GuiBase.isAndroid();
        final boolean wasIOS = GuiBase.isIOS();
        GuiBase.setIsAndroid(android);
        GuiBase.setIsIOS(ios);
        try {
            check.run();
        } finally {
            GuiBase.setIsAndroid(wasAndroid);
            GuiBase.setIsIOS(wasIOS);
        }
    }

    @Test
    public void parallelDownloads_onDesktop() {
        onPlatform(false, false, () -> Assert.assertEquals(GuiDownloadService.parallelDownloads(), 20));
    }

    @Test(dataProvider = "mobilePorts")
    public void parallelDownloads_isLimitedOnMobile(final boolean android, final boolean ios) {
        onPlatform(android, ios, () -> {
            final int workers = GuiDownloadService.parallelDownloads();
            Assert.assertTrue(workers >= 4 && workers <= 6, "workers on a mobile port: " + workers);
        });
    }

    /** What the on-demand fetch of both platforms saves through; false for a transfer that dies halfway as well. */
    private boolean saveWholeDownload(final File dest, final String url) throws IOException {
        final URLConnection connection = new URL(url).openConnection();
        try {
            return GuiDownloadService.saveWholeDownload(connection, dest);
        } catch (final IOException e) {
            return false;
        }
    }

    @Test(dataProvider = "receivedFiles")
    public void saveWholeDownload_installsOnlyWholeFiles(final byte[] body, final long promised, final String name, final boolean whole) throws Exception {
        final File dest = new File(dir, name);
        Files.write(dest.toPath(), OLD_IMAGE);

        final boolean saved = saveWholeDownload(dest, serve("/" + name, ok(body, promised)));

        Assert.assertEquals(saved, whole);
        Assert.assertEquals(Files.readAllBytes(dest.toPath()), whole ? body : OLD_IMAGE);
        assertNoTempFiles();
    }

    @Test(dataProvider = "receivedFiles")
    public void saveWholeDownload_leavesNothingWhereThereWasNothing(final byte[] body, final long promised, final String name, final boolean whole) throws Exception {
        final File dest = new File(dir, name);

        final boolean saved = saveWholeDownload(dest, serve("/" + name, ok(body, promised)));

        Assert.assertEquals(saved, whole);
        Assert.assertEquals(dest.exists(), whole);
        assertNoTempFiles();
    }

    @Test
    public void cancelWhileWaitingOutACooldown_doesNotQueueForATurnOnTheHost() throws Exception {
        // a paced host of its own name: the other tests keep asking 127.0.0.1, which is not paced
        final String url = "http://localhost:" + serverSocket.getLocalPort() + "/card.jpg";
        ScryfallRateLimiter.paceHost(url);
        ScryfallRateLimiter.noteIfRateLimited(503, url, "5");
        ScryfallRateLimiter.acquire(url); // the host was just asked, so a turn on it is a second away
        final int workers = 8;
        final Map<String, String> files = new LinkedHashMap<>();
        for (int i = 0; i < workers; i++) {
            files.put(new File(dir, "card" + i + ".jpg").getAbsolutePath(), url);
        }
        final ITextField field = stub(ITextField.class, (name, args) -> null);
        final CountDownLatch ready = new CountDownLatch(1);
        final GuiDownloadService service = new GuiDownloadService() {
            @Override
            public String getTitle() {
                return "Test download";
            }

            @Override
            protected Map<String, String> getNeededFiles() {
                return files;
            }

            @Override
            protected int getThreadCount() {
                return workers;
            }
        };
        service.initialize(field, field, stub(IProgressBar.class, (name, args) -> null),
                stub(IButton.class, (name, args) -> null), () -> { }, ready::countDown, null);
        Assert.assertTrue(ready.await(10, TimeUnit.SECONDS), "the list of files was not assembled");

        final Thread canceller = new Thread(() -> {
            try {
                Thread.sleep(300);
            } catch (final InterruptedException e) {
                return;
            }
            service.setCancel(true);
        });
        canceller.start();
        final long start = System.nanoTime();
        service.run(); // every worker waits out the cooldown
        final long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        // taking a turn first would keep the 8 workers a second each, one after the other, behind the cancel
        Assert.assertTrue(elapsedMs < 4000, "the run took " + elapsedMs + " ms to end after the cancel");
        Assert.assertEquals(dir.list().length, 0, "something was downloaded");
    }
}
