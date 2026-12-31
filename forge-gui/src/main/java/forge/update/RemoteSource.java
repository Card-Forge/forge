package forge.update;

import java.io.IOException;
import java.io.InputStream;

// Where published files come from; HTTP in the app.
public interface RemoteSource {
    InputStream open(String name) throws IOException;

    // Returns bytes [offset, offset + length) of the named file.
    InputStream openRange(String name, long offset, long length) throws IOException;
}
