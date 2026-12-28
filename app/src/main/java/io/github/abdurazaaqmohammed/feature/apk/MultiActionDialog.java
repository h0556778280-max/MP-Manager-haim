package io.github.abdurazaaqmohammed.feature.apk;

import android.content.Context;
import android.content.SharedPreferences;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.preference.PreferenceManager;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;
import com.reandroid.apk.APKLogger;
import com.reandroid.apk.ApkModule;
import com.reandroid.apkeditor.refactor.RefactorOptions;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Future;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.feature.hardening.ApkHardener;
import io.github.abdurazaaqmohammed.feature.hardening.ManifestHardening;
import io.github.abdurazaaqmohammed.re.apk.SignWrapper;
import io.github.abdurazaaqmohammed.re.apk.loginjection.LogInjector;
import io.github.abdurazaaqmohammed.ui.common.base.BaseDialog;
import io.github.abdurazaaqmohammed.ui.common.components.MpFeedback;
import io.github.abdurazaaqmohammed.ui.common.components.MpFields;
import io.github.abdurazaaqmohammed.ui.common.util.AppFont;
import io.github.abdurazaaqmohammed.ui.common.util.DialogUtil;
import io.github.abdurazaaqmohammed.ui.common.util.KeyboardUtil;
import io.github.abdurazaaqmohammed.ui.main.ApkManifestEditor;
import io.github.abdurazaaqmohammed.ui.main.MainActivity;
import io.github.abdurazaaqmohammed.util.io.FileUtils;
import io.github.abdurazaaqmohammed.util.io.ProgressManager;
import io.github.abdurazaaqmohammed.util.misc.AppExecutors;
import io.github.abdurazaaqmohammed.util.misc.ErrorUtil;
import io.github.abdurazaaqmohammed.util.misc.ToastInjectorUtil;
import mt.modder.hub.apkCloner.util.ApkCloner;

/**
 * Runs several APK actions in a selected order and writes one signed result.
 * Each step reads the output of the step before it.
 */
final class MultiActionDialog {

    private enum Step {
        QUICK_EDIT(R.string.quick_edit, "edit"),
        OPTIMIZE(R.string.optimize_apk, "opt"),
        REFACTOR(R.string.multi_step_refactor, "refactor"),
        REMOVE_TOASTS(R.string.remove_all_toasts, "notoast"),
        CERTS(R.string.multi_step_certs, "usercert"),
        CERTS_DEEP(R.string.multi_step_certs_deep, "usercert"),
        CLONE(R.string.clone_apk, "clone"),
        TRANSLATE(R.string.apk_translate, "tr"),
        LOG_INJECT(R.string.log_inject_title, "loginject"),
        HARDEN(R.string.hardening_title, "harden");

        final int label;
        final String suffix;

        Step(int label, String suffix) {
            this.label = label;
            this.suffix = suffix;
        }
    }

    private MultiActionDialog() {
    }

    /** Selects the actions. The session is null for a single APK. */
    static void show(MainActivity context, File apk, SplitBundleTools.Session session) {
        List<Step> available = new ArrayList<>();
        for (Step step : Step.values()) {
            // A resource rename in one part of a split set breaks the other
            // parts, and manifest hardening rejects a split-required manifest
            // outright, so both are single-APK only.
            if (session == null || (step != Step.REFACTOR && step != Step.HARDEN)) {
                available.add(step);
            }
        }
        CharSequence[] names = new CharSequence[available.size()];
        boolean[] checked = new boolean[available.size()];
        for (int i = 0; i < names.length; i++) names[i] = context.getString(available.get(i).label);
        AlertDialog dialog = DialogUtil.showHorizontal(BaseDialog.builder(context)
                .setTitle(R.string.multi_actions)
                .setMultiChoiceItems(names, checked, (d, which, value) -> checked[which] = value)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, null));
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            List<Step> selected = new ArrayList<>();
            for (int i = 0; i < checked.length; i++) {
                if (checked[i]) selected.add(available.get(i));
            }
            if (selected.isEmpty()) return;
            // The deep edit includes the simple edit.
            if (selected.contains(Step.CERTS_DEEP)) selected.remove(Step.CERTS);
            dialog.dismiss();
            if (selected.contains(Step.TRANSLATE)) {
                // Reads the APK's source languages before the combined dialog
                // opens, so the translate settings can be shown inline in it.
                AppExecutors.io().execute(() -> {
                    try {
                        List<String> sources = ApkTranslateDialog.loadSources(context, apk);
                        AppExecutors.runOnUiIfAlive(context,
                                () -> showOrder(context, apk, session, selected, sources));
                    } catch (Exception e) {
                        AppExecutors.runOnUiIfAlive(context, () -> new ErrorUtil(context).showError(e));
                    }
                });
            } else {
                showOrder(context, apk, session, selected, null);
            }
        });
    }

    /** Shows the order of the actions, with each selected action's own settings inline,
     *  and lets the user change the order. */
    private static void showOrder(MainActivity context, File apk, SplitBundleTools.Session session,
                                  List<Step> steps, List<String> translateSources) {
        String oldPackage;
        try (ApkModule module = ApkModule.loadApkFile(apk)) {
            oldPackage = module.getAndroidManifest().getPackageName();
        } catch (Exception e) {
            new ErrorUtil(context).showError(e);
            return;
        }
        MaterialAlertDialogBuilder builder = BaseDialog.builder(context);
        Context dialogContext = builder.getContext();
        float density = dialogContext.getResources().getDisplayMetrics().density;
        int pad = Math.round(12 * density);
        LinearLayout column = new LinearLayout(dialogContext);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(pad, 0, pad, 0);
        LinearLayout list = new LinearLayout(dialogContext);
        list.setOrientation(LinearLayout.VERTICAL);
        column.addView(list);
        fillList(dialogContext, list, steps);

        EditText input = null;
        TextInputLayout field = null;
        if (steps.contains(Step.CLONE)) {
            field = MpFields.outlinedText(dialogContext,
                    context.getString(R.string.clone_apk), null, false);
            input = field.getEditText();
            input.setText(ApkCloner.changeEndCharacter(oldPackage));
            column.addView(field);
        }
        TextInputLayout packageField = field;
        EditText packageInput = input;

        QuickEditPanel quickPanel = null;
        if (steps.contains(Step.QUICK_EDIT)) {
            try {
                quickPanel = new QuickEditPanel(context, dialogContext, apk, !steps.contains(Step.CLONE),
                        session == null);
            } catch (Exception e) {
                new ErrorUtil(context).showError(e);
                return;
            }
            column.addView(sectionLabel(dialogContext, context.getString(R.string.quick_edit)));
            column.addView(quickPanel.view);
        }
        QuickEditPanel finalQuickPanel = quickPanel;

        ApkTranslateDialog.Panel translatePanel = null;
        if (steps.contains(Step.TRANSLATE) && translateSources != null) {
            column.addView(sectionLabel(dialogContext, context.getString(R.string.apk_translate)));
            translatePanel = ApkTranslateDialog.buildPanel(context, dialogContext, translateSources);
            column.addView(translatePanel.view);
        }
        ApkTranslateDialog.Panel finalTranslatePanel = translatePanel;

        SignOptionsRow signRow = SignOptionsRow.build(context, dialogContext);
        column.addView(signRow.view);

        AlertDialog dialog = DialogUtil.showHorizontal(builder
                .setTitle(R.string.multi_order_title)
                .setView(KeyboardUtil.boundedScroll(dialogContext, column))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.multi_run, null));
        KeyboardUtil.resizeForIme(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String newPackage = null;
            if (packageInput != null) {
                newPackage = packageInput.getText().toString().trim();
                if (!ApkCoexistenceCloner.isValidPackageName(newPackage)
                        || newPackage.equals(oldPackage)) {
                    packageField.setError(context.getString(R.string.invalid_pkg_name));
                    return;
                }
            }
            ApkManifestEditor.Changes edits = null;
            if (finalQuickPanel != null) {
                edits = finalQuickPanel.read();
                if (edits == null) return;
                edits.onlyExistingLabel = session != null;
            }
            ApkTranslateDialog.Request translation = null;
            if (finalTranslatePanel != null) {
                try {
                    translation = finalTranslatePanel.read();
                } catch (Exception e) {
                    MpFeedback.show(context, e.getMessage(), finalTranslatePanel.view);
                    return;
                }
            }
            dialog.dismiss();
            // A quick edit of the package name also renames the parts of a split set.
            String target = newPackage;
            ApkManifestEditor.Changes finalEdits = edits;
            ApkTranslateDialog.Request finalTranslation = translation;
            // Signing runs last: with "sign automatically" checked it asks for the
            // key password or biometric right after this dialog, same as every
            // other single-run action; unchecked, the chained result is left as is.
            if (signRow.isChecked()) {
                SignWrapper.requireAuth(context, signer -> {
                    if (session == null) {
                        runSingle(context, apk, steps, target, finalEdits, finalTranslation, signer);
                    } else {
                        runBundle(context, session, steps, target, finalEdits, finalTranslation, signer);
                    }
                });
            } else if (session == null) {
                runSingle(context, apk, steps, target, finalEdits, finalTranslation, null);
            } else {
                runBundle(context, session, steps, target, finalEdits, finalTranslation, null);
            }
        });
    }

    private static TextView sectionLabel(Context dialogContext, String text) {
        TextView label = new TextView(dialogContext);
        label.setText(text);
        label.setTypeface(null, android.graphics.Typeface.BOLD);
        AppFont.applyTo(label);
        int top = Math.round(12 * dialogContext.getResources().getDisplayMetrics().density);
        label.setPadding(0, top, 0, 0);
        return label;
    }

    private static void fillList(Context context, LinearLayout list, List<Step> steps) {
        list.removeAllViews();
        int min = Math.round(48 * context.getResources().getDisplayMetrics().density);
        for (int i = 0; i < steps.size(); i++) {
            int index = i;
            LinearLayout row = new LinearLayout(context);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            TextView name = new TextView(context);
            name.setText((i + 1) + ". " + context.getString(steps.get(i).label));
            AppFont.applyTo(name);
            row.addView(name, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(arrow(context, "\u2191", R.string.multi_move_up, i > 0, () -> {
                Collections.swap(steps, index, index - 1);
                fillList(context, list, steps);
            }), new LinearLayout.LayoutParams(min, min));
            row.addView(arrow(context, "\u2193", R.string.multi_move_down, i < steps.size() - 1, () -> {
                Collections.swap(steps, index, index + 1);
                fillList(context, list, steps);
            }), new LinearLayout.LayoutParams(min, min));
            list.addView(row);
        }
    }

    private static MaterialButton arrow(Context context, String symbol, int description,
                                        boolean enabled, Runnable action) {
        MaterialButton button = new MaterialButton(context, null,
                com.google.android.material.R.attr.borderlessButtonStyle);
        button.setText(symbol);
        button.setContentDescription(context.getString(description));
        button.setPadding(0, 0, 0, 0);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setEnabled(enabled);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private static boolean hasDex(File apk) throws IOException {
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(apk)) {
            return zip.getEntry("classes.dex") != null;
        }
    }

    /** Runs one step. Returns the input if the step has nothing to change. */
    private static File apply(MainActivity context, Step step, File input, String newPackage,
                              ApkManifestEditor.Changes edits,
                              ApkTranslateDialog.Request translation, ProgressManager pm)
            throws Exception {
        APKLogger logger = pm.getLogger();
        SharedPreferences settings = PreferenceManager.getDefaultSharedPreferences(context);
        File folder = input.getParentFile();
        switch (step) {
            case QUICK_EDIT: {
                // The editor writes in place, so it works on a copy.
                File output = FileUtils.getUnusedFile(new File(folder, "quickedit.apk"));
                FileUtils.copyFile(input, output);
                new ApkManifestEditor(context, null, null).applyQuickEdit(output, edits);
                return output;
            }
            case OPTIMIZE:
                return ApkOptimizer.optimize(context, input,
                        settings.getBoolean("delFiles", true), settings, logger);
            case REMOVE_TOASTS:
                if (!hasDex(input)) return input;
                try {
                    return ToastInjectorUtil.removeAllToasts(context, input, logger);
                } catch (IOException e) {
                    if ("No Toast calls found".equals(e.getMessage())) return input;
                    throw e;
                }
            case CERTS:
            case CERTS_DEEP: {
                File output = FileUtils.getUnusedFile(new File(folder, "usercert.apk"));
                boolean changed = UserCertPatcher.patch(input, output,
                        step == Step.CERTS_DEEP, false, logger);
                return changed ? output : input;
            }
            case REFACTOR: {
                RefactorOptions options = new RefactorOptions();
                options.inputFile = input;
                options.outputFile = FileUtils.getUnusedFile(new File(folder, "refactor.apk"));
                options.cleanMeta = settings.getBoolean("cleanMeta", true);
                options.fixTypeNames = settings.getBoolean("fixTypes", true);
                options.force = true;
                options.newCommandExecutor(logger).runCommand();
                return options.outputFile;
            }
            case CLONE: {
                String oldPackage;
                try (ApkModule module = ApkModule.loadApkFile(input)) {
                    oldPackage = module.getAndroidManifest().getPackageName();
                }
                ApkCloner cloner = new ApkCloner(context, new ApkCloner.ApkClonerCallBack() {
                    @Override public void onMessage(String message) {
                        logger.logMessage(message);
                    }
                    @Override public void onProgress(int done, int total) {
                        pm.control().checkpoint();
                    }
                });
                cloner.setPath(input.getPath(), oldPackage, newPackage);
                cloner.processApk();
                return new File(cloner.getOutApk());
            }
            case TRANSLATE: {
                File output = FileUtils.getUnusedFile(new File(folder, "translated.apk"));
                boolean changed = ApkTranslateDialog.translate(context, input, output,
                        translation, pm, new ApkTranslateDialog.Stats());
                return changed ? output : input;
            }
            case LOG_INJECT: {
                if (!hasDex(input)) return input;
                LogInjector.Options options = new LogInjector.Options();
                // Reuses whatever the dedicated Log Inject screen last saved,
                // so the two stay consistent; its own defaults otherwise.
                options.includeConstructors = settings.getBoolean("log_inject_constructors", true);
                options.includeStaticInitializers = settings.getBoolean("log_inject_static_init", false);
                options.skipLibraries = settings.getBoolean("log_inject_skip_libraries", true);
                options.includeSynthetic = settings.getBoolean("log_inject_synthetic", false);
                options.logExit = settings.getBoolean("log_inject_exit", true);
                options.logArguments = settings.getBoolean("log_inject_arguments", false);
                options.logReturnValues = settings.getBoolean("log_inject_return_values", false);
                options.logFieldReads = settings.getBoolean("log_inject_field_reads", false);
                options.logFieldWrites = settings.getBoolean("log_inject_field_writes", false);
                options.logLevel = settings.getString("log_inject_level", "d");
                options.outputMode = LogInjector.normalizeOutputMode(
                        settings.getString("log_inject_output_mode", LogInjector.OUTPUT_FILE_AND_LOGCAT));
                options.logFilePath = LogInjector.normalizeLogPath(
                        settings.getString("log_inject_log_path", LogInjector.DEFAULT_LOG_PATH));
                File workDir = new File(folder, "log_inject_" + System.nanoTime());
                LogInjector.Result result = LogInjector.inject(input, workDir, options, logger);
                return result.apk != null ? result.apk : input;
            }
            case HARDEN: {
                // Only the manifest rules (debuggable/testOnly/allowBackup/
                // cleartext): the same defaults the standalone dialog opens
                // with. The heavier bytecode rewrites (string encryption,
                // control-flow padding, debug guard) stay dialog-only, since
                // the dialog itself also leaves them unchecked by default.
                Set<ManifestHardening.Rule> rules = EnumSet.allOf(ManifestHardening.Rule.class);
                File output = FileUtils.getUnusedFile(new File(folder, "hardened.apk"));
                ApkHardener.Result result = ApkHardener.apply(context, input, rules, output);
                return result.output() != null ? result.output() : input;
            }
            default:
                return input;
        }
    }

    private static File chain(MainActivity context, List<Step> steps, File input, String newPackage,
                              ApkManifestEditor.Changes edits,
                              ApkTranslateDialog.Request translation, ProgressManager pm)
            throws Exception {
        File current = input;
        for (int i = 0; i < steps.size(); i++) {
            pm.control().checkpoint();
            String label = context.getString(steps.get(i).label);
            pm.getLogger().logMessage((i + 1) + "/" + steps.size() + " " + label);
            pm.setText(label);
            current = apply(context, steps.get(i), current, newPackage, edits, translation, pm);
        }
        return current;
    }

    private static String suffix(List<Step> steps) {
        StringBuilder result = new StringBuilder();
        for (Step step : steps) result.append('_').append(step.suffix);
        return result.toString();
    }

    private static void runBundle(MainActivity context, SplitBundleTools.Session session,
                                  List<Step> steps, String newPackage,
                                  ApkManifestEditor.Changes edits,
                                  ApkTranslateDialog.Request translation, SignWrapper signer) {
        String[] rename = null;
        String renamed = newPackage != null ? newPackage : edits == null ? null : edits.packageName;
        if (renamed != null) {
            try (ApkModule module = ApkModule.loadApkFile(session.current(session.baseIndex()))) {
                rename = new String[]{module.getAndroidManifest().getPackageName(), renamed};
            } catch (Exception e) {
                new ErrorUtil(context).showError(e);
                return;
            }
        }
        SplitBundleTools.runAll(context, session, suffix(steps), (s, pm) -> {
            for (int i = 0; i < s.entries.size(); i++) {
                File source = s.current(i);
                File result = chain(context, steps, source, newPackage, edits, translation, pm);
                if (!result.equals(source)) {
                    //noinspection ResultOfMethodCallIgnored
                    result.setLastModified(Math.max(System.currentTimeMillis(),
                            source.lastModified() + 1000));
                }
            }
        }, signer, rename);
    }

    private static void runSingle(MainActivity context, File apk, List<Step> steps,
                                  String newPackage, ApkManifestEditor.Changes edits,
                                  ApkTranslateDialog.Request translation, SignWrapper signer) {
        ProgressManager pm = new ProgressManager(context, false)
                .setOperation(R.string.multi_actions)
                .setFile(apk.getName())
                .setProgress(0, 100)
                .setCancellable(true)
                .setHideable(true)
                .show();
        Future<?> future = AppExecutors.io().submit(() -> {
            // The steps work in a private folder. Only the last result goes to the user.
            File work = new File(context.getCacheDir(), "multi_" + System.currentTimeMillis());
            File output = null;
            try {
                if (!work.mkdirs()) throw new IOException(work.getPath());
                File start = new File(work, "input.apk");
                FileUtils.copyFile(apk, start);
                File result = chain(context, steps, start, newPackage, edits, translation, pm);
                pm.control().checkpoint();
                String stem = apk.getName().replaceFirst("(?i)\\.apk$", "");
                output = FileUtils.getUnusedFile(
                        new File(apk.getParentFile(), stem + suffix(steps) + ".apk"));
                if (signer != null) {
                    signer.setControl(pm.control());
                    signer.signApk(result, output, pm, 80, 100);
                } else {
                    FileUtils.copyFile(result, output);
                }
                File saved = output;
                AppExecutors.runOnUiIfAlive(context, () -> {
                    MpFeedback.show(context, context.getString(R.string.saved) + " " + saved.getName(),
                            context.findViewById(R.id.bottomBar));
                    context.refreshAllPanes();
                });
            } catch (OutOfMemoryError oom) {
                if (output != null) //noinspection ResultOfMethodCallIgnored
                    output.delete();
                AppExecutors.runOnUiIfAlive(context, () -> new ErrorUtil(context).showError(
                        new OutOfMemoryError(context.getString(R.string.out_of_memory_operation))));
            } catch (Exception e) {
                if (output != null) //noinspection ResultOfMethodCallIgnored
                    output.delete();
                if (!pm.isCancelling()
                        && !(e instanceof java.util.concurrent.CancellationException)) {
                    AppExecutors.runOnUiIfAlive(context, () -> new ErrorUtil(context).showError(e));
                }
            } finally {
                com.reandroid.apkeditor.Util.deleteDir(work);
                pm.onFinished();
                pm.dismiss();
            }
        });
        pm.bindFuture(future);
    }
}
