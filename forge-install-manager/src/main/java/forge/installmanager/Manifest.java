package forge.installmanager;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** The modules and packs of one release, as published in manifest.json and recorded locally in install-manifest.json. */
public final class Manifest {
    public static final String FILE_NAME = "manifest.json";
    public static final String INSTALLED_FILE_NAME = "install-manifest.json";

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public String version;
    public List<Module> modules = new ArrayList<>();
    public List<Pack> packs = new ArrayList<>();
    // install record only: the shortcuts the install manager created and the choices behind them
    public List<String> shortcuts;
    public Boolean startMenuShortcut;
    public Boolean desktopShortcut;

    /** What the user picks. Carried in the manifest so an older install manager can show modules a newer release adds. */
    public static final class Module {
        public String id;
        public String name;
        public boolean required;
        public boolean gui;
        public String requires;

        public static Module of(ModuleLayout.ModuleInfo info) {
            Module m = new Module();
            m.id = info.id();
            m.name = info.name();
            m.required = info.required();
            m.gui = info.gui();
            m.requires = info.requires();
            return m;
        }
    }

    /** One downloadable archive, part of one module. */
    public static final class Pack {
        public String id;
        public String module;
        public String archive;
        public String sha256;
        public long size;
        public List<String> files = new ArrayList<>();
    }

    public static Manifest read(Path path) throws IOException {
        try (InputStream in = Files.newInputStream(path)) {
            return read(in);
        }
    }

    public static Manifest read(InputStream in) throws IOException {
        try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            Manifest manifest = GSON.fromJson(reader, Manifest.class);
            if (manifest == null || manifest.modules == null || manifest.packs == null) {
                throw new IOException("Not a module manifest");
            }
            for (Module m : manifest.modules) {
                if (m.id == null || m.name == null) {
                    throw new IOException("Invalid module entry " + m.id);
                }
            }
            for (Pack p : manifest.packs) {
                validate(p);
            }
            return manifest;
        } catch (RuntimeException e) {
            throw new IOException("Not a module manifest", e);
        }
    }

    // Paths from a manifest are later deleted or written, so none may point outside the install folder
    private static void validate(Pack m) throws IOException {
        if (m.id == null || m.module == null || m.sha256 == null || m.files == null || m.archive == null || !m.archive.matches("[A-Za-z0-9._-]+")) {
            throw new IOException("Invalid module entry " + m.id);
        }
        for (String file : m.files) {
            if (file == null || file.isEmpty() || file.startsWith("/") || file.contains("\\") || file.contains(":")
                    || ("/" + file + "/").contains("/../")) {
                throw new IOException("Invalid path in module " + m.id + ": " + file);
            }
        }
    }

    /** The install record of a folder, or null when it has none or it cannot be read, which then counts as adoption. */
    public static Manifest readInstalled(Path installDir) {
        Path record = installDir.resolve(INSTALLED_FILE_NAME);
        if (!Files.isRegularFile(record)) {
            return null;
        }
        try {
            return read(record);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    public void write(Path path) throws IOException {
        Path temp = path.resolveSibling(path.getFileName() + ".tmp");
        Files.writeString(temp, GSON.toJson(this), StandardCharsets.UTF_8);
        Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    public Module module(String id) {
        for (Module m : modules) {
            if (m.id.equals(id)) {
                return m;
            }
        }
        return null;
    }

    public Pack pack(String id) {
        for (Pack p : packs) {
            if (p.id.equals(id)) {
                return p;
            }
        }
        return null;
    }

    /** This manifest with only the given packs. */
    public Manifest only(Set<String> packIds) {
        Manifest result = new Manifest();
        result.version = version;
        result.modules = modules;
        for (Pack p : packs) {
            if (packIds.contains(p.id)) {
                result.packs.add(p);
            }
        }
        return result;
    }
}
