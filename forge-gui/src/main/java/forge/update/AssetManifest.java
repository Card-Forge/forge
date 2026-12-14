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
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

// List of installable files, the module each belongs to, and where its bytes sit inside the published archives.
public final class AssetManifest {
    public static final String FILE_NAME = "assets.manifest.gz";
    public static final String MAIN_ARCHIVE = "assets.zip";
    private static final String HEADER_V1 = "forge-manifest\t1";
    private static final String HEADER = "forge-manifest\t2";
    private static final String LOOSE = "-";
    private static final Pattern ARCHIVE_NAME = Pattern.compile("[A-Za-z0-9._-]+");

    // archive is the published file that offset and length refer to; pack is the local zip holding this member, or null for a plain file.
    public record Entry(String archive, String pack, String module, String path, String sha256, long size, long offset, long length, int method) {
    }

    // requires is the id of a module this one needs, or null.
    public record Module(String id, String name, boolean required, boolean gui, String requires) {
    }

    private String version;
    private final Map<String, Module> modules = new LinkedHashMap<>();
    private final Map<String, Entry> files = new LinkedHashMap<>();
    private final Map<String, Map<String, Entry>> packs = new LinkedHashMap<>();

    AssetManifest(String version, List<Module> modules) {
        this.version = version;
        for (Module m : modules) {
            this.modules.put(m.id(), m);
        }
    }

    private AssetManifest() {
    }

    void add(Entry e) throws IOException {
        checkPath(e.path);
        if (!ARCHIVE_NAME.matcher(e.archive).matches() || e.archive.replace(".", "").isEmpty()
                || e.module.isEmpty() || e.module.indexOf('\t') >= 0) {
            throw new IOException("Bad manifest entry: " + e.path);
        }
        if (e.pack == null) {
            files.put(e.path, e);
            return;
        }
        checkPath(e.pack);
        packs.computeIfAbsent(e.pack, k -> new LinkedHashMap<>()).put(e.path, e);
    }

    // The release version, or null for a manifest written before versions were recorded.
    public String version() {
        return version;
    }

    public Map<String, Module> modules() {
        return Collections.unmodifiableMap(modules);
    }

    public Map<String, Entry> files() {
        return Collections.unmodifiableMap(files);
    }

    public Map<String, Map<String, Entry>> packs() {
        return Collections.unmodifiableMap(packs);
    }

    public List<Entry> entries() {
        List<Entry> result = new ArrayList<>(files.values());
        for (Map<String, Entry> members : packs.values()) {
            result.addAll(members.values());
        }
        return result;
    }

    // The entries that pass the filter, with every module definition kept.
    public AssetManifest only(Predicate<Entry> keep) {
        AssetManifest result = new AssetManifest(version, new ArrayList<>(modules.values()));
        for (Entry e : entries()) {
            if (!keep.test(e)) {
                continue;
            }
            // Already checked when this manifest was built.
            if (e.pack == null) {
                result.files.put(e.path, e);
            } else {
                result.packs.computeIfAbsent(e.pack, k -> new LinkedHashMap<>()).put(e.path, e);
            }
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
        List<Entry> all = entries();
        try (OutputStream out = new FileOutputStream(file);
                Writer writer = new OutputStreamWriter(new GZIPOutputStream(out), StandardCharsets.UTF_8)) {
            writer.write(HEADER + "\n");
            if (version != null) {
                writer.write("version\t" + version + "\n");
            }
            for (Module m : modules.values()) {
                writer.write("module\t" + m.id() + "\t" + (m.required() ? 1 : 0) + "\t" + (m.gui() ? 1 : 0) + "\t"
                        + (m.requires() == null ? LOOSE : m.requires()) + "\t" + m.name() + "\n");
            }
            for (Entry e : all) {
                writer.write(e.archive + "\t" + (e.pack == null ? LOOSE : e.pack) + "\t" + e.module + "\t" + e.sha256
                        + "\t" + e.size + "\t" + e.offset + "\t" + e.length + "\t" + e.method + "\t" + e.path + "\n");
            }
            // Trailer that lets a reader detect a truncated file.
            writer.write("end\t" + all.size() + "\n");
        }
    }

    public static AssetManifest read(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            return read(in);
        }
    }

    // Reads both formats; a version 1 manifest has no modules, so its files count as resources.
    public static AssetManifest read(InputStream in) throws IOException {
        AssetManifest manifest = new AssetManifest();
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(new GZIPInputStream(in), StandardCharsets.UTF_8));
        String header = reader.readLine();
        boolean v1 = HEADER_V1.equals(header);
        if (!v1 && !HEADER.equals(header)) {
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
                if (!v1 && p.length == 2 && p[0].equals("version")) {
                    manifest.version = p[1];
                    continue;
                }
                if (!v1 && p.length == 6 && p[0].equals("module")) {
                    manifest.modules.put(p[1], new Module(p[1], p[5], p[2].equals("1"), p[3].equals("1"),
                            LOOSE.equals(p[4]) ? null : p[4]));
                    continue;
                }
                if (v1 ? p.length != 7 : p.length != 9) {
                    throw new IOException("Bad manifest line: " + line);
                }
                // Version 1 lines lack the archive and module columns.
                String pack = LOOSE.equals(p[v1 ? 0 : 1]) ? null : p[v1 ? 0 : 1];
                String archive = v1 ? (pack == null ? MAIN_ARCHIVE : pack.substring(pack.lastIndexOf('/') + 1)) : p[0];
                String module = v1 ? ReleaseModules.RES : p[2];
                int hash = v1 ? 1 : 3;
                if (!p[hash].matches("[0-9a-f]{64}")) {
                    throw new IOException("Bad manifest line: " + line);
                }
                manifest.add(new Entry(archive, pack, module, p[hash + 5], p[hash], Long.parseLong(p[hash + 1]),
                        Long.parseLong(p[hash + 2]), Long.parseLong(p[hash + 3]), Integer.parseInt(p[hash + 4])));
            } catch (NumberFormatException e) {
                throw new IOException("Bad manifest line: " + line, e);
            }
            count++;
        }
        throw new IOException("Manifest is truncated");
    }
}
