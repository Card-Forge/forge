package forge.update;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

// List of installable files and where each one's bytes sit inside the published archives.
public final class AssetManifest {
    public static final String FILE_NAME = "assets.manifest.gz";
    public static final String MAIN_ARCHIVE = "assets.zip";
    private static final String HEADER = "forge-manifest\t1";
    private static final String LOOSE = "-";

    public static final class Entry {
        // Local zip that holds this member, or null for a plain file.
        public final String pack;
        public final String path, sha256;
        public final long size, offset, length;
        public final int method;

        Entry(String pack, String path, String sha256, long size, long offset, long length, int method) {
            this.pack = pack;
            this.path = path;
            this.sha256 = sha256;
            this.size = size;
            this.offset = offset;
            this.length = length;
            this.method = method;
        }

        // Name of the published archive that offset and length refer to.
        public String archive() {
            return pack == null ? MAIN_ARCHIVE : pack.substring(pack.lastIndexOf('/') + 1);
        }
    }

    private final Map<String, Entry> files = new LinkedHashMap<>();
    private final Map<String, Map<String, Entry>> packs = new LinkedHashMap<>();

    void add(Entry e) throws IOException {
        checkPath(e.path);
        if (e.pack == null) {
            files.put(e.path, e);
            return;
        }
        checkPath(e.pack);
        Map<String, Entry> members = packs.get(e.pack);
        if (members == null) {
            members = new LinkedHashMap<>();
            packs.put(e.pack, members);
        }
        members.put(e.path, e);
    }

    public Map<String, Entry> files() {
        return Collections.unmodifiableMap(files);
    }

    public Map<String, Map<String, Entry>> packs() {
        return Collections.unmodifiableMap(packs);
    }

    private List<Entry> all() {
        List<Entry> result = new ArrayList<>(files.values());
        for (Map<String, Entry> members : packs.values()) {
            result.addAll(members.values());
        }
        return result;
    }

    // Rejects anything that could write outside the install folder.
    private static void checkPath(String path) throws IOException {
        if (path.isEmpty() || path.startsWith("/") || path.contains("\\") || path.contains(":")
                || path.indexOf('\t') >= 0 || path.indexOf('\n') >= 0) {
            throw new IOException("Unsafe path in manifest: " + path);
        }
        for (String part : path.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                throw new IOException("Unsafe path in manifest: " + path);
            }
        }
    }

    public void write(File file) throws IOException {
        try (OutputStream out = new FileOutputStream(file);
                Writer writer = new OutputStreamWriter(new GZIPOutputStream(out), StandardCharsets.UTF_8)) {
            writer.write(HEADER + "\n");
            for (Entry e : all()) {
                writer.write((e.pack == null ? LOOSE : e.pack) + "\t" + e.sha256 + "\t" + e.size + "\t"
                        + e.offset + "\t" + e.length + "\t" + e.method + "\t" + e.path + "\n");
            }
            // Trailer that lets a reader detect a truncated file.
            writer.write("end\t" + all().size() + "\n");
        }
    }

    public static AssetManifest read(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            return read(in);
        }
    }

    public static AssetManifest read(InputStream in) throws IOException {
        AssetManifest manifest = new AssetManifest();
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(new GZIPInputStream(in), StandardCharsets.UTF_8));
        if (!HEADER.equals(reader.readLine())) {
            throw new IOException("Unsupported manifest format");
        }
        int count = 0;
        String line;
        while ((line = reader.readLine()) != null) {
            String[] p = line.split("\t", -1);
            try {
                if (p.length == 2 && p[0].equals("end") && Integer.parseInt(p[1]) == count) {
                    return manifest;
                }
                if (p.length != 7 || !p[1].matches("[0-9a-f]{64}")) {
                    throw new IOException("Bad manifest line: " + line);
                }
                manifest.add(new Entry(LOOSE.equals(p[0]) ? null : p[0], p[6], p[1], Long.parseLong(p[2]),
                        Long.parseLong(p[3]), Long.parseLong(p[4]), Integer.parseInt(p[5])));
            } catch (NumberFormatException e) {
                throw new IOException("Bad manifest line: " + line, e);
            }
            count++;
        }
        throw new IOException("Manifest is truncated");
    }
}
