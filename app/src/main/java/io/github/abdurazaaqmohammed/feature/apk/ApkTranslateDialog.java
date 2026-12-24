package io.github.abdurazaaqmohammed.feature.apk;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import androidx.appcompat.app.AlertDialog;
import androidx.preference.PreferenceManager;

import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;
import com.reandroid.apk.ApkModule;
import com.reandroid.arsc.chunk.TableBlock;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.re.apk.SignWrapper;
import io.github.abdurazaaqmohammed.re.translation.ArscTranslationEngine;
import io.github.abdurazaaqmohammed.re.translation.TranslationPlaceholderChecker;
import io.github.abdurazaaqmohammed.ui.common.base.BaseDialog;
import io.github.abdurazaaqmohammed.ui.common.components.MpFeedback;
import io.github.abdurazaaqmohammed.ui.common.components.MpFields;
import io.github.abdurazaaqmohammed.ui.common.util.AppFont;
import io.github.abdurazaaqmohammed.ui.common.util.DialogUtil;
import io.github.abdurazaaqmohammed.ui.common.util.KeyboardUtil;
import io.github.abdurazaaqmohammed.ui.main.MainActivity;
import io.github.abdurazaaqmohammed.util.io.FileUtils;
import io.github.abdurazaaqmohammed.util.io.ProgressManager;
import io.github.abdurazaaqmohammed.util.misc.AppExecutors;
import io.github.abdurazaaqmohammed.util.misc.ErrorUtil;
import io.github.abdurazaaqmohammed.utils.ApkZipAlignUtil;
import modder.hub.dexeditor.utils.AutoTranslateClient;

/**
 * Translates the string resources of an APK or a split bundle.
 * The translation engines are those of the translation mode ({@link AutoTranslateClient}).
 * Only {@code string} resources are translated. Plurals and arrays do not change.
 */
final class ApkTranslateDialog {

    private static final String PREFS = "translation_prefs";
    private static final int[] ENGINES = {
            AutoTranslateClient.PROVIDER_GOOGLE_WEB,
            AutoTranslateClient.PROVIDER_OPENAI,
            AutoTranslateClient.PROVIDER_GOOGLE,
            AutoTranslateClient.PROVIDER_DEEPL_FREE,
            AutoTranslateClient.PROVIDER_DEEPL_PRO,
            AutoTranslateClient.PROVIDER_YANDEX,
            AutoTranslateClient.PROVIDER_BAIDU,
            AutoTranslateClient.PROVIDER_LIBRE,
    };
    private static final String[] TARGETS = {
            "he", "en", "es", "fr", "de", "ru", "ar", "yi", "pt", "it", "nl", "pl", "uk", "tr", "zh"
    };
    private static final Pattern TAG = Pattern.compile("</?[A-Za-z][^<>]*>");
    private static final Pattern LETTER = Pattern.compile("\\p{L}");
    /** Keeps results while the app runs, so a second try does not send the same text again. */
    private static final Map<String, String> CACHE = new ConcurrentHashMap<>();

    private static final class Request {
        String sourceQualifiers;
        String target;
        int provider;
        String endpoint;
        String key;
        String model;
        boolean missingOnly;
    }

    private static final class Stats {
        int applied;
        int kept;
    }

    private ApkTranslateDialog() {
    }

    /** Reads the languages of the APK, then shows the options. */
    static void show(MainActivity context, File file, SplitBundleTools.Session session) {
        AppExecutors.io().execute(() -> {
            try (ApkModule module = load(file)) {
                TableBlock table = module.getTableBlock();
                List<String> sources = new ArrayList<>();
                if (table != null) {
                    for (ArscTranslationEngine.ConfigEntry config
                            : ArscTranslationEngine.listStringConfigs(table)) {
                        if (config.translatedCount > 0 && !sources.contains(config.qualifiers)) {
                            sources.add(config.qualifiers);
                        }
                    }
                }
                if (sources.isEmpty()) {
                    throw new IllegalStateException(context.getString(R.string.arsc_translation_no_strings));
                }
                AppExecutors.runOnUiIfAlive(context, () -> options(context, file, session, sources));
            } catch (Exception e) {
                AppExecutors.runOnUiIfAlive(context, () -> new ErrorUtil(context).showError(e));
            }
        });
    }

    private static ApkModule load(File file) throws java.io.IOException {
        ApkModule module = ApkModule.loadApkFile(file);
        module.setLoadDefaultFramework(false);
        return module;
    }

    private static void options(MainActivity context, File file, SplitBundleTools.Session session,
                                List<String> sources) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, 0);
        MaterialAlertDialogBuilder builder = BaseDialog.builder(context);
        Context dialogContext = builder.getContext();
        LinearLayout column = new LinearLayout(dialogContext);
        column.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(12 * dialogContext.getResources().getDisplayMetrics().density);
        column.setPadding(pad, pad / 2, pad, 0);

        String[] sourceNames = new String[sources.size()];
        for (int i = 0; i < sourceNames.length; i++) {
            sourceNames[i] = sources.get(i).isEmpty()
                    ? context.getString(R.string.apk_translate_default_language)
                    : languageName(sources.get(i));
        }
        String[] targetNames = new String[TARGETS.length];
        for (int i = 0; i < TARGETS.length; i++) targetNames[i] = displayName(TARGETS[i]);
        String[] engineNames = new String[ENGINES.length];
        int engine = 0;
        int saved = prefs.getInt("at_provider", AutoTranslateClient.DEFAULT_PROVIDER);
        for (int i = 0; i < ENGINES.length; i++) {
            engineNames[i] = AutoTranslateClient.PROVIDER_NAMES[ENGINES[i]];
            if (ENGINES[i] == saved) engine = i;
        }
        int target = Math.max(0, java.util.Arrays.asList(TARGETS)
                .indexOf(prefs.getString("apk_translate_target", "he")));

        final int[] selected = {0, target, engine};
        add(column, MpFields.exposedSelect(dialogContext,
                context.getString(R.string.apk_translate_from), sourceNames, 0, i -> selected[0] = i));
        add(column, MpFields.exposedSelect(dialogContext,
                context.getString(R.string.apk_translate_to), targetNames, target, i -> selected[1] = i));

        TextInputLayout key = field(dialogContext, context.getString(R.string.translation_api_key));
        key.getEditText().setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        TextInputLayout endpoint = field(dialogContext, context.getString(R.string.translation_endpoint));
        TextInputLayout model = field(dialogContext, context.getString(R.string.translation_model));
        Runnable sync = () -> {
            int p = ENGINES[selected[2]];
            boolean web = p == AutoTranslateClient.PROVIDER_GOOGLE_WEB;
            key.setVisibility(web ? View.GONE : View.VISIBLE);
            endpoint.setVisibility(web ? View.GONE : View.VISIBLE);
            model.setVisibility(p == AutoTranslateClient.PROVIDER_OPENAI
                    || p == AutoTranslateClient.PROVIDER_YANDEX
                    || p == AutoTranslateClient.PROVIDER_BAIDU ? View.VISIBLE : View.GONE);
            boolean shared = p == prefs.getInt("at_provider", -1);
            key.getEditText().setText(prefs.getString("tr_key_" + p,
                    shared ? prefs.getString("at_key", "") : ""));
            endpoint.getEditText().setText(prefs.getString("tr_endpoint_" + p,
                    AutoTranslateClient.defaultEndpoint(p)));
            model.getEditText().setText(prefs.getString("tr_model_" + p,
                    p == AutoTranslateClient.PROVIDER_OPENAI ? "gpt-4o-mini" : ""));
        };
        add(column, MpFields.exposedSelect(dialogContext,
                context.getString(R.string.translation_provider), engineNames, engine, i -> {
                    selected[2] = i;
                    sync.run();
                }));
        add(column, key);
        add(column, endpoint);
        add(column, model);
        sync.run();

        MaterialCheckBox missingOnly = new MaterialCheckBox(dialogContext);
        missingOnly.setText(R.string.apk_translate_missing_only);
        missingOnly.setChecked(true);
        AppFont.applyTo(missingOnly);
        column.addView(missingOnly);

        ScrollView scroll = new ScrollView(dialogContext);
        scroll.addView(column);
        AlertDialog dialog = DialogUtil.showHorizontal(builder
                .setTitle(R.string.apk_translate)
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.translation_start, null));
        KeyboardUtil.resizeForIme(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            Request request = new Request();
            request.sourceQualifiers = sources.get(selected[0]);
            request.target = TARGETS[selected[1]];
            request.provider = ENGINES[selected[2]];
            request.key = text(key.getEditText());
            request.endpoint = text(endpoint.getEditText());
            if (request.endpoint.isEmpty()) {
                request.endpoint = AutoTranslateClient.defaultEndpoint(request.provider);
            }
            request.model = text(model.getEditText());
            request.missingOnly = missingOnly.isChecked();
            if (ArscTranslationEngine.normalizeRawQualifiers(request.sourceQualifiers)
                    .equals(targetQualifiers(request.target))) {
                MpFeedback.show(context, context.getString(R.string.apk_translate_same_language), column);
                return;
            }
            int p = request.provider;
            prefs.edit()
                    .putString("apk_translate_target", request.target)
                    .putInt("at_provider", p)
                    .putString("at_key", request.key)
                    .putString("at_endpoint", request.endpoint)
                    .putString("at_model", request.model)
                    .putString("tr_key_" + p, request.key)
                    .putString("tr_endpoint_" + p, request.endpoint)
                    .putString("tr_model_" + p, request.model)
                    .apply();
            dialog.dismiss();
            start(context, file, session, request);
        });
    }

    private static void start(MainActivity context, File file, SplitBundleTools.Session session,
                              Request request) {
        if (session != null) {
            SignWrapper.requireAuth(context, signer -> SplitBundleTools.runAll(context, session,
                    "_" + request.target, (s, pm) -> {
                        Stats stats = new Stats();
                        for (int i = 0; i < s.entries.size(); i++) {
                            pm.control().checkpoint();
                            File source = s.current(i);
                            File output = new File(source.getParentFile(), "translated.apk");
                            if (translate(source, output, request, pm, stats)) {
                                //noinspection ResultOfMethodCallIgnored
                                output.setLastModified(Math.max(System.currentTimeMillis(),
                                        source.lastModified() + 1000));
                            }
                        }
                        if (stats.applied == 0) {
                            throw new IllegalStateException(
                                    context.getString(R.string.apk_translate_nothing));
                        }
                    }, signer, null));
        } else if (PreferenceManager.getDefaultSharedPreferences(context).getBoolean("autosign", true)) {
            SignWrapper.requireAuth(context, signer -> run(context, file, request, signer));
        } else {
            run(context, file, request, null);
        }
    }

    private static void run(MainActivity context, File file, Request request, SignWrapper signer) {
        ProgressManager pm = new ProgressManager(context, false)
                .setOperation(R.string.apk_translate)
                .setFile(file.getName())
                .setProgress(0, 100)
                .setCancellable(true)
                .setHideable(true)
                .show();
        Future<?> future = AppExecutors.io().submit(() -> {
            String stem = file.getName().replaceFirst("(?i)\\.apk$", "");
            File output = FileUtils.getUnusedFile(
                    new File(file.getParentFile(), stem + "_" + request.target + ".apk"));
            try {
                Stats stats = new Stats();
                if (!translate(file, output, request, pm, stats)) {
                    throw new IllegalStateException(context.getString(R.string.apk_translate_nothing));
                }
                pm.control().checkpoint();
                if (signer != null) signer.signApk(output, pm, 90, 100);
                AppExecutors.runOnUiIfAlive(context, () -> {
                    MpFeedback.show(context, context.getString(R.string.apk_translate_done,
                                    stats.applied, stats.kept, output.getName()),
                            context.findViewById(R.id.bottomBar));
                    context.refreshAllPanes();
                });
            } catch (OutOfMemoryError oom) {
                //noinspection ResultOfMethodCallIgnored
                output.delete();
                AppExecutors.runOnUiIfAlive(context, () -> new ErrorUtil(context).showError(
                        new OutOfMemoryError(context.getString(R.string.out_of_memory_operation))));
            } catch (Exception e) {
                //noinspection ResultOfMethodCallIgnored
                output.delete();
                if (!pm.isCancelling()) {
                    AppExecutors.runOnUiIfAlive(context, () -> new ErrorUtil(context).showError(e));
                }
            } finally {
                pm.onFinished();
                pm.dismiss();
            }
        });
        pm.bindFuture(future);
    }

    /** Writes a translated copy. Returns false if this APK has nothing to translate. */
    private static boolean translate(File input, File output, Request request, ProgressManager pm,
                                     Stats stats) throws Exception {
        pm.setText(input.getName());
        String targetQualifiers = targetQualifiers(request.target);
        try (ApkModule module = load(input)) {
            TableBlock table = module.getTableBlock();
            if (table == null) return false;
            List<String> packages = new ArrayList<>();
            for (ArscTranslationEngine.ConfigEntry config
                    : ArscTranslationEngine.listStringConfigs(table)) {
                // A language split has no default strings. Do not change it.
                if (config.qualifiers.isEmpty() && !packages.contains(config.packageName)) {
                    packages.add(config.packageName);
                }
            }
            int applied = 0;
            for (String name : packages) {
                ArscTranslationEngine.ConfigStrings source = ArscTranslationEngine
                        .loadStringsForConfig(table, name, request.sourceQualifiers);
                Map<String, String> existing = ArscTranslationEngine
                        .loadStringsForConfig(table, name, targetQualifiers).existingTranslations;
                // Key: default text (the key of applyTranslations). Value: text to translate.
                Map<String, String> wanted = new LinkedHashMap<>();
                for (String base : source.sources) {
                    if (request.missingOnly && existing.containsKey(base)) continue;
                    String from = source.existingTranslations.get(base);
                    if (from == null) from = base;
                    if (translatable(from)) wanted.put(base, from);
                }
                if (wanted.isEmpty()) continue;
                Map<String, String> results = request(new ArrayList<>(wanted.values()), request, pm);
                Map<String, String> changes = new LinkedHashMap<>();
                for (Map.Entry<String, String> item : wanted.entrySet()) {
                    String checked = check(item.getValue(), results.get(item.getValue()));
                    if (checked == null) stats.kept++;
                    else changes.put(item.getKey(), checked);
                }
                applied += ArscTranslationEngine.applyTranslations(
                        table, name, targetQualifiers, changes);
            }
            if (applied == 0) return false;
            stats.applied += applied;

            // The copy has no signature. Remove the old signature data.
            module.getZipEntryMap().removeIf(
                    Pattern.compile("(?i)^META-INF/(MANIFEST\\.MF|.*\\.(SF|RSA|DSA|EC))$"));
            module.getZipEntryMap().remove("stamp-cert-sha256");
            module.setApkSignatureBlock(null);
            module.refreshTable();
            pm.getLogger().logMessage("Writing APK");
            module.writeApk(output);
        }
        ApkZipAlignUtil.ensureInstallable(output);
        return true;
    }

    private static Map<String, String> request(List<String> texts, Request request, ProgressManager pm)
            throws Exception {
        String prefix = request.provider + "|" + request.model + "|" + request.target + "|";
        List<String> missing = new ArrayList<>();
        for (String text : texts) {
            if (!CACHE.containsKey(prefix + text) && !missing.contains(text)) missing.add(text);
        }
        int size = AutoTranslateClient.batchSize(request.provider);
        // The web engine sends one text in each request, so it uses more connections.
        int threads = request.provider == AutoTranslateClient.PROVIDER_GOOGLE_WEB ? 4 : 1;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> jobs = new ArrayList<>();
            for (int start = 0; start < missing.size(); start += size) {
                List<String> chunk = missing.subList(start, Math.min(start + size, missing.size()));
                jobs.add(pool.submit(() -> {
                    List<String> out = sendWithRetry(chunk, request, pm);
                    for (int i = 0; i < chunk.size() && i < out.size(); i++) {
                        CACHE.put(prefix + chunk.get(i), out.get(i));
                    }
                    return null;
                }));
            }
            for (int i = 0; i < jobs.size(); i++) {
                pm.control().checkpoint();
                try {
                    jobs.get(i).get();
                } catch (ExecutionException e) {
                    if (e.getCause() instanceof Exception cause) throw cause;
                    throw e;
                }
                int done = Math.min((i + 1) * size, missing.size());
                pm.setProgress(done * 90 / missing.size(), 100);
                pm.setText(done + " / " + missing.size());
            }
        } finally {
            pool.shutdownNow();
        }
        Map<String, String> results = new LinkedHashMap<>();
        for (String text : texts) results.put(text, CACHE.get(prefix + text));
        return results;
    }

    private static List<String> sendWithRetry(List<String> chunk, Request request, ProgressManager pm)
            throws Exception {
        String target = request.target;
        // The Google services use the old code for Hebrew.
        if (target.equals("he") && (request.provider == AutoTranslateClient.PROVIDER_GOOGLE_WEB
                || request.provider == AutoTranslateClient.PROVIDER_GOOGLE)) {
            target = "iw";
        }
        for (int attempt = 1; ; attempt++) {
            try {
                return AutoTranslateClient.translate(request.provider, request.endpoint, request.key,
                        request.model, target, new ArrayList<>(chunk), pm.control());
            } catch (Exception e) {
                if (attempt >= 3 || pm.control().isCancelled()) throw e;
                Thread.sleep(2000L * attempt);
            }
        }
    }

    private static boolean translatable(String text) {
        return text != null && LETTER.matcher(text).find() && !text.startsWith("@")
                && !text.startsWith("res/") && !text.matches("(?i)[a-z][a-z0-9+.-]*://\\S+");
    }

    /** Returns a safe translation, or null if the source text must stay. */
    private static String check(String source, String translation) {
        if (translation == null || translation.trim().isEmpty() || translation.equals(source)) return null;
        TranslationPlaceholderChecker.Issue issue =
                TranslationPlaceholderChecker.inspect(source, translation);
        if (issue != null) {
            if (!issue.autoFixable) return null;
            translation = issue.suggestedFix;
        }
        return tags(source).equals(tags(translation)) ? translation : null;
    }

    private static List<String> tags(String text) {
        List<String> tags = new ArrayList<>();
        Matcher matcher = TAG.matcher(text);
        while (matcher.find()) tags.add(matcher.group());
        java.util.Collections.sort(tags);
        return tags;
    }

    /** Compiled resources use the old codes for Hebrew, Yiddish, and Indonesian. */
    private static String targetQualifiers(String language) {
        return "-" + switch (language) {
            case "he" -> "iw";
            case "yi" -> "ji";
            case "id" -> "in";
            default -> language;
        };
    }

    private static String languageName(String qualifiers) {
        String label = ArscTranslationEngine.formatConfigName(qualifiers);
        return displayName(ArscTranslationEngine.toTranslationLanguageCode(qualifiers))
                + " (" + label + ")";
    }

    private static String displayName(String code) {
        Locale locale = Locale.forLanguageTag(code);
        String name = locale.getDisplayLanguage(Locale.getDefault());
        return name.isEmpty() ? code : name;
    }

    private static String text(EditText input) {
        return String.valueOf(input.getText()).trim();
    }

    private static TextInputLayout field(Context context, String label) {
        return MpFields.outlinedText(context, label, null, false);
    }

    private static void add(LinearLayout column, View view) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = Math.round(6 * column.getResources().getDisplayMetrics().density);
        column.addView(view, params);
    }
}
