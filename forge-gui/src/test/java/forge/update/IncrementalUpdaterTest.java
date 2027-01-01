package forge.update;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import com.sun.net.httpserver.HttpServer;

/** Publishes small archives over a local HTTP server and updates a temporary install from them. */
public class IncrementalUpdaterTest {
    private static final String PACK = "res/cardsfolder/cardsfolder.zip";

    private File work, server, install;
    private HttpServer http;
    private final List<String> requests = new ArrayList<>();
    private boolean ranges, corrupt;

    /** Starts a fresh server and empty install for each test. */
    @BeforeMethod
    public void setUp() throws IOException {
        work = Files.createTempDirectory("updater").toFile();
        server = new File(work, "server");
        install = new File(work, "install");
        server.mkdirs();
        install.mkdirs();
        requests.clear();
        ranges = true;
        corrupt = false;
        http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        http.createContext("/", exchange -> {
            String name = exchange.getRequestURI().getPath().substring(1);
            String range = exchange.getRequestHeaders().getFirst("Range");
            requests.add(name + (range == null ? "" : " " + range));
            if (!new File(server, name).isFile()) {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
                return;
            }
            byte[] data = Files.readAllBytes(new File(server, name).toPath());
            int status = 200;
            if (range != null && ranges) {
                String[] bounds = range.substring("bytes=".length()).split("-");
                int from = Integer.parseInt(bounds[0]);
                data = Arrays.copyOfRange(data, from, Integer.parseInt(bounds[1]) + 1);
                if (corrupt) {
                    Arrays.fill(data, (byte) 0);
                }
                exchange.getResponseHeaders().set("Content-Range", "bytes " + bounds[0] + "-" + bounds[1] + "/*");
                status = 206;
            }
            exchange.sendResponseHeaders(status, data.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(data);
            }
        });
        http.start();
    }

    /** Stops the server and removes temporary files. */
    @AfterMethod
    public void tearDown() throws IOException {
        http.stop(0);
        try (java.util.stream.Stream<java.nio.file.Path> paths = Files.walk(work.toPath())) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        }
    }

    /** A first install fetches everything, and a second check finds nothing to do. */
    @Test
    public void installsThenReportsUpToDate() throws IOException {
        publish(map("res/a.txt", "alpha", "res/sub/b.txt", "beta", "res/empty.txt", ""),
                map("a/card.txt", "one", "b/card.txt", "two"));
        update();

        assertFile("res/a.txt", "alpha");
        assertFile("res/sub/b.txt", "beta");
        assertFile("res/empty.txt", "");
        assertPack("a/card.txt", "one");
        Assert.assertTrue(plan().isUpToDate());
    }

    /** Only the changed file and changed card are downloaded; unchanged files are left alone. */
    @Test
    public void downloadsOnlyWhatChanged() throws IOException {
        publish(map("res/a.txt", "alpha", "res/b.txt", "beta"), map("a/card.txt", "one", "b/card.txt", "two"));
        update();
        Assert.assertTrue(new File(install, "res/b.txt").setLastModified(1000000));

        publish(map("res/a.txt", "ALPHA 2", "res/b.txt", "beta"), map("a/card.txt", "one", "b/card.txt", "TWO 2"));
        requests.clear();
        IncrementalUpdater.Plan plan = plan();
        Assert.assertEquals(plan.affectedPaths(), Arrays.asList("res/a.txt"));
        Assert.assertEquals(plan.downloadPaths(), Arrays.asList("res/a.txt", "cardsfolder.zip: b/card.txt"));
        updater().apply(plan, null);

        assertFile("res/a.txt", "ALPHA 2");
        assertPack("a/card.txt", "one");
        assertPack("b/card.txt", "TWO 2");
        Assert.assertEquals(new File(install, "res/b.txt").lastModified(), 1000000);
        Assert.assertEquals(requests.stream().filter(r -> r.contains("bytes=")).count(), 2);
    }

    /** One file comes back unpacked with a single range request, and is checked against its hash. */
    @Test
    public void downloadsOneFileWithoutInstalling() throws IOException {
        publish(map("res/a.txt", "alpha", "res/b.txt", "beta ".repeat(100)), map("a/card.txt", "one"));
        IncrementalUpdater updater = updater();
        AssetManifest.Entry entry = updater.fetchManifest().files().get("res/b.txt");
        HttpSource source = new HttpSource("http://127.0.0.1:" + http.getAddress().getPort() + "/", Proxy.NO_PROXY);
        requests.clear();

        Assert.assertEquals(new String(IncrementalUpdater.download(source, entry), StandardCharsets.UTF_8), "beta ".repeat(100));
        Assert.assertEquals(requests.size(), 1);

        AssetManifest.Entry wrongHash = new AssetManifest.Entry(entry.archive(), entry.pack(), entry.module(), entry.path(),
                "0".repeat(64), entry.size(), entry.offset(), entry.length(), entry.method());
        Assert.assertThrows(IOException.class, () -> IncrementalUpdater.download(source, wrongHash));
    }

    /** Removed files and cards are deleted, but files the updater never installed are kept. */
    @Test
    public void deletesObsoleteFilesOnly() throws IOException {
        publish(map("res/a.txt", "alpha", "res/old/gone.txt", "bye"), map("a/card.txt", "one", "b/card.txt", "two"));
        update();
        write("res/mine.txt", "user file");

        publish(map("res/a.txt", "alpha"), map("a/card.txt", "one"));
        update();

        Assert.assertFalse(new File(install, "res/old").exists());
        assertFile("res/mine.txt", "user file");
        try (ZipFile zip = new ZipFile(new File(install, PACK))) {
            Assert.assertEquals(zip.size(), 1);
        }
    }

    /** Upgrading a full-zip install keeps matching files and prunes stale ones under res only. */
    @Test
    public void adoptsExistingInstall() throws IOException {
        write("res/a.txt", "alpha");
        write("res/stale.txt", "old release");
        write("notes.txt", "outside res");
        publish(map("res/a.txt", "alpha", "res/b.txt", "beta"), map("a/card.txt", "one"));

        IncrementalUpdater.Plan plan = plan();
        Assert.assertEquals(plan.affectedPaths(), Arrays.asList("res/stale.txt", "res/b.txt"));
        updater().apply(plan, null);

        Assert.assertFalse(new File(install, "res/stale.txt").exists());
        assertFile("notes.txt", "outside res");
    }

    /** Folder entries in an existing nested zip do not force a rebuild. */
    @Test
    public void ignoresFolderEntriesWhenAdopting() throws IOException {
        publish(map("res/a.txt", "alpha"), map("a/card.txt", "one"));
        write("res/a.txt", "alpha");
        new File(install, PACK).getParentFile().mkdirs();
        zip(new File(install, PACK), map("a/", "", "a/card.txt", "one"));

        Assert.assertTrue(plan().isUpToDate());
    }

    /** A failed checksum leaves the installed files untouched, and a retry succeeds. */
    @Test
    public void corruptDownloadChangesNothing() throws IOException {
        publish(map("res/a.txt", "alpha"), map("a/card.txt", "one"));
        update();
        publish(map("res/a.txt", "changed"), map("a/card.txt", "changed card"));

        corrupt = true;
        Assert.assertThrows(IOException.class, this::update);
        assertFile("res/a.txt", "alpha");
        assertPack("a/card.txt", "one");
        Assert.assertFalse(updater().wasInterrupted());

        corrupt = false;
        update();
        assertFile("res/a.txt", "changed");
    }

    /** An apply that stops part way is flagged and completed by the next run. */
    @Test
    public void recoversFromInterruptedApply() throws IOException {
        publish(map("res/a.txt", "alpha", "res/b.txt", "beta"), map("a/card.txt", "one"));
        update();
        publish(map("res/a.txt", "a2", "res/b.txt", "b2"), map("a/card.txt", "one"));

        IncrementalUpdater.Plan plan = plan();
        Assert.assertThrows(IllegalStateException.class, () -> updater().apply(plan, (stage, done, total) -> {
            if (stage.equals("Installing files") && done == 2) {
                throw new IllegalStateException("app killed");
            }
        }));
        Assert.assertTrue(updater().wasInterrupted());

        requests.clear();
        update();
        assertFile("res/a.txt", "a2");
        assertFile("res/b.txt", "b2");
        Assert.assertFalse(updater().wasInterrupted());
        // The verified download was still in staging.
        Assert.assertEquals(requests, Arrays.asList(AssetManifest.FILE_NAME));
    }

    /** A server without range support is reported so the caller can fall back. */
    @Test
    public void reportsMissingRangeSupport() throws IOException {
        publish(map("res/a.txt", "alpha"), map("a/card.txt", "one"));
        ranges = false;
        Assert.assertThrows(HttpSource.RangeNotSupportedException.class, this::update);
    }

    /** A missing archive is reported so the caller can fall back, and nothing is changed. */
    @Test
    public void reportsMissingArchive() throws IOException {
        publish(map("res/a.txt", "alpha"), map("a/card.txt", "one"));
        Assert.assertTrue(new File(server, "cardsfolder.zip").delete());

        Assert.assertThrows(HttpSource.RangeNotSupportedException.class, this::update);
        Assert.assertFalse(new File(install, "res/a.txt").exists());
        Assert.assertFalse(updater().wasInterrupted());
    }

    /** A manifest cannot name files outside the install folder. */
    @Test
    public void rejectsUnsafePaths() throws IOException {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (OutputStream out = new GZIPOutputStream(bytes)) {
            out.write(("forge-manifest\t1\n-\t" + String.join("", java.util.Collections.nCopies(64, "0"))
                    + "\t1\t0\t1\t0\t../escape\nend\t1\n").getBytes(StandardCharsets.UTF_8));
        }
        Assert.assertThrows(IOException.class,
                () -> AssetManifest.read(new ByteArrayInputStream(bytes.toByteArray())));
    }

    /** A manifest from before modules existed still reads, with every file counted as a resource. */
    @Test
    public void readsVersionOneManifest() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        String hash = String.join("", Collections.nCopies(64, "0"));
        try (OutputStream out = new GZIPOutputStream(bytes)) {
            out.write(("forge-manifest\t1\n-\t" + hash + "\t1\t0\t1\t0\tres/a.txt\n"
                    + PACK + "\t" + hash + "\t1\t0\t1\t0\ta/card.txt\nend\t2\n").getBytes(StandardCharsets.UTF_8));
        }
        AssetManifest manifest = AssetManifest.read(new ByteArrayInputStream(bytes.toByteArray()));
        AssetManifest.Entry file = manifest.files().get("res/a.txt");
        AssetManifest.Entry card = manifest.packs().get(PACK).get("a/card.txt");
        Assert.assertEquals(file.archive(), AssetManifest.MAIN_ARCHIVE);
        Assert.assertEquals(card.archive(), "cardsfolder.zip");
        Assert.assertEquals(file.module(), ReleaseModules.RES);
    }

    /** A desktop install fetches only the chosen modules, from both archives, and drops a module it no longer wants. */
    @Test
    public void installsOnlyTheChosenModules() throws IOException {
        publishDesktop(map("res/a.txt", "alpha", "res/adventure/p/map.txt", "plane"),
                map("forge-gui-desktop-1.jar", "desktop", "forge-adventure.sh", "adventure"));
        updateModules(ReleaseModules.RES, ReleaseModules.DESKTOP);
        assertFile("res/a.txt", "alpha");
        assertFile("forge-gui-desktop-1.jar", "desktop");
        Assert.assertFalse(new File(install, "res/adventure/p/map.txt").exists());
        Assert.assertFalse(new File(install, "forge-adventure.sh").exists());

        updateModules(ReleaseModules.RES, ReleaseModules.MOBILE);
        assertFile("res/adventure/p/map.txt", "plane");
        assertFile("forge-adventure.sh", "adventure");
        Assert.assertFalse(new File(install, "forge-gui-desktop-1.jar").exists());
    }

    /** Only a change to a module the install holds makes the release count as newer. */
    @Test
    public void releaseDiffersOnlyInInstalledModules() throws IOException {
        publishDesktop(map("res/a.txt", "alpha"), map("forge-gui-desktop-1.jar", "desktop", "forge-adventure.sh", "adventure"));
        updateModules(ReleaseModules.RES, ReleaseModules.DESKTOP);
        AssetManifest installed = IncrementalUpdater.installed(install);
        Assert.assertFalse(ReleaseModules.differs(updater().fetchManifest(), installed));

        publishDesktop(map("res/a.txt", "alpha"), map("forge-gui-desktop-1.jar", "desktop", "forge-adventure.sh", "changed"));
        Assert.assertFalse(ReleaseModules.differs(updater().fetchManifest(), installed));

        publishDesktop(map("res/a.txt", "alpha2"), map("forge-gui-desktop-1.jar", "desktop", "forge-adventure.sh", "changed"));
        Assert.assertTrue(ReleaseModules.differs(updater().fetchManifest(), installed));
    }

    private IncrementalUpdater updater() {
        String url = "http://127.0.0.1:" + http.getAddress().getPort() + "/";
        return new IncrementalUpdater(install, new HttpSource(url, Proxy.NO_PROXY), path -> path.startsWith("res/"));
    }

    private IncrementalUpdater.Plan plan() throws IOException {
        IncrementalUpdater updater = updater();
        return updater.plan(updater.fetchManifest(), true, null);
    }

    private void update() throws IOException {
        updater().apply(plan(), null);
    }

    private void updateModules(String... modules) throws IOException {
        List<String> wanted = Arrays.asList(modules);
        IncrementalUpdater updater = updater();
        updater.apply(updater.plan(updater.fetchManifest().only(e -> wanted.contains(e.module())), true, null), null);
    }

    // Builds the resources and clients archives and their one manifest, as a desktop release does.
    private void publishDesktop(Map<String, String> resources, Map<String, String> clients) throws IOException {
        File assets = new File(server, AssetManifest.MAIN_ARCHIVE);
        File clientsZip = new File(server, ReleaseModules.CLIENTS_ARCHIVE);
        zip(assets, resources);
        zip(clientsZip, clients);
        ManifestGenerator.main(new String[] {new File(server, AssetManifest.FILE_NAME).getPath(), "1.0",
                assets.getPath(), clientsZip.getPath()});
    }

    // Builds the three published files the same way the Android build does.
    private void publish(Map<String, String> files, Map<String, String> cards) throws IOException {
        File pack = new File(server, "cardsfolder.zip");
        zip(pack, cards);
        File assets = new File(server, AssetManifest.MAIN_ARCHIVE);
        Map<String, String> all = new LinkedHashMap<>(files);
        all.put(PACK, "placeholder for the nested zip");
        zip(assets, all);
        ManifestGenerator.main(new String[] {new File(server, AssetManifest.FILE_NAME).getPath(), "1.0",
                assets.getPath(), PACK + "=" + pack.getPath()});
    }

    private static void zip(File file, Map<String, String> entries) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(file))) {
            for (Map.Entry<String, String> e : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(e.getKey()));
                out.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
    }

    private static Map<String, String> map(String... pairs) {
        Map<String, String> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            result.put(pairs[i], pairs[i + 1]);
        }
        return result;
    }

    private void write(String path, String content) throws IOException {
        File file = new File(install, path);
        file.getParentFile().mkdirs();
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
    }

    private void assertFile(String path, String content) throws IOException {
        Assert.assertEquals(new String(Files.readAllBytes(new File(install, path).toPath()),
                StandardCharsets.UTF_8), content);
    }

    private void assertPack(String name, String content) throws IOException {
        try (ZipFile zip = new ZipFile(new File(install, PACK));
                InputStream in = zip.getInputStream(zip.getEntry(name))) {
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            Hashes.copy(in, bytes);
            Assert.assertEquals(new String(bytes.toByteArray(), StandardCharsets.UTF_8), content);
        }
    }
}
