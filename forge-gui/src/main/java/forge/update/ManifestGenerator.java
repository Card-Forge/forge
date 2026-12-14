package forge.update;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

// Build tool: ManifestGenerator <assets.zip> <output> [<local path of nested zip>=<that zip>]...
public final class ManifestGenerator {
    private ManifestGenerator() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length < 2) {
            throw new IllegalArgumentException("usage: ManifestGenerator assets.zip output [path=nested.zip]...");
        }
        AssetManifest manifest = new AssetManifest();
        String[] packPaths = new String[args.length - 2];
        for (int i = 2; i < args.length; i++) {
            int split = args[i].indexOf('=');
            packPaths[i - 2] = args[i].substring(0, split);
            addArchive(manifest, new File(args[i].substring(split + 1)), packPaths[i - 2], null);
        }
        addArchive(manifest, new File(args[0]), null, packPaths);
        manifest.write(new File(args[1]));
    }

    static void addArchive(AssetManifest manifest, File archive, String pack, String[] skip) throws IOException {
        try (RandomAccessFile raw = new RandomAccessFile(archive, "r"); ZipFile zip = new ZipFile(archive)) {
            // The end record is at the tail, followed by at most a 64KB comment.
            ByteBuffer tail = read(raw, Math.max(0, raw.length() - 65557), (int) Math.min(raw.length(), 65557));
            int end = tail.limit() - 22;
            while (end >= 0 && tail.getInt(end) != 0x06054b50) {
                end--;
            }
            if (end < 0) {
                throw new IOException("Not a zip file: " + archive);
            }
            int count = tail.getShort(end + 10) & 0xffff;
            long size = tail.getInt(end + 12) & 0xffffffffL;
            long start = tail.getInt(end + 16) & 0xffffffffL;
            if (count == 0xffff || start == 0xffffffffL) {
                throw new IOException("Zip64 archives are not supported: " + archive);
            }
            ByteBuffer directory = read(raw, start, (int) size);
            int at = 0;
            for (int i = 0; i < count; i++) {
                int method = directory.getShort(at + 10);
                long compressed = directory.getInt(at + 20) & 0xffffffffL;
                int nameLength = directory.getShort(at + 28) & 0xffff;
                long header = directory.getInt(at + 42) & 0xffffffffL;
                byte[] nameBytes = new byte[nameLength];
                directory.position(at + 46);
                directory.get(nameBytes);
                String name = new String(nameBytes, StandardCharsets.UTF_8);
                at += 46 + nameLength + (directory.getShort(at + 30) & 0xffff) + (directory.getShort(at + 32) & 0xffff);
                if (name.endsWith("/") || contains(skip, name)) {
                    continue;
                }
                // Data follows the local header, whose extra field can differ from the directory's.
                ByteBuffer local = read(raw, header, 30);
                long offset = header + 30 + (local.getShort(26) & 0xffff) + (local.getShort(28) & 0xffff);
                ZipEntry entry = zip.getEntry(name);
                if (entry == null) {
                    throw new IOException("Entry name is not UTF-8: " + name);
                }
                String hash;
                try (InputStream in = zip.getInputStream(entry)) {
                    hash = Hashes.copy(in, null);
                }
                manifest.add(new AssetManifest.Entry(pack, name, hash, entry.getSize(), offset, compressed, method));
            }
        }
    }

    private static boolean contains(String[] values, String value) {
        if (values != null) {
            for (String v : values) {
                if (v.equals(value)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static ByteBuffer read(RandomAccessFile file, long position, int length) throws IOException {
        byte[] data = new byte[length];
        file.seek(position);
        file.readFully(data);
        return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
    }
}
