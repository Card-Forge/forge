package forge.update;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;

public final class HttpSource implements RemoteSource {
    // The server cannot supply part of a published file, so only a full download will work.
    public static final class RangeNotSupportedException extends IOException {
        private static final long serialVersionUID = 1L;

        RangeNotSupportedException(String message) {
            super(message);
        }
    }

    private final String baseUrl;
    private final Proxy proxy;

    public HttpSource(String baseUrl, Proxy proxy) {
        this.baseUrl = baseUrl;
        this.proxy = proxy;
    }

    @Override
    public InputStream open(String name) throws IOException {
        HttpURLConnection conn = connect(name);
        if (conn.getResponseCode() == HttpURLConnection.HTTP_NOT_FOUND) {
            throw new FileNotFoundException("HTTP 404 for " + name);
        }
        if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
            throw new IOException("HTTP " + conn.getResponseCode() + " for " + name);
        }
        return conn.getInputStream();
    }

    @Override
    public InputStream openRange(String name, long offset, long length) throws IOException {
        HttpURLConnection conn = connect(name);
        conn.setRequestProperty("Range", "bytes=" + offset + "-" + (offset + length - 1));
        int code = conn.getResponseCode();
        if (code == HttpURLConnection.HTTP_OK) {
            conn.disconnect();
            throw new RangeNotSupportedException("Server ignored the range request for " + name);
        }
        // A build can publish the manifest without one of the archives it points into.
        if (code == HttpURLConnection.HTTP_NOT_FOUND || code == HttpURLConnection.HTTP_GONE) {
            conn.disconnect();
            throw new RangeNotSupportedException("Published file is missing: " + name);
        }
        if (code != HttpURLConnection.HTTP_PARTIAL) {
            throw new IOException("HTTP " + code + " for " + name);
        }
        String range = conn.getHeaderField("Content-Range");
        if (range == null || !range.startsWith("bytes " + offset + "-")) {
            conn.disconnect();
            throw new RangeNotSupportedException("Unexpected Content-Range for " + name + ": " + range);
        }
        return conn.getInputStream();
    }

    private HttpURLConnection connect(String name) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(baseUrl + name).openConnection(proxy);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        // Byte offsets only mean something without transfer compression.
        conn.setRequestProperty("Accept-Encoding", "identity");
        return conn;
    }
}
