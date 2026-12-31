package forge.launcher;

import org.testng.annotations.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.testng.Assert.assertEquals;

public class JavaOptionsTest {
    /** The client's own arguments come first, so the chosen memory, as the last -Xmx, overrides the script's. */
    @Test
    public void commandKeepsScriptArgumentsAndOverridesMemory() throws IOException {
        Path script = Files.createTempFile("forge", ".sh");
        Files.writeString(script, "#!/bin/sh\ncd $(dirname \"${0}\")\n"
                + "java -Xmx4096m --add-opens java.base/java.lang=ALL-UNNAMED -jar forge-gui-desktop-2.0-jar-with-dependencies.jar \"$@\"\n");

        List<String> command = new JavaOptions(8192, " -Dsun.java2d.uiScale=1.5  -Dx=y ")
                .command("java", JavaOptions.StartScript.read(script));

        assertEquals(command, List.of("java", "-Xmx4096m", "--add-opens", "java.base/java.lang=ALL-UNNAMED",
                "-Xmx8192m", "-Dsun.java2d.uiScale=1.5", "-Dx=y", "-jar", "forge-gui-desktop-2.0-jar-with-dependencies.jar"));
    }
}
