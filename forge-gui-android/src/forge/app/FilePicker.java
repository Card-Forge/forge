package forge.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;
import com.badlogic.gdx.Gdx;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.function.Consumer;

// copies a document picked through the Storage Access Framework into the private cache
class FilePicker {
    private static final int REQUEST_PICK_FILE = 0x4647;

    private final Activity activity;
    private String copyName;
    private Consumer<File> onPicked;

    FilePicker(Activity activity) {
        this.activity = activity;
    }

    void pick(String copyName, Consumer<File> onPicked) {
        this.copyName = copyName;
        this.onPicked = onPicked;
        activity.runOnUiThread(() -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            try {
                activity.startActivityForResult(intent, REQUEST_PICK_FILE);
            } catch (Exception e) {
                showError(e);
            }
        });
    }

    void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQUEST_PICK_FILE)
            return;
        final Consumer<File> callback = onPicked;
        final String name = copyName;
        onPicked = null;
        if (callback == null || resultCode != Activity.RESULT_OK || data == null || data.getData() == null)
            return;

        final Uri uri = data.getData();
        //cloud providers may need to download the document, so stay off the UI thread
        new Thread(() -> {
            try {
                File copy = copyToCache(uri, name);
                Gdx.app.postRunnable(() -> callback.accept(copy));
            } catch (Exception e) {
                activity.runOnUiThread(() -> showError(e));
            }
        }, "forge-file-import").start();
    }

    private File copyToCache(Uri uri, String name) throws IOException {
        File dir = new File(activity.getCacheDir(), "import");
        if (!dir.isDirectory() && !dir.mkdirs())
            throw new IOException("Can't create " + dir);
        File copy = new File(dir, name);
        try (InputStream in = activity.getContentResolver().openInputStream(uri)) {
            if (in == null)
                throw new IOException("Can't open " + uri);
            try (OutputStream out = new FileOutputStream(copy)) {
                byte[] buffer = new byte[64 * 1024];
                for (int read; (read = in.read(buffer)) != -1; )
                    out.write(buffer, 0, read);
            }
        }
        return copy;
    }

    private void showError(Exception e) {
        e.printStackTrace();
        Toast.makeText(activity, "Can't import file: " + e.getMessage(), Toast.LENGTH_LONG).show();
    }
}
