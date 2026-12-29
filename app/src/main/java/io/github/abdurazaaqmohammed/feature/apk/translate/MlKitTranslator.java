package io.github.abdurazaaqmohammed.feature.apk.translate;

import android.content.Context;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.common.model.RemoteModelManager;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.TranslateRemoteModel;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Translates texts on the device with Google ML Kit. This runs in the app's own process:
 * no separate add-on app and no model baked into the app are needed. A language pair
 * downloads its model over the network the first time it is used (about 30 MB); call
 * {@link #installModel} once, from a file the user supplies, to skip that download for
 * English-Hebrew.
 */
public final class MlKitTranslator {

    /** Where a model {@code zip} entry for English-Hebrew must start, to be installed. */
    private static final String MODEL_ENTRY_PREFIX = "assets/mlkit_seed/no_backup/";

    private static Translator translator;
    private static String pair;

    private MlKitTranslator() {
    }

    /** Translates {@code texts} from {@code source} to {@code target}, both BCP-47 tags. */
    public static synchronized List<String> translate(Context context, String source, String target,
                                                       List<String> texts) throws Exception {
        Translator current = translator(source, target);
        if (!isReady(source) || !isReady(target)) {
            Tasks.await(current.downloadModelIfNeeded(new DownloadConditions.Builder().build()),
                    10, TimeUnit.MINUTES);
        }
        String[] out = new String[texts.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = Tasks.await(current.translate(texts.get(i)), 2, TimeUnit.MINUTES);
        }
        return java.util.Arrays.asList(out);
    }

    private static boolean isReady(String tag) throws Exception {
        TranslateRemoteModel model = new TranslateRemoteModel.Builder(
                TranslateLanguage.fromLanguageTag(tag)).build();
        return Tasks.await(RemoteModelManager.getInstance().isModelDownloaded(model),
                30, TimeUnit.SECONDS);
    }

    /** Whether {@link #installModel} already placed the English-Hebrew model. */
    public static boolean isModelInstalled(Context context) {
        return marker(context).isFile();
    }

    /**
     * Installs the English-Hebrew model from a file the user supplies - for instance the
     * APK Translator AI app - so translating does not need a network download the first
     * time. Reads the file as a zip and copies every entry under {@link #MODEL_ENTRY_PREFIX}
     * to where ML Kit keeps an already-downloaded model.
     */
    public static synchronized void installModel(Context context, File source) throws IOException {
        File target = context.getApplicationContext().getNoBackupFilesDir();
        boolean any = false;
        try (ZipFile zip = new ZipFile(source)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (entry.isDirectory() || !name.startsWith(MODEL_ENTRY_PREFIX)) continue;
                String relative = name.substring(MODEL_ENTRY_PREFIX.length());
                if (relative.isEmpty()) continue;
                File out = new File(target, relative);
                File parent = out.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                    throw new IOException(parent.getPath());
                }
                try (InputStream in = zip.getInputStream(entry);
                     OutputStream os = new FileOutputStream(out)) {
                    byte[] buffer = new byte[65536];
                    for (int read = in.read(buffer); read != -1; read = in.read(buffer)) {
                        os.write(buffer, 0, read);
                    }
                }
                any = true;
            }
        }
        if (!any) throw new IOException(source.getName());
        File marker = marker(context);
        if (!marker.createNewFile() && !marker.isFile()) throw new IOException(marker.getPath());
    }

    private static File marker(Context context) {
        return new File(context.getApplicationContext().getNoBackupFilesDir(), "seed_done");
    }

    private static Translator translator(String source, String target) {
        String from = TranslateLanguage.fromLanguageTag(source);
        String to = TranslateLanguage.fromLanguageTag(target);
        if (from == null || to == null) {
            throw new IllegalArgumentException("Language not supported: " + source + " > " + target);
        }
        if (translator == null || !(from + to).equals(pair)) {
            if (translator != null) translator.close();
            translator = Translation.getClient(new TranslatorOptions.Builder()
                    .setSourceLanguage(from).setTargetLanguage(to).build());
            pair = from + to;
        }
        return translator;
    }
}
