package forge.installmanager;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Carries out an {@link UpdatePlan}. Nothing in the install folder changes until every archive has downloaded and
 * passed its checks, and the install record is written last, so an interrupted run is finished by running again.
 */
public final class Applier {
    public static final String STAGING_DIR = ".forge-install-manager-staging";

    public interface Progress {
        void status(String text);

        /** Bytes of the pack downloaded so far; its total is {@code pack.size}. */
        void bytes(Manifest.Pack pack, long done);
    }

    private final Path installDir;
    private final String baseUrl;
    private final Progress progress;

    public Applier(Path installDir, String baseUrl, Progress progress) {
        this.installDir = installDir.toAbsolutePath().normalize();
        this.baseUrl = baseUrl;
        this.progress = progress;
    }

    public void apply(UpdatePlan plan, Manifest remote) throws IOException {
        if (!Files.isWritable(installDir)) {
            throw new IOException("Cannot write to " + installDir);
        }
        for (String file : Packer.listFiles(installDir)) {
            if (file.endsWith(".part")) {
                Files.delete(installDir.resolve(file));
            }
        }
        Path staging = installDir.resolve(STAGING_DIR);
        Files.createDirectories(staging);

        for (Manifest.Pack m : plan.download()) {
            Path archive = staging.resolve(m.archive);
            download(new URL(baseUrl + m.archive), archive, m);
            if (!Packer.sha256(archive).equals(m.sha256)) {
                deleteTree(staging);
                throw new IOException("Downloaded files do not match the release. Try again in a few minutes.");
            }
            checkEntries(archive);
        }

        progress.status("Installing");
        for (String file : plan.delete()) {
            Path path = installDir.resolve(file);
            Files.deleteIfExists(path);
            deleteEmptyParents(path.getParent());
        }
        for (Manifest.Pack m : plan.download()) {
            extract(staging.resolve(m.archive));
        }

        remote.only(plan.wantedPacks()).write(installDir.resolve(Manifest.INSTALLED_FILE_NAME));
        deleteTree(staging);
        progress.status("Done");
    }

    private void download(URL url, Path target, Manifest.Pack pack) throws IOException {
        try (InputStream in = url.openStream(); OutputStream out = Files.newOutputStream(target)) {
            byte[] buffer = new byte[64 * 1024];
            long done = 0;
            int n;
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
                done += n;
                progress.bytes(pack, done);
            }
        }
    }

    private void checkEntries(Path archive) throws IOException {
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                resolveInside(entries.nextElement().getName());
            }
        }
    }

    private Path resolveInside(String entryName) throws IOException {
        Path target = installDir.resolve(entryName).normalize();
        if (!target.startsWith(installDir) || target.equals(installDir)) {
            throw new IOException("Archive entry outside the install folder: " + entryName);
        }
        return target;
    }

    private void extract(Path archive) throws IOException {
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                Path target = resolveInside(entry.getName());
                Files.createDirectories(target.getParent());
                // write beside the target and move it into place, so an interrupted run never leaves a half-written jar
                Path part = target.resolveSibling(target.getFileName() + ".part");
                try (InputStream in = zip.getInputStream(entry)) {
                    Files.copy(in, part, StandardCopyOption.REPLACE_EXISTING);
                }
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                // zip entries written by Java carry no permissions, so launchers lose their executable bit
                if (entry.getName().endsWith(".sh") || entry.getName().endsWith(".command")) {
                    target.toFile().setExecutable(true, false);
                }
            }
        }
    }

    private void deleteEmptyParents(Path dir) throws IOException {
        while (dir != null && !dir.equals(installDir) && dir.startsWith(installDir)) {
            try (Stream<Path> children = Files.list(dir)) {
                if (children.findAny().isPresent()) {
                    return;
                }
            }
            Files.delete(dir);
            dir = dir.getParent();
        }
    }

    private static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(p);
            }
        }
    }
}
