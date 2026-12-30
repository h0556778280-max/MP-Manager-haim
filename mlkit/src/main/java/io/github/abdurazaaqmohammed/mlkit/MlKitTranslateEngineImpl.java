package io.github.abdurazaaqmohammed.mlkit;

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
import java.io.OutputStream;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import io.github.abdurazaaqmohammed.feature.apk.translate.TranslateEngine;

/**
 * ML Kit translate engine. This class, and the ML Kit library it depends on,
 * exist only inside the {@code :mlkit} add-on split APK - never in the base
 * app. {@link #translate} is reached only through reflection, from
 * {@code io.github.abdurazaaqmohammed.feature.apk.translate.MlKitTranslator}
 * in the base app, once this split is installed.
 *
 * <p>The pre-seeded English-Hebrew model ships as this split's own asset
 * ({@link #SEED_ASSET}, placed there by CI - see
 * .github/workflows/android.yml) and is copied into ML Kit's own model store
 * the first time this class runs, so translating does not need a network
 * download.
 */
public final class MlKitTranslateEngineImpl implements TranslateEngine {

    private static final String SEED_ASSET = "mlkit_seed.zip";

    private static Translator translator;
    private static String pair;

    public MlKitTranslateEngineImpl() {
    }

    @Override
    public List<String> translate(Context context, String source, String target,
                                  List<String> texts) throws Exception {
        seedIfNeeded(context);
        Translator current = translator(source, target);
        if (!isReady(source) || !isReady(target)) {
            Tasks.await(current.downloadModelIfNeeded(new DownloadConditions.Builder().build()),
                    10, TimeUnit.MINUTES);
        }
        String[] out = new String[texts.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = Tasks.await(current.translate(texts.get(i)), 2, TimeUnit.MINUTES);
        }
        return Arrays.asList(out);
    }

    private static boolean isReady(String tag) throws Exception {
        TranslateRemoteModel model = new TranslateRemoteModel.Builder(
                TranslateLanguage.fromLanguageTag(tag)).build();
        return Tasks.await(RemoteModelManager.getInstance().isModelDownloaded(model),
                30, TimeUnit.SECONDS);
    }

    /**
     * Copies the bundled model, once, into where ML Kit keeps an
     * already-downloaded model. {@link #SEED_ASSET}'s entries are already
     * relative to that store, so they are extracted as-is.
     */
    private static synchronized void seedIfNeeded(Context context) throws IOException {
        File noBackup = context.getApplicationContext().getNoBackupFilesDir();
        File marker = new File(noBackup, "mlkit_seed_done");
        if (marker.isFile()) return;
        try (ZipInputStream zip = new ZipInputStream(
                context.getAssets().open(SEED_ASSET))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                File out = new File(noBackup, entry.getName());
                File parent = out.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                    throw new IOException(parent.getPath());
                }
                try (OutputStream os = new FileOutputStream(out)) {
                    byte[] buffer = new byte[65536];
                    int read;
                    while ((read = zip.read(buffer)) != -1) {
                        os.write(buffer, 0, read);
                    }
                }
            }
        }
        if (!marker.createNewFile() && !marker.isFile()) throw new IOException(marker.getPath());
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
