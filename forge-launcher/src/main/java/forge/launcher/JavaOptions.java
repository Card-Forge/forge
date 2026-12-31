package forge.launcher;

import forge.update.IncrementalUpdater;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;

/** A client's maximum memory in megabytes (0 for the start script's own) and extra Java arguments. */
record JavaOptions(int memory, String arguments) {
    static final JavaOptions DEFAULT = new JavaOptions(0, "");

    /** The Java arguments a client's start script passes, and the jar it runs. */
    record StartScript(List<String> arguments, String jar) {
        /** Reads the script's java line, which the build fills in with the arguments the client needs. */
        static StartScript read(Path script) throws IOException {
            for (String line : Files.readAllLines(script, StandardCharsets.UTF_8)) {
                List<String> words = Arrays.asList(line.trim().split("\\s+"));
                int jar = words.indexOf("-jar");
                if (words.get(0).equals("java") && jar > 0 && jar + 1 < words.size()) {
                    return new StartScript(words.subList(1, jar), words.get(jar + 1));
                }
            }
            throw new IOException("No java command in " + script);
        }
    }

    private static Path file(Path installDir) {
        return installDir.resolve(IncrementalUpdater.STATE_DIR).resolve("java-options.properties");
    }

    private static Properties load(Path installDir) throws IOException {
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file(installDir))) {
            p.load(in);
        } catch (NoSuchFileException e) {
            // no client has options yet
        }
        return p;
    }

    static JavaOptions read(Path installDir, String client) {
        try {
            Properties p = load(installDir);
            return new JavaOptions(Integer.parseInt(p.getProperty(client + ".memory", "0")), p.getProperty(client + ".arguments", ""));
        } catch (IOException | NumberFormatException e) {
            return DEFAULT;
        }
    }

    void write(Path installDir, String client) throws IOException {
        Properties p = load(installDir);
        p.setProperty(client + ".memory", String.valueOf(memory));
        p.setProperty(client + ".arguments", arguments.trim());
        Files.createDirectories(file(installDir).getParent());
        try (OutputStream out = Files.newOutputStream(file(installDir))) {
            p.store(out, null);
        }
    }

    boolean isDefault() {
        return memory == 0 && arguments.isBlank();
    }

    /** Java uses the last -Xmx it is given, so these follow the script's arguments and override its memory. */
    List<String> extra() {
        List<String> result = new ArrayList<>();
        if (memory > 0) {
            result.add("-Xmx" + memory + "m");
        }
        if (!arguments.isBlank()) {
            result.addAll(Arrays.asList(arguments.trim().split("\\s+")));
        }
        return result;
    }

    List<String> command(String java, StartScript script) {
        List<String> command = new ArrayList<>();
        command.add(java);
        command.addAll(script.arguments());
        command.addAll(extra());
        command.add("-jar");
        command.add(script.jar());
        return command;
    }
}
