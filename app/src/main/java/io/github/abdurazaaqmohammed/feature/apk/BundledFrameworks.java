package io.github.abdurazaaqmohammed.feature.apk;

import android.content.Context;

import com.reandroid.apk.framework.InternalFrameworks;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Copies the Android framework files from the APK assets when they are missing. */
public final class BundledFrameworks {

    private BundledFrameworks() {
    }

    public static void install(Context context) {
        Context app = context.getApplicationContext();
        InternalFrameworks.setMissingHandler((version, path) -> copy(app, version, new File(path)));
    }

    static synchronized void copy(Context context, int version, File out) {
        if (out.isFile() && out.length() > 0) return;
        File dir = out.getParentFile();
        if (dir == null || (!dir.isDirectory() && !dir.mkdirs())) return;
        File temp = new File(out.getPath() + ".part");
        try (InputStream in = context.getAssets().open("frameworks/android_" + version + ".apk");
             OutputStream os = new FileOutputStream(temp)) {
            byte[] buffer = new byte[65536];
            int n;
            while ((n = in.read(buffer)) > 0) os.write(buffer, 0, n);
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            temp.delete();
            return;
        }
        if (!temp.renameTo(out)) //noinspection ResultOfMethodCallIgnored
            temp.delete();
    }
}
