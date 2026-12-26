package io.github.abdurazaaqmohammed.feature.apk;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import androidx.appcompat.app.AlertDialog;

import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;
import com.reandroid.apk.ApkModule;
import com.reandroid.arsc.chunk.TableBlock;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.feature.apk.translate.AiTranslator;
import io.github.abdurazaaqmohammed.feature.apk.translate.ContextIndex;
import io.github.abdurazaaqmohammed.feature.apk.translate.ResourceStrings;
import io.github.abdurazaaqmohammed.feature.apk.translate.TokenProtector;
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
 * Translates the strings, string arrays, and plurals of an APK or a split bundle.
 * The language model pipeline (protected tokens, context, app profile, glossary, repair,
 * review) follows the method of APK-Translator-AI by A.M.D. (menachem-dadon). The other
 * engines are those of the translation mode ({@link AutoTranslateClient}).
 */
final class ApkTranslateDialog {

    private static final String PREFS = "translation_prefs";
    private static final int GEMINI = -1;
    private static final int LOCAL = -2;
    private static final int DEVICE = -3;
    private static final String ADDON = "io.github.abdurazaaqmohammed.MPManager.mlkit";
    private static final int[] ENGINES = {
            DEVICE,
            GEMINI,
            LOCAL,
            AutoTranslateClient.PROVIDER_GOOGLE_WEB,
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

    static final class Request {
        String sourceQualifiers;
        String sourceLanguage;
        Context context;
        String target;
        int provider;
        String endpoint;
        String key;
        String model;
        boolean missingOnly;
        boolean review;
        String glossary = "";
        String keep = "";
        boolean autosign = true;

        boolean ai() {
            return provider == GEMINI || provider == LOCAL;
        }
    }

    static final class Stats {
        int applied;
        int kept;
    }

    private ApkTranslateDialog() {
    }

    /** Reads the languages of the APK, shows the options, then translates. */
    static void show(MainActivity context, File file, SplitBundleTools.Session session) {
        askOptions(context, file, request -> start(context, file, session, request));
    }

    /** Reads the languages of the APK and asks for the options. */
    static void askOptions(MainActivity context, File file, Consumer<Request> ready) {
        AppExecutors.io().execute(() -> {
            try {
                List<String> sources = loadSources(context, file);
                AppExecutors.runOnUiIfAlive(context, () -> options(context, sources, ready));
            } catch (Exception e) {
                AppExecutors.runOnUiIfAlive(context, () -> new ErrorUtil(context).showError(e));
            }
        });
    }

    /**
     * Reads the source-language qualifiers of the APK. Runs file I/O: call it off
     * the UI thread. Used both for the standalone dialog and for a step embedded
     * in {@link MultiActionDialog}'s combined options dialog.
     */
    static List<String> loadSources(MainActivity context, File file) throws Exception {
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
            return sources;
        }
    }

    /** Builds the options as a standalone panel that a caller places into its own layout. */
    static final class Panel {
        final View view;
        private final java.util.concurrent.Callable<Request> reader;

        private Panel(View view, java.util.concurrent.Callable<Request> reader) {
            this.view = view;
            this.reader = reader;
        }

        /** Reads and validates the current values. Throws with a message to show the user. */
        Request read() throws Exception {
            return reader.call();
        }
    }

    private static ApkModule load(File file) throws java.io.IOException {
        ApkModule module = ApkModule.loadApkFile(file);
        module.setLoadDefaultFramework(false);
        return module;
    }

    private static void options(MainActivity context, List<String> sources,
                                Consumer<Request> ready) {
        MaterialAlertDialogBuilder builder = BaseDialog.builder(context);
        Context dialogContext = builder.getContext();
        Panel panel = buildPanel(context, dialogContext, sources);
        SignOptionsRow signRow = SignOptionsRow.build(context, dialogContext);
        LinearLayout column = new LinearLayout(dialogContext);
        column.setOrientation(LinearLayout.VERTICAL);
        column.addView(panel.view);
        column.addView(signRow.view);
        ScrollView scroll = new ScrollView(dialogContext);
        scroll.addView(column);
        AlertDialog dialog = DialogUtil.showHorizontal(builder
                .setTitle(R.string.apk_translate)
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.translation_start, null));
        KeyboardUtil.resizeForIme(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            Request request;
            try {
                request = panel.read();
            } catch (Exception e) {
                MpFeedback.show(context, e.getMessage(), panel.view);
                return;
            }
            request.autosign = signRow.isChecked();
            dialog.dismiss();
            ready.accept(request);
        });
    }

    /**
     * Builds the translate options as a view plus a reader that validates and saves them.
     * Used standalone (wrapped in its own dialog, above) and embedded inline in
     * {@link MultiActionDialog}'s combined options dialog.
     */
    static Panel buildPanel(MainActivity context, Context dialogContext, List<String> sources) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, 0);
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
        int saved = prefs.getInt("apk_translate_engine", addonInstalled(context) ? DEVICE : GEMINI);
        for (int i = 0; i < ENGINES.length; i++) {
            engineNames[i] = ENGINES[i] == DEVICE ? context.getString(R.string.apk_translate_device)
                    : ENGINES[i] == GEMINI ? "Gemini"
                    : ENGINES[i] == LOCAL ? "LM Studio / OpenAI"
                    : AutoTranslateClient.PROVIDER_NAMES[ENGINES[i]];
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
        TextInputLayout glossary = field(dialogContext,
                context.getString(R.string.apk_translate_glossary));
        glossary.getEditText().setSingleLine(false);
        glossary.getEditText().setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        glossary.getEditText().setText(prefs.getString("apk_translate_glossary", ""));
        TextInputLayout keep = field(dialogContext, context.getString(R.string.apk_translate_keep));
        keep.getEditText().setText(prefs.getString("apk_translate_keep", ""));
        Runnable sync = () -> {
            int p = ENGINES[selected[2]];
            boolean web = p == AutoTranslateClient.PROVIDER_GOOGLE_WEB || p == DEVICE;
            boolean ai = p == GEMINI || p == LOCAL;
            key.setVisibility(web ? View.GONE : View.VISIBLE);
            endpoint.setVisibility(web || p == GEMINI ? View.GONE : View.VISIBLE);
            glossary.setVisibility(ai ? View.VISIBLE : View.GONE);
            keep.setVisibility(ai ? View.VISIBLE : View.GONE);
            model.setVisibility(ai
                    || p == AutoTranslateClient.PROVIDER_YANDEX
                    || p == AutoTranslateClient.PROVIDER_BAIDU ? View.VISIBLE : View.GONE);
            boolean shared = p == prefs.getInt("at_provider", -1);
            key.getEditText().setText(prefs.getString("tr_key_" + p,
                    shared ? prefs.getString("at_key", "") : ""));
            endpoint.getEditText().setText(prefs.getString("tr_endpoint_" + p,
                    p == DEVICE ? "" : defaultEndpoint(p)));
            model.getEditText().setText(prefs.getString("tr_model_" + p,
                    p == GEMINI ? AiTranslator.GEMINI_MODEL : ""));
        };
        add(column, MpFields.exposedSelect(dialogContext,
                context.getString(R.string.translation_provider), engineNames, engine, i -> {
                    selected[2] = i;
                    sync.run();
                }));
        add(column, key);
        add(column, endpoint);
        add(column, model);
        add(column, glossary);
        add(column, keep);
        sync.run();

        MaterialCheckBox missingOnly = new MaterialCheckBox(dialogContext);
        missingOnly.setText(R.string.apk_translate_missing_only);
        missingOnly.setChecked(true);
        AppFont.applyTo(missingOnly);
        column.addView(missingOnly);
        MaterialCheckBox review = new MaterialCheckBox(dialogContext);
        review.setText(R.string.apk_translate_review);
        review.setChecked(prefs.getBoolean("apk_translate_review", true));
        AppFont.applyTo(review);
        column.addView(review);

        return new Panel(column, () -> {
            Request request = new Request();
            request.sourceQualifiers = sources.get(selected[0]);
            String language = request.sourceQualifiers.isEmpty() ? "en"
                    : ArscTranslationEngine.toTranslationLanguageCode(request.sourceQualifiers);
            request.sourceLanguage = language.equals("iw") ? "he" : language;
            request.context = context.getApplicationContext();
            request.target = TARGETS[selected[1]];
            request.provider = ENGINES[selected[2]];
            request.key = text(key.getEditText());
            request.endpoint = text(endpoint.getEditText());
            if (request.provider == DEVICE && !addonInstalled(context)) {
                throw new IllegalStateException(context.getString(R.string.apk_translate_addon_missing));
            }
            if (request.endpoint.isEmpty() && request.provider != DEVICE) {
                request.endpoint = defaultEndpoint(request.provider);
            }
            request.model = text(model.getEditText());
            request.missingOnly = missingOnly.isChecked();
            request.review = review.isChecked();
            request.glossary = text(glossary.getEditText());
            request.keep = text(keep.getEditText());
            if (ArscTranslationEngine.normalizeRawQualifiers(request.sourceQualifiers)
                    .equals(targetQualifiers(request.target))) {
                throw new IllegalStateException(context.getString(R.string.apk_translate_same_language));
            }
            int p = request.provider;
            SharedPreferences.Editor editor = prefs.edit()
                    .putString("apk_translate_target", request.target)
                    .putInt("apk_translate_engine", p)
                    .putString("apk_translate_glossary", request.glossary)
                    .putString("apk_translate_keep", request.keep)
                    .putBoolean("apk_translate_review", request.review)
                    .putString("tr_key_" + p, request.key)
                    .putString("tr_endpoint_" + p, request.endpoint)
                    .putString("tr_model_" + p, request.model);
            if (!request.ai()) {
                editor.putInt("at_provider", p)
                        .putString("at_key", request.key)
                        .putString("at_endpoint", request.endpoint)
                        .putString("at_model", request.model);
            }
            editor.apply();
            return request;
        });
    }

    /** The add-on must have the same signature as this app. */
    private static boolean addonInstalled(Context context) {
        return context.getPackageManager().checkSignatures(context.getPackageName(), ADDON)
                == android.content.pm.PackageManager.SIGNATURE_MATCH;
    }

    private static List<String> sendToAddon(List<String> chunk, Request request) throws Exception {
        Bundle extras = new Bundle();
        extras.putString("source", request.sourceLanguage);
        extras.putString("target", request.target);
        extras.putStringArray("texts", chunk.toArray(new String[0]));
        Bundle result = request.context.getContentResolver().call(
                Uri.parse("content://" + ADDON), "translate", null, extras);
        if (result == null || result.getString("error") != null) {
            throw new java.io.IOException(result == null ? ADDON : result.getString("error"));
        }
        return Arrays.asList(result.getStringArray("texts"));
    }

    private static String defaultEndpoint(int provider) {
        if (provider == GEMINI) return AiTranslator.GEMINI_ENDPOINT;
        if (provider == LOCAL) return AiTranslator.LOCAL_ENDPOINT;
        return AutoTranslateClient.defaultEndpoint(provider);
    }

    private static void start(MainActivity context, File file, SplitBundleTools.Session session,
                              Request request) {
        if (session != null) {
            SplitBundleTools.BundleWork work = (s, pm) -> {
                Stats stats = new Stats();
                for (int i = 0; i < s.entries.size(); i++) {
                    pm.control().checkpoint();
                    File source = s.current(i);
                    File output = new File(source.getParentFile(), "translated.apk");
                    if (translate(context, source, output, request, pm, stats)) {
                        //noinspection ResultOfMethodCallIgnored
                        output.setLastModified(Math.max(System.currentTimeMillis(),
                                source.lastModified() + 1000));
                    }
                }
                if (stats.applied == 0) {
                    throw new IllegalStateException(
                            context.getString(R.string.apk_translate_nothing));
                }
            };
            if (request.autosign) {
                SignWrapper.requireAuth(context, signer -> SplitBundleTools.runAll(context, session,
                        "_" + request.target, work, signer, null));
            } else {
                SplitBundleTools.runAll(context, session, "_" + request.target, work, null, null);
            }
        } else if (request.autosign) {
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
                if (!translate(context, file, output, request, pm, stats)) {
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
                if (!pm.isCancelling() && !(e instanceof CancellationException)) {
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
    static boolean translate(MainActivity context, File input, File output, Request request,
                             ProgressManager pm, Stats stats) throws Exception {
        pm.setText(input.getName());
        String targetQualifiers = targetQualifiers(request.target);
        try (ApkModule module = load(input)) {
            TableBlock table = module.getTableBlock();
            if (table == null) return false;
            // A language split has no default strings, so collect() returns nothing for it.
            List<ResourceStrings.Unit> units = new ArrayList<>(ResourceStrings.collect(table,
                    request.sourceQualifiers, targetQualifiers, request.missingOnly,
                    request.ai() && request.target.equals("he")));
            units.removeIf(unit -> !translatable(unit.source));
            if (units.isEmpty()) return false;
            if (request.ai()) translateWithModel(module, units, request, pm);
            else translateWithEngine(units, request, pm);
            pm.control().checkpoint();
            if (request.review && !TranslationReviewDialog.review(context, units, pm)) {
                throw new CancellationException(context.getString(R.string.apk_translate_cancelled));
            }
            int applied = ResourceStrings.apply(table, units, request.sourceQualifiers,
                    targetQualifiers);
            if (applied == 0) return false;
            stats.applied += applied;
            for (ResourceStrings.Unit unit : units) {
                if (unit.result == null) stats.kept++;
            }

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

    private static void translateWithEngine(List<ResourceStrings.Unit> units, Request request,
                                            ProgressManager pm) throws Exception {
        List<String> texts = new ArrayList<>();
        for (ResourceStrings.Unit unit : units) texts.add(unit.source);
        if (request.provider == DEVICE) {
            pm.setText(request.context.getString(R.string.apk_translate_device_wait));
        }
        Map<String, String> results = request(texts, request, pm);
        for (ResourceStrings.Unit unit : units) {
            unit.result = check(unit.source, results.get(unit.source));
            unit.failed = unit.result == null;
        }
    }

    private static void translateWithModel(ApkModule module, List<ResourceStrings.Unit> units,
                                           Request request, ProgressManager pm) throws Exception {
        String language = Locale.forLanguageTag(request.target).getDisplayLanguage(Locale.ENGLISH);
        AiTranslator ai = new AiTranslator(request.provider == GEMINI, request.endpoint,
                request.key, request.model, pm.control());
        List<String> terms = new ArrayList<>(Arrays.asList(request.keep.split("[,\n]")));
        String appName = module.getPackageName();

        List<String> samples = new ArrayList<>();
        for (ResourceStrings.Unit unit : units) {
            if (samples.size() >= 80) break;
            if (unit.source.length() < 120 && !samples.contains(unit.source)) samples.add(unit.source);
        }
        pm.setText(String.valueOf(appName));
        String profile = ai.analyze(appName, language, samples);
        if (!request.glossary.isEmpty()) {
            profile += "\nGlossary that you must use:\n" + request.glossary;
        }

        Map<Integer, String> uses = ContextIndex.build(module);
        List<AiTranslator.Item> items = new ArrayList<>();
        List<TokenProtector> protectors = new ArrayList<>();
        List<String> cacheKeys = new ArrayList<>();
        // Position in units of each item that the cache does not have.
        List<Integer> pending = new ArrayList<>();
        for (int i = 0; i < units.size(); i++) {
            ResourceStrings.Unit unit = units.get(i);
            String quantity = unit.quantity();
            String cacheKey = request.provider + "|" + request.model + "|" + request.target + "|"
                    + unit.type + "|" + unit.name + "|" + quantity + "|" + unit.source;
            String cached = CACHE.get(cacheKey);
            if (cached != null) {
                unit.result = cached;
                continue;
            }
            TokenProtector protector = TokenProtector.protect(unit.source, terms);
            String context = "name=" + unit.name + "; type=" + unit.type
                    + (quantity == null ? "" : "; quantity=" + quantity)
                    + (uses.containsKey(unit.resourceId)
                    ? "; shown in " + uses.get(unit.resourceId) : "");
            items.add(new AiTranslator.Item(protector.protectedText, context));
            protectors.add(protector);
            cacheKeys.add(cacheKey);
            pending.add(i);
        }

        Map<Integer, String> replies = ai.translate(items, language, profile, (done, total) -> {
            pm.setProgress(done * 90 / total, 100);
            pm.setText(done + " / " + total);
        });
        List<Integer> invalid = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            if (!accept(units.get(pending.get(i)), protectors.get(i), replies.get(i),
                    cacheKeys.get(i))) {
                invalid.add(i);
            }
        }
        if (invalid.isEmpty()) return;
        Map<Integer, String> repaired = ai.repair(items, invalid, language, profile);
        for (int i : invalid) {
            ResourceStrings.Unit unit = units.get(pending.get(i));
            unit.failed = !accept(unit, protectors.get(i), repaired.get(i), cacheKeys.get(i));
        }
    }

    private static boolean accept(ResourceStrings.Unit unit, TokenProtector protector, String reply,
                                  String cacheKey) {
        String restored = protector.restore(reply);
        if (restored == null || restored.trim().isEmpty()) return false;
        unit.result = restored;
        CACHE.put(cacheKey, restored);
        return true;
    }

    private static Map<String, String> request(List<String> texts, Request request, ProgressManager pm)
            throws Exception {
        String prefix = request.provider + "|" + request.model + "|" + request.target + "|";
        List<String> missing = new ArrayList<>();
        for (String text : texts) {
            if (!CACHE.containsKey(prefix + text) && !missing.contains(text)) missing.add(text);
        }
        int size = request.provider == DEVICE ? 25 : AutoTranslateClient.batchSize(request.provider);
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
        if (request.provider == DEVICE) return sendToAddon(chunk, request);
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
    static String check(String source, String translation) {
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
