package io.github.abdurazaaqmohammed.feature.apk;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.preference.PreferenceManager;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;

import java.io.File;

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

        // No dedicated row for this in the main Settings screen (it is a custom,
        // non-preference-framework screen) - saved directly here instead, same as
        // "sign automatically" has no Settings-screen row of its own either.
        SharedPreferences settings = PreferenceManager.getDefaultSharedPreferences(context);
        MaterialSwitch showOnInfo = new MaterialSwitch(dialogContext);
        showOnInfo.setText(R.string.check_user_certs_show_on_info);
        showOnInfo.setChecked(settings.getBoolean("show_user_cert_on_info", false));
        showOnInfo.setPadding(0, top, 0, 0);
        AppFont.applyTo(showOnInfo);
        showOnInfo.setOnCheckedChangeListener((button, checked) ->
                settings.edit().putBoolean("show_user_cert_on_info", checked).apply());
        column.addView(showOnInfo);

        AlertDialog dialog = DialogUtil.showHorizontal(builder
                .setTitle(R.string.check_user_certs_title)
                .setView(column)
                .setPositiveButton(android.R.string.ok, null));

        AppExecutors.io().execute(() -> {
            try {
                UserCertPatcher.TrustCheck result = UserCertPatcher.check(file, false);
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
                    UserCertPatcher.TrustCheck result = UserCertPatcher.check(file, true);
                    AppExecutors.runOnUiIfAlive(context, () -> {
                        if (!dialog.isShowing()) return;
                        codeResult.setVisibility(View.VISIBLE);
                        codeResult.setText(result.codeChecks
                                ? R.string.check_user_certs_code_found
                                : R.string.check_user_certs_code_not_found);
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
