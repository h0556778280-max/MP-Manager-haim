package io.github.abdurazaaqmohammed.MPManager.mlkit;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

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
            Translator current = translator(extras.getString("source"), extras.getString("target"));
            // The first use downloads the language model (about 30 MB for each language).
            Tasks.await(current.downloadModelIfNeeded(new DownloadConditions.Builder().build()),
                    10, TimeUnit.MINUTES);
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
