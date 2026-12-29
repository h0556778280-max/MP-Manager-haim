package io.github.abdurazaaqmohammed.feature.apk.translate;

import android.content.Context;
import android.content.res.AssetManager;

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
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Translates texts on the device with Google ML Kit. This runs in the app's own process:
 * the English-Hebrew model is seeded from assets at build time (see the "Download the
 * offline translation model" step of the build), so that pair needs no download. Another
 * language pair downloads its model on first use (about 30 MB).
 */
public final class MlKitTranslator {

    private static Translator translator;
    private static String pair;

    private MlKitTranslator() {
    }

    /** Translates {@code texts} from {@code source} to {@code target}, both BCP-47 tags. */
    public static synchronized List<String> translate(Context context, String source, String target,
                                                       List<String> texts) throws Exception {
        seedModel(context);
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

    /** Copies the bundled model to the place where ML Kit keeps downloaded models. */
    private static void seedModel(Context context) throws IOException {
        File target = context.getApplicationContext().getNoBackupFilesDir();
        File marker = new File(target, "seed_done");
        if (marker.exists()) return;
        copyAssets(context, "mlkit_seed/no_backup", target);
        if (!marker.createNewFile()) throw new IOException(marker.getPath());
    }

    private static void copyAssets(Context context, String path, File target) throws IOException {
        AssetManager assets = context.getAssets();
        String[] children = assets.list(path);
        if (children != null && children.length > 0) {
            if (!target.isDirectory() && !target.mkdirs()) throw new IOException(target.getPath());
            for (String child : children) {
                copyAssets(context, path + "/" + child, new File(target, child));
            }
            return;
        }
        try (InputStream in = assets.open(path); OutputStream out = new FileOutputStream(target)) {
            byte[] buffer = new byte[65536];
            for (int read = in.read(buffer); read != -1; read = in.read(buffer)) {
                out.write(buffer, 0, read);
            }
        }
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
