package io.github.abdurazaaqmohammed.feature.apk;

import android.content.Context;
import android.widget.CheckBox;
import android.widget.LinearLayout;

import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.util.concurrent.Future;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.re.apk.SignWrapper;
import io.github.abdurazaaqmohammed.ui.common.base.BaseDialog;
import io.github.abdurazaaqmohammed.ui.common.components.MpFeedback;
import io.github.abdurazaaqmohammed.ui.common.util.AppFont;
import io.github.abdurazaaqmohammed.ui.common.util.DialogUtil;
import io.github.abdurazaaqmohammed.ui.main.MainActivity;
import io.github.abdurazaaqmohammed.util.io.FileUtils;
import io.github.abdurazaaqmohammed.util.io.ProgressManager;
import io.github.abdurazaaqmohammed.util.misc.AppExecutors;
import io.github.abdurazaaqmohammed.util.misc.ErrorUtil;

/** Options for {@link UserCertPatcher}. */
final class UserCertDialog {

    interface Options {
        void start(boolean deep, boolean debuggable, boolean autosign, boolean replace);
    }

    private UserCertDialog() {
    }

    static void ask(MainActivity context, Options options) {
        MaterialAlertDialogBuilder builder = BaseDialog.builder(context);
        Context dialogContext = builder.getContext();
        LinearLayout column = new LinearLayout(dialogContext);
        column.setOrientation(LinearLayout.VERTICAL);
        float density = dialogContext.getResources().getDisplayMetrics().density;
        column.setPadding(Math.round(12 * density), 0, Math.round(12 * density), 0);
        CheckBox deep = box(dialogContext, column, R.string.user_certs_deep);
        CheckBox debuggable = box(dialogContext, column, R.string.user_certs_debuggable);
        SignOptionsRow signRow = SignOptionsRow.build(context, dialogContext);
        column.addView(signRow.view);
        DialogUtil.showHorizontal(builder
                .setTitle(R.string.user_certs_title)
                .setMessage(R.string.user_certs_message)
                .setView(column)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (d, w) ->
                        options.start(deep.isChecked(), debuggable.isChecked(), signRow.isChecked(),
                                signRow.isReplace())));
    }

    private static CheckBox box(Context context, LinearLayout parent, int label) {
        MaterialCheckBox box = new MaterialCheckBox(context);
        box.setText(label);
        AppFont.applyTo(box);
        parent.addView(box);
        return box;
    }

    /** Patches one APK and writes NAME_usercert.apk next to it, or replaces it in place. */
    static void show(MainActivity context, File file) {
        ask(context, (deep, debuggable, autosign, replace) -> {
            if (autosign) {
                SignWrapper.requireAuth(context,
                        signer -> run(context, file, deep, debuggable, signer, replace));
            } else {
                run(context, file, deep, debuggable, null, replace);
            }
        });
    }

    private static void run(MainActivity context, File file, boolean deep, boolean debuggable,
                            SignWrapper signer, boolean replace) {
        ProgressManager pm = new ProgressManager(context, false)
                .setOperation(R.string.user_certs_title)
                .setFile(file.getName())
                .setProgress(0, 100)
                .setCancellable(true)
                .setHideable(true)
                .show();
        Future<?> future = AppExecutors.io().submit(() -> {
            String stem = file.getName().replaceFirst("(?i)\\.apk$", "");
            File output = FileUtils.getUnusedFile(
                    new File(file.getParentFile(), stem + "_usercert.apk"));
            try {
                UserCertPatcher.patch(file, output, deep, debuggable, pm.getLogger());
                pm.control().checkpoint();
                if (signer != null && output.isFile()) signer.signApk(output, pm, 75, 100);
                output = FileUtils.finishOutput(file, output, replace);
                File saved = output;
                AppExecutors.runOnUiIfAlive(context, () -> {
                    MpFeedback.show(context, context.getString(R.string.saved) + " " + saved.getName(),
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
}
