package io.github.abdurazaaqmohammed.feature.apk;

import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.util.Collections;
import java.util.List;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.ui.common.base.BaseDialog;
import io.github.abdurazaaqmohammed.ui.common.util.AppFont;
import io.github.abdurazaaqmohammed.ui.common.util.DialogUtil;
import io.github.abdurazaaqmohammed.ui.common.util.UiButtons;
import io.github.abdurazaaqmohammed.ui.main.MainActivity;
import io.github.abdurazaaqmohammed.util.misc.AppExecutors;
import io.github.abdurazaaqmohammed.util.misc.ErrorUtil;

/**
 * Reads an APK, without changing it, to show whether it already trusts
 * user-installed certificates. See {@link UserCertPatcher#check}.
 */
final class CheckUserCertsDialog {

    private CheckUserCertsDialog() {
    }

    static void show(MainActivity context, File file) {
        show(context, Collections.singletonList(file), null);
    }

    /** {@code apks} holds every APK file to check: one file, or a whole split bundle. */
    static void show(MainActivity context, List<File> apks) {
        show(context, apks, null);
    }

    /**
     * {@code apks} holds every APK file to check: one file, or a whole split bundle.
     * {@code onClose}, when given, runs once the dialog closes, whether or not the
     * user ran the deep check: use it to remove a temporary folder {@code apks} came from.
     */
    static void show(MainActivity context, List<File> apks, Runnable onClose) {
        MaterialAlertDialogBuilder builder = BaseDialog.builder(context);
        Context dialogContext = builder.getContext();
        float density = dialogContext.getResources().getDisplayMetrics().density;
        int pad = Math.round(12 * density);
        int top = Math.round(8 * density);
        LinearLayout column = new LinearLayout(dialogContext);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(pad, 0, pad, 0);

        TextView networkResult = new TextView(dialogContext);
        networkResult.setText(R.string.loading);
        AppFont.applyTo(networkResult);
        column.addView(networkResult);

        TextView codeResult = new TextView(dialogContext);
        codeResult.setVisibility(View.GONE);
        codeResult.setPadding(0, top, 0, 0);
        AppFont.applyTo(codeResult);
        column.addView(codeResult);

        MaterialButton deepButton = UiButtons.create(dialogContext,
                R.string.check_user_certs_run_deep, UiButtons.Variant.OUTLINED);
        deepButton.setPadding(deepButton.getPaddingLeft(), top, deepButton.getPaddingRight(), 0);
        column.addView(deepButton);

        AlertDialog dialog = DialogUtil.showHorizontal(builder
                .setTitle(R.string.check_user_certs_title)
                .setView(column)
                .setPositiveButton(android.R.string.ok, null));
        if (onClose != null) {
            dialog.setOnDismissListener(d -> AppExecutors.io().execute(onClose));
        }

        AppExecutors.io().execute(() -> {
            try {
                UserCertPatcher.TrustCheck result = UserCertPatcher.checkAll(apks, false);
                AppExecutors.runOnUiIfAlive(context, () -> {
                    if (!dialog.isShowing()) return;
                    networkResult.setText(result.networkConfig
                            ? R.string.check_user_certs_network_trusts
                            : R.string.check_user_certs_network_not);
                });
            } catch (Exception e) {
                AppExecutors.runOnUiIfAlive(context, () -> {
                    if (dialog.isShowing()) new ErrorUtil(context).showError(e);
                });
            }
        });

        deepButton.setOnClickListener(v -> {
            deepButton.setEnabled(false);
            deepButton.setText(R.string.loading);
            AppExecutors.io().execute(() -> {
                try {
                    UserCertPatcher.TrustCheck result = UserCertPatcher.checkAll(apks, true);
                    AppExecutors.runOnUiIfAlive(context, () -> {
                        if (!dialog.isShowing()) return;
                        codeResult.setVisibility(View.VISIBLE);
                        codeResult.setText(UserCertRow.codeText(result.codeChecks));
                        deepButton.setVisibility(View.GONE);
                    });
                } catch (Exception e) {
                    AppExecutors.runOnUiIfAlive(context, () -> {
                        if (!dialog.isShowing()) return;
                        deepButton.setEnabled(true);
                        deepButton.setText(R.string.check_user_certs_run_deep);
                        new ErrorUtil(context).showError(e);
                    });
                }
            });
        });
    }
}
