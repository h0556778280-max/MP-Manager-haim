package io.github.abdurazaaqmohammed.feature.apk;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import androidx.appcompat.app.AlertDialog;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;
import com.reandroid.apk.ApkModule;
import com.reandroid.arsc.chunk.TableBlock;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.feature.apk.translate.HebrewTranslator;
import io.github.abdurazaaqmohammed.feature.apk.translate.MlKitTranslator;
import io.github.abdurazaaqmohammed.feature.apk.translate.PoolStrings;
import io.github.abdurazaaqmohammed.re.apk.SignWrapper;
import io.github.abdurazaaqmohammed.re.translation.TranslationPlaceholderChecker;
import io.github.abdurazaaqmohammed.ui.common.base.BaseDialog;
import io.github.abdurazaaqmohammed.ui.common.components.MpFeedback;
import io.github.abdurazaaqmohammed.ui.common.components.MpFields;
import io.github.abdurazaaqmohammed.ui.common.util.DialogUtil;
import io.github.abdurazaaqmohammed.ui.common.util.KeyboardUtil;
import io.github.abdurazaaqmohammed.ui.common.util.UiButtons;
import io.github.abdurazaaqmohammed.ui.editor.FilePickerDialog;
import io.github.abdurazaaqmohammed.ui.main.MainActivity;
import io.github.abdurazaaqmohammed.util.io.FileUtils;
import io.github.abdurazaaqmohammed.util.io.ProgressManager;
import io.github.abdurazaaqmohammed.util.misc.AppExecutors;
import io.github.abdurazaaqmohammed.util.misc.ErrorUtil;
import io.github.abdurazaaqmohammed.utils.ApkZipAlignUtil;

/**
 * Translates the default strings of an APK or a split bundle into Hebrew. The
 * method is that of APK Translator AI: see {@link HebrewTranslator}.
 */
final class ApkTranslateDialog {

    private static final String PREFS = "translation_prefs";
    private static final Pattern TAG = Pattern.compile("</?[A-Za-z][^<>]*>");

    static final class Request {
        Context context;
        boolean offline;
        String key;
        boolean autosign = true;
        boolean replace;
    }

    static final class Stats {
        int applied;
        int kept;
    }

    private ApkTranslateDialog() {
    }

    static void show(MainActivity context, File file, SplitBundleTools.Session session) {
        options(context, request -> start(context, file, session, request));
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

    private static void options(MainActivity context, Consumer<Request> ready) {
        MaterialAlertDialogBuilder builder = BaseDialog.builder(context);
        Context dialogContext = builder.getContext();
        Panel panel = buildPanel(context, dialogContext);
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
            request.replace = signRow.isReplace();
            dialog.dismiss();
            ready.accept(request);
        });
    }

    /**
     * Builds the translate options as a view plus a reader that validates and saves them.
     * Used standalone (wrapped in its own dialog, above) and embedded inline in
     * {@link MultiActionDialog}'s combined options dialog.
     */
    static Panel buildPanel(MainActivity context, Context dialogContext) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, 0);
        LinearLayout column = new LinearLayout(dialogContext);
        column.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(12 * dialogContext.getResources().getDisplayMetrics().density);
        column.setPadding(pad, pad / 2, pad, 0);

        String[] modes = {context.getString(R.string.apk_translate_device),
                context.getString(R.string.apk_translate_online)};
        final boolean[] offline = {prefs.getBoolean("apk_translate_offline", true)};
        TextInputLayout key = field(dialogContext, context.getString(R.string.translation_api_key));
        key.getEditText().setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        // The preference name of the Gemini key does not change.
        key.getEditText().setText(prefs.getString("tr_key_-1", ""));
        key.setVisibility(offline[0] ? View.GONE : View.VISIBLE);

        MaterialButton installModel = UiButtons.create(dialogContext,
                R.string.apk_translate_install_model, UiButtons.Variant.OUTLINED);
        installModel.setVisibility(showInstallModel(context, offline[0]) ? View.VISIBLE : View.GONE);
        installModel.setOnClickListener(v -> chooseModelFile(context, installModel));

        add(column, MpFields.exposedSelect(dialogContext,
                context.getString(R.string.translation_provider), modes, offline[0] ? 0 : 1, i -> {
                    offline[0] = i == 0;
                    key.setVisibility(offline[0] ? View.GONE : View.VISIBLE);
                    installModel.setVisibility(showInstallModel(context, offline[0]) ? View.VISIBLE : View.GONE);
                }));
        add(column, key);
        add(column, installModel);

        return new Panel(column, () -> {
            Request request = new Request();
            request.context = context.getApplicationContext();
            request.offline = offline[0];
            request.key = text(key.getEditText());
            if (!request.offline && request.key.isEmpty()) {
                throw new IllegalStateException(context.getString(R.string.apk_translate_key_missing));
            }
            prefs.edit()
                    .putBoolean("apk_translate_offline", request.offline)
                    .putString("tr_key_-1", request.key)
                    .apply();
            return request;
        });
    }

    private static List<String> translateOffline(List<String> texts, Context context) throws Exception {
        return MlKitTranslator.translate(context, "en", "he", texts);
    }

    /** Whether to offer installing the model: offline mode chosen and not installed yet. */
    private static boolean showInstallModel(MainActivity context, boolean offline) {
        return offline && !MlKitTranslator.isModelInstalled(context.getApplicationContext());
    }

    /**
     * Lets the user pick a file holding the English-Hebrew model (for instance the
     * APK Translator AI app) and installs it, so translating offline needs no download.
     */
    private static void chooseModelFile(MainActivity context, MaterialButton button) {
        FilePickerDialog.Properties properties = new FilePickerDialog.Properties();
        properties.root = Environment.getExternalStorageDirectory();
        properties.extensions = new String[]{"apk", "zip"};
        properties.preferenceKey = "apk_translate_model_file";
        FilePickerDialog picker = new FilePickerDialog(context, properties);
        picker.setTitle(context.getString(R.string.apk_translate_install_model));
        picker.setDialogSelectionListener(paths -> {
            if (paths == null || paths.length == 0) return;
            File source = new File(paths[0]);
            AppExecutors.io().execute(() -> {
                try {
                    MlKitTranslator.installModel(context.getApplicationContext(), source);
                    AppExecutors.runOnUiIfAlive(context, () -> {
                        button.setVisibility(View.GONE);
                        MpFeedback.show(context, context.getString(R.string.saved), null);
                    });
                } catch (Exception e) {
                    AppExecutors.runOnUiIfAlive(context, () -> new ErrorUtil(context).showError(e));
                }
            });
        });
        picker.show();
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
                        "_he", work, signer, null, request.replace));
            } else {
                SplitBundleTools.runAll(context, session, "_he", work, null, null, request.replace);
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
                    new File(file.getParentFile(), stem + "_he.apk"));
            try {
                Stats stats = new Stats();
                if (!translate(context, file, output, request, pm, stats)) {
                    throw new IllegalStateException(context.getString(R.string.apk_translate_nothing));
                }
                pm.control().checkpoint();
                if (signer != null) signer.signApk(output, pm, 90, 100);
                output = FileUtils.finishOutput(file, output, request.replace);
                File saved = output;
                AppExecutors.runOnUiIfAlive(context, () -> {
                    MpFeedback.show(context, context.getString(R.string.apk_translate_done,
                                    stats.applied, stats.kept, saved.getName()),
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
        try (ApkModule module = load(input)) {
            TableBlock table = module.getTableBlock();
            if (table == null) return false;
            // A language split has no default strings, so collect() returns nothing for it.
            Map<Integer, String> texts = PoolStrings.collect(table);
            if (texts.isEmpty()) return false;
            if (request.offline) {
                pm.setText(context.getString(R.string.apk_translate_device_wait));
            }
            HebrewTranslator translator = new HebrewTranslator(request.key,
                    request.offline ? chunk -> translateOffline(chunk, request.context) : null,
                    pm.control());
            Map<Integer, String> translations;
            try {
                translations = translator.translate(texts, (done, total) -> {
                    pm.setProgress(done * 90 / total, 100);
                    pm.setText(done + " / " + total);
                });
            } catch (HebrewTranslator.FatalException e) {
                if (!e.network) throw e;
                throw new java.io.IOException(
                        context.getString(R.string.apk_translate_no_network), e);
            }
            pm.control().checkpoint();
            translations.entrySet().removeIf(
                    item -> !safe(texts.get(item.getKey()), item.getValue()));
            if (translations.isEmpty()) return false;
            PoolStrings.apply(table, translations);
            stats.applied += translations.size();
            stats.kept += texts.size() - translations.size();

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

    /** A translation with changed placeholders or tags can stop the app. */
    private static boolean safe(String source, String translation) {
        if (translation.trim().isEmpty() || translation.equals(source)) return false;
        TranslationPlaceholderChecker.Issue issue =
                TranslationPlaceholderChecker.inspect(source, translation);
        return issue == null && tags(source).equals(tags(translation));
    }

    private static List<String> tags(String text) {
        List<String> tags = new ArrayList<>();
        Matcher matcher = TAG.matcher(text);
        while (matcher.find()) tags.add(matcher.group());
        java.util.Collections.sort(tags);
        return tags;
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

    private static String text(EditText input) {
        return String.valueOf(input.getText()).trim();
    }
}
