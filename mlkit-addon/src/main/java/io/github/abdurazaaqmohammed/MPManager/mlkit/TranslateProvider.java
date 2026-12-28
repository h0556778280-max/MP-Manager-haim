package io.github.abdurazaaqmohammed.MPManager.mlkit;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;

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
import java.util.concurrent.TimeUnit;

/** Translates texts on the device for MP Manager. */
public class TranslateProvider extends ContentProvider {

    private Translator translator;
    private String pair;

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        int caller = Binder.getCallingUid();
        if (getContext().getPackageManager().checkSignatures(Process.myUid(), caller)
                != PackageManager.SIGNATURE_MATCH) {
            throw new SecurityException("Caller signature does not match");
        }
        Bundle result = new Bundle();
        try {
            seedModel();
            Translator current = translator(extras.getString("source"), extras.getString("target"));
            // The English and Hebrew model is in the add-on. Another language downloads
            // its model on the first use (about 30 MB).
            if (!isReady(extras.getString("source")) || !isReady(extras.getString("target"))) {
                Tasks.await(current.downloadModelIfNeeded(new DownloadConditions.Builder().build()),
                        10, TimeUnit.MINUTES);
            }
            String[] texts = extras.getStringArray("texts");
            String[] out = new String[texts.length];
            for (int i = 0; i < texts.length; i++) {
                out[i] = Tasks.await(current.translate(texts[i]), 2, TimeUnit.MINUTES);
            }
            result.putStringArray("texts", out);
        } catch (Exception e) {
            result.putString("error", e.getCause() != null ? e.getCause().toString() : e.toString());
        }
        return result;
    }

    private boolean isReady(String tag) throws Exception {
        TranslateRemoteModel model = new TranslateRemoteModel.Builder(
                TranslateLanguage.fromLanguageTag(tag)).build();
        return Tasks.await(RemoteModelManager.getInstance().isModelDownloaded(model),
                30, TimeUnit.SECONDS);
    }

    /** Copies the bundled model to the place where ML Kit keeps downloaded models. */
    private synchronized void seedModel() throws IOException {
        File target = getContext().getNoBackupFilesDir();
        File marker = new File(target, "seed_done");
        if (marker.exists()) return;
        copyAssets("mlkit_seed/no_backup", target);
        if (!marker.createNewFile()) throw new IOException(marker.getPath());
    }

    private void copyAssets(String path, File target) throws IOException {
        AssetManager assets = getContext().getAssets();
        String[] children = assets.list(path);
        if (children != null && children.length > 0) {
            if (!target.isDirectory() && !target.mkdirs()) throw new IOException(target.getPath());
            for (String child : children) {
                copyAssets(path + "/" + child, new File(target, child));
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

    private synchronized Translator translator(String source, String target) {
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

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        return 0;
    }
}
