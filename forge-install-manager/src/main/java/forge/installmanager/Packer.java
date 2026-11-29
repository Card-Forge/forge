package forge.installmanager;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** Splits an unpacked release into one zip per pack plus manifest.json. */
public final class Packer {
    // 1980-01-01, the earliest time a zip entry can hold; a fixed time keeps archives identical across builds
    private static final long ENTRY_TIME = 315532800000L;

    private Packer() {
    }

    public static Manifest pack(Path releaseDir, Path outDir, String version) throws IOException {
        Map<String, List<String>> filesByPack = new LinkedHashMap<>();
        for (String id : ModuleLayout.PACK_IDS) {
            filesByPack.put(id, new ArrayList<>());
        }
        for (String file : listFiles(releaseDir)) {
            filesByPack.get(ModuleLayout.packFor(file)).add(file);
        }

        Files.createDirectories(outDir);
        Manifest manifest = new Manifest();
        manifest.version = version;
        for (ModuleLayout.ModuleInfo info : ModuleLayout.MODULES) {
            manifest.modules.add(Manifest.Module.of(info));
        }
        for (Map.Entry<String, List<String>> e : filesByPack.entrySet()) {
            if (e.getValue().isEmpty()) {
                continue;
            }
            Manifest.Pack pack = new Manifest.Pack();
            pack.id = e.getKey();
            pack.module = ModuleLayout.moduleOfPack(pack.id);
            pack.archive = "forge-pack-" + pack.id + ".zip";
            pack.files = e.getValue();
            Path archive = outDir.resolve(pack.archive);
            writeZip(releaseDir, pack.files, archive);
            pack.size = Files.size(archive);
            pack.sha256 = sha256(archive);
            manifest.packs.add(pack);
        }
        manifest.write(outDir.resolve(Manifest.FILE_NAME));
        return manifest;
    }

    /** Relative paths with '/' separators, sorted. */
    static List<String> listFiles(Path dir) throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(Files::isRegularFile)
                    .map(p -> dir.relativize(p).toString().replace('\\', '/'))
                    .sorted()
                    .toList();
        }
    }

    private static void writeZip(Path baseDir, List<String> files, Path archive) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            for (String file : files) {
                ZipEntry entry = new ZipEntry(file);
                entry.setTime(ENTRY_TIME);
                zip.putNextEntry(entry);
                Path source = baseDir.resolve(file);
                if (file.endsWith(".zip")) {
                    zip.write(normalisedZip(source));
                } else {
                    Files.copy(source, zip);
                }
                zip.closeEntry();
            }
        }
    }

    /**
     * A release zip such as cardsfolder.zip carries each file's modification time and the build machine's directory
     * order, so it differs on every build. Rewriting it with sorted entries and a fixed time keeps its module's hash stable.
     */
    static byte[] normalisedZip(Path zipFile) throws IOException {
        try (ZipFile in = new ZipFile(zipFile.toFile())) {
            List<? extends ZipEntry> entries = in.stream()
                    .filter(e -> !e.isDirectory())
                    .sorted(Comparator.comparing(ZipEntry::getName))
                    .toList();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ZipOutputStream out = new ZipOutputStream(bytes)) {
                for (ZipEntry e : entries) {
                    ZipEntry copy = new ZipEntry(e.getName());
                    copy.setTime(ENTRY_TIME);
                    out.putNextEntry(copy);
                    try (InputStream data = in.getInputStream(e)) {
                        data.transferTo(out);
                    }
                    out.closeEntry();
                }
            }
            return bytes.toByteArray();
        }
    }

    public static String sha256(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = new DigestInputStream(Files.newInputStream(file), digest)) {
                in.transferTo(OutputStream.nullOutputStream());
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
