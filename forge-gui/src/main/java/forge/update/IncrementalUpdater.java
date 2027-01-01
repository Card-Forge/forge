package forge.update;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.LongConsumer;
import java.util.function.Predicate;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

// Brings an install folder up to date: compare, download to staging, verify, apply, record.
public final class IncrementalUpdater {
    public interface Progress {
        void report(String stage, long done, long total);

        default boolean isCancelled() {
            return false;
        }
    }

    public static final class Plan {
        private final AssetManifest target;
        private final Map<String, AssetManifest.Entry> downloads = new LinkedHashMap<>();
        private final List<AssetManifest.Entry> changedFiles = new ArrayList<>();
        private final List<String> changedPacks = new ArrayList<>();
        private final List<String> obsolete = new ArrayList<>();
        private final List<String> downloadPaths = new ArrayList<>();

        private Plan(AssetManifest target) {
            this.target = target;
        }

        public long downloadSize() {
            long total = 0;
            for (AssetManifest.Entry e : downloads.values()) {
                total += e.length();
            }
            return total;
        }

        // Every file that will be fetched, including entries inside nested zips.
        public List<String> downloadPaths() {
            return Collections.unmodifiableList(downloadPaths);
        }

        public boolean isUpToDate() {
            return changedFiles.isEmpty() && changedPacks.isEmpty() && obsolete.isEmpty();
        }

        // Paths of plain files that will be replaced or removed.
        public List<String> affectedPaths() {
            List<String> result = new ArrayList<>(obsolete);
            for (AssetManifest.Entry e : changedFiles) {
                result.add(e.path());
            }
            return result;
        }
    }

    private static final int MAX_GAP = 64 * 1024;
    private static final long MAX_REQUEST = 16 * 1024 * 1024;
    private static final int ATTEMPTS = 3;
    private static final int READ_CHUNK = 64 * 1024;

    public static final String STATE_DIR = ".update";

    private final File root, state, staging, installedFile, applyingFile;
    private final RemoteSource source;
    private final Predicate<String> owned;

    // owned picks the unlisted files the first update may delete; a folder is searched only if it accepts the folder's path plus "/".
    public IncrementalUpdater(File root, RemoteSource source, Predicate<String> owned) {
        this.root = root;
        this.source = source;
        this.owned = owned;
        state = new File(root, STATE_DIR);
        staging = new File(state, "staging");
        installedFile = recordFile(root);
        applyingFile = new File(state, "applying.manifest.gz");
    }

    // What the last finished update installed in root, or null if no update has.
    public static AssetManifest installed(File root) {
        return readQuietly(recordFile(root));
    }

    public static File recordFile(File root) {
        return new File(new File(root, STATE_DIR), "installed.manifest.gz");
    }

    // True if an earlier apply stopped part way, so the install may be mixed.
    public boolean wasInterrupted() {
        return applyingFile.exists();
    }

    // Call after something else rewrote the install, such as a full download.
    public void forget() {
        installedFile.delete();
        applyingFile.delete();
        deleteTree(staging);
    }

    public AssetManifest fetchManifest() throws IOException {
        try (InputStream in = source.open(AssetManifest.FILE_NAME)) {
            return AssetManifest.read(in);
        }
    }

    public Plan plan(AssetManifest target, boolean allowDeletion, Progress progress) throws IOException {
        Plan plan = new Plan(target);
        AssetManifest installed = readQuietly(installedFile);
        AssetManifest applying = readQuietly(applyingFile);
        // Recorded hashes are only trusted if the last apply finished; otherwise re-hash.
        AssetManifest trusted = applyingFile.exists() ? null : installed;

        Set<String> obsolete = new HashSet<>();
        if (allowDeletion) {
            if (installed == null) {
                listFiles(root, "", obsolete);
            } else {
                obsolete.addAll(installed.files().keySet());
            }
            if (applying != null) {
                obsolete.addAll(applying.files().keySet());
            }
            obsolete.removeAll(target.files().keySet());
            obsolete.removeAll(target.packs().keySet());
        }
        // On case-insensitive storage a removed name can be the same file as a new one.
        Set<String> obsoleteFolded = new HashSet<>();
        for (String path : obsolete) {
            obsoleteFolded.add(path.toLowerCase(Locale.ROOT));
            if (new File(root, path).isFile()) {
                plan.obsolete.add(path);
            }
        }

        int done = 0;
        int total = target.files().size();
        for (Map<String, AssetManifest.Entry> members : target.packs().values()) {
            total += members.size();
        }
        for (AssetManifest.Entry e : target.files().values()) {
            report(progress, "Checking files", ++done, total);
            File file = new File(root, e.path());
            boolean same = !obsoleteFolded.contains(e.path().toLowerCase(Locale.ROOT))
                    && file.isFile() && file.length() == e.size();
            if (same) {
                AssetManifest.Entry old = trusted == null ? null : trusted.files().get(e.path());
                same = e.sha256().equals(old == null ? Hashes.of(file) : old.sha256());
            }
            if (!same) {
                plan.changedFiles.add(e);
                plan.downloadPaths.add(e.path());
                plan.downloads.put(e.sha256(), e);
            }
        }
        for (Map.Entry<String, Map<String, AssetManifest.Entry>> pack : target.packs().entrySet()) {
            Map<String, AssetManifest.Entry> old = trusted == null ? null : trusted.packs().get(pack.getKey());
            boolean changed = false;
            try (ZipFile zip = openQuietly(new File(root, pack.getKey()))) {
                changed = zip == null || (old == null ? fileCount(zip) != pack.getValue().size()
                        : !old.keySet().equals(pack.getValue().keySet()));
                for (AssetManifest.Entry e : pack.getValue().values()) {
                    report(progress, "Checking files", ++done, total);
                    ZipEntry local = zip == null ? null : zip.getEntry(e.path());
                    boolean same = local != null && local.getSize() == e.size();
                    if (same) {
                        AssetManifest.Entry recorded = old == null ? null : old.get(e.path());
                        if (recorded != null) {
                            same = e.sha256().equals(recorded.sha256());
                        } else {
                            try (InputStream in = zip.getInputStream(local)) {
                                same = e.sha256().equals(Hashes.copy(in, null));
                            }
                        }
                    }
                    if (!same) {
                        changed = true;
                        plan.downloads.put(e.sha256(), e);
                        String zipName = pack.getKey().substring(pack.getKey().lastIndexOf('/') + 1);
                        plan.downloadPaths.add(zipName + ": " + e.path());
                    }
                }
            }
            if (changed) {
                plan.changedPacks.add(pack.getKey());
            }
        }
        // Record what is already installed so the next check is quick.
        if (plan.isUpToDate()) {
            record(target);
        }
        return plan;
    }

    public void apply(Plan plan, Progress progress) throws IOException {
        if (plan.isUpToDate()) {
            return;
        }
        download(plan, progress);
        mkdirs(state);
        // From here until record() the install is marked as in progress.
        plan.target.write(applyingFile);

        // Deletions go first so renames that differ only by case, or file to folder, work.
        for (String path : plan.obsolete) {
            File file = new File(root, path);
            if (!file.delete() && file.exists()) {
                throw new IOException("Could not delete " + path);
            }
            for (File dir = file.getParentFile(); dir != null && !dir.equals(root) && dir.delete();) {
                dir = dir.getParentFile();
            }
        }
        for (String pack : plan.changedPacks) {
            rebuild(pack, plan, progress);
        }
        Map<String, Integer> uses = new HashMap<>();
        for (AssetManifest.Entry e : plan.changedFiles) {
            Integer count = uses.get(e.sha256());
            uses.put(e.sha256(), count == null ? 1 : count + 1);
        }
        int done = 0;
        for (AssetManifest.Entry e : plan.changedFiles) {
            report(progress, "Installing files", ++done, plan.changedFiles.size());
            File blob = new File(staging, e.sha256());
            File file = new File(root, e.path());
            mkdirs(file.getParentFile());
            int left = uses.get(e.sha256()) - 1;
            uses.put(e.sha256(), left);
            if (left > 0) {
                File copy = new File(staging, e.sha256() + ".copy");
                try (InputStream in = new FileInputStream(blob); OutputStream out = new FileOutputStream(copy)) {
                    Hashes.copy(in, out);
                }
                blob = copy;
            }
            replace(blob, file);
            // Zip entries carry no permissions, so launchers would lose their executable bit.
            if (e.path().endsWith(".sh") || e.path().endsWith(".command")) {
                file.setExecutable(true, false);
            }
        }
        record(plan.target);
    }

    private void record(AssetManifest target) throws IOException {
        mkdirs(state);
        File temp = new File(state, "installed.tmp");
        target.write(temp);
        replace(temp, installedFile);
        applyingFile.delete();
        deleteTree(staging);
    }

    // Fetches every missing blob into staging; finished blobs survive a failed or cancelled run.
    private void download(Plan plan, Progress progress) throws IOException {
        mkdirs(staging);
        Map<String, List<AssetManifest.Entry>> byArchive = new LinkedHashMap<>();
        long total = plan.downloadSize();
        long[] done = {0};
        for (AssetManifest.Entry e : plan.downloads.values()) {
            if (new File(staging, e.sha256()).isFile()) {
                done[0] += e.length();
                continue;
            }
            List<AssetManifest.Entry> list = byArchive.get(e.archive());
            if (list == null) {
                list = new ArrayList<>();
                byArchive.put(e.archive(), list);
            }
            list.add(e);
        }
        for (Map.Entry<String, List<AssetManifest.Entry>> archive : byArchive.entrySet()) {
            List<AssetManifest.Entry> list = archive.getValue();
            Collections.sort(list, Comparator.comparingLong(e -> e.offset()));
            int first = 0;
            while (first < list.size()) {
                // Neighbouring entries share one request.
                long start = list.get(first).offset();
                long end = start + list.get(first).length();
                int next = first + 1;
                while (next < list.size() && list.get(next).offset() - end <= MAX_GAP
                        && list.get(next).offset() + list.get(next).length() - start <= MAX_REQUEST) {
                    end = list.get(next).offset() + list.get(next).length();
                    next++;
                }
                fetch(archive.getKey(), list.subList(first, next), progress, done, total);
                first = next;
            }
        }
    }

    private void fetch(String archive, List<AssetManifest.Entry> entries, Progress progress,
            long[] done, long total) throws IOException {
        int index = 0;
        int failures = 0;
        while (index < entries.size()) {
            long position = entries.get(index).offset();
            AssetManifest.Entry last = entries.get(entries.size() - 1);
            long length = last.offset() + last.length() - position;
            // Empty files need no request.
            try (InputStream in = length == 0 ? null : source.openRange(archive, position, length)) {
                while (index < entries.size()) {
                    AssetManifest.Entry e = entries.get(index);
                    checkCancelled(progress);
                    skip(in, e.offset() - position);
                    long before = done[0];
                    stage(e, readFully(in, e.length(), progress, read -> report(progress, "Downloading", before + read, total)));
                    position = e.offset() + e.length();
                    done[0] += e.length();
                    index++;
                }
            } catch (HttpSource.RangeNotSupportedException e) {
                throw e;
            } catch (IOException e) {
                checkCancelled(progress);
                if (++failures >= ATTEMPTS) {
                    throw e;
                }
            }
        }
    }

    // Decompresses one archive entry into staging and checks it against the manifest.
    private void stage(AssetManifest.Entry e, byte[] data) throws IOException {
        File part = new File(staging, e.sha256() + ".part");
        String hash;
        try (OutputStream out = new FileOutputStream(part)) {
            hash = unpack(e, data, out);
        }
        if (!hash.equals(e.sha256()) || part.length() != e.size()) {
            part.delete();
            throw new IOException("Checksum mismatch for " + e.path());
        }
        replace(part, new File(staging, e.sha256()));
    }

    /** One file of a release, checked against the manifest but not installed. */
    public static byte[] download(RemoteSource source, AssetManifest.Entry e) throws IOException {
        byte[] data;
        try (InputStream in = source.openRange(e.archive(), e.offset(), e.length())) {
            data = readFully(in, e.length(), null, read -> { });
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!unpack(e, data, out).equals(e.sha256()) || out.size() != e.size()) {
            throw new IOException("Checksum mismatch for " + e.path());
        }
        return out.toByteArray();
    }

    /** Writes an archive entry's bytes, decompressed, to out and returns their hash. */
    private static String unpack(AssetManifest.Entry e, byte[] data, OutputStream out) throws IOException {
        Inflater inflater = new Inflater(true);
        try {
            InputStream in = new ByteArrayInputStream(data);
            if (e.method() == ZipEntry.DEFLATED) {
                in = new InflaterInputStream(in, inflater);
            } else if (e.method() != ZipEntry.STORED) {
                throw new IOException("Unsupported compression for " + e.path());
            }
            return Hashes.copy(in, out);
        } finally {
            inflater.end();
        }
    }

    // Writes a new nested zip from unchanged local members and staged downloads.
    private void rebuild(String pack, Plan plan, Progress progress) throws IOException {
        File current = new File(root, pack);
        File rebuilt = new File(staging, "pack.tmp");
        Map<String, AssetManifest.Entry> members = plan.target.packs().get(pack);
        try (ZipFile old = openQuietly(current);
                ZipOutputStream out = new ZipOutputStream(new FileOutputStream(rebuilt))) {
            out.setLevel(Deflater.BEST_SPEED);
            int done = 0;
            for (AssetManifest.Entry e : members.values()) {
                report(progress, "Rebuilding " + e.archive(), ++done, members.size());
                File blob = new File(staging, e.sha256());
                ZipEntry local = old == null || blob.isFile() ? null : old.getEntry(e.path());
                out.putNextEntry(new ZipEntry(e.path()));
                try (InputStream in = local == null ? new FileInputStream(blob) : old.getInputStream(local)) {
                    if (!e.sha256().equals(Hashes.copy(in, out))) {
                        throw new IOException("Checksum mismatch for " + e.path());
                    }
                }
                out.closeEntry();
            }
        }
        mkdirs(current.getParentFile());
        replace(rebuilt, current);
    }

    private static void replace(File from, File to) throws IOException {
        // Windows will not rename onto an existing file, hence the second try.
        if (!from.renameTo(to) && !(to.delete() && from.renameTo(to))) {
            throw new IOException("Could not write " + to);
        }
    }

    private static void mkdirs(File dir) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("Could not create " + dir);
        }
    }

    private static void skip(InputStream in, long count) throws IOException {
        if (count > 0) {
            readFully(in, count, null, read -> { });
        }
    }

    /** Reads in chunks and passes the bytes read so far after each, so progress moves within a large file. */
    private static byte[] readFully(InputStream in, long length, Progress progress, LongConsumer onRead) throws IOException {
        byte[] data = new byte[(int) length];
        int at = 0;
        while (at < data.length) {
            checkCancelled(progress);
            int count = in.read(data, at, Math.min(READ_CHUNK, data.length - at));
            if (count < 0) {
                throw new IOException("Download ended early");
            }
            at += count;
            onRead.accept(at);
        }
        return data;
    }

    private static void report(Progress progress, String stage, long done, long total) {
        if (progress != null) {
            progress.report(stage, done, total);
        }
    }

    private static void checkCancelled(Progress progress) throws IOException {
        if (progress != null && progress.isCancelled()) {
            throw new IOException("Update cancelled");
        }
    }

    private static AssetManifest readQuietly(File file) {
        try {
            return file.isFile() ? AssetManifest.read(file) : null;
        } catch (IOException e) {
            return null;
        }
    }

    // Folder entries are not listed in the manifest, so they are not counted.
    private static int fileCount(ZipFile zip) {
        int count = 0;
        for (Enumeration<? extends ZipEntry> entries = zip.entries(); entries.hasMoreElements();) {
            if (!entries.nextElement().isDirectory()) {
                count++;
            }
        }
        return count;
    }

    private static ZipFile openQuietly(File file) {
        try {
            return file.isFile() ? new ZipFile(file) : null;
        } catch (IOException e) {
            return null;
        }
    }

    private void listFiles(File dir, String path, Set<String> result) {
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            String childPath = path + child.getName();
            if (child.isDirectory()) {
                // A linked folder's files live elsewhere, so they are never Forge's to delete.
                if (!isLink(child) && owned.test(childPath + "/")) {
                    listFiles(child, childPath + "/", result);
                }
            } else if (owned.test(childPath)) {
                result.add(childPath);
            }
        }
    }

    private static boolean isLink(File dir) {
        try {
            // A Windows junction reads as "other" rather than as a symbolic link.
            BasicFileAttributes attrs = Files.readAttributes(dir.toPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return attrs.isSymbolicLink() || attrs.isOther();
        } catch (IOException e) {
            return true;
        }
    }

    private static void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteTree(child);
            }
        }
        file.delete();
    }
}
