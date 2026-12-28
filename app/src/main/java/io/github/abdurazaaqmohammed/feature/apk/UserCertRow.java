package io.github.abdurazaaqmohammed.feature.apk;

import android.app.Activity;
import android.util.TypedValue;
import android.view.View;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.preference.PreferenceManager;


import java.io.File;
import java.util.List;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.ui.common.base.BaseDialog;
import io.github.abdurazaaqmohammed.ui.common.util.AppFont;
import io.github.abdurazaaqmohammed.ui.common.util.DialogUtil;
import io.github.abdurazaaqmohammed.util.misc.AppExecutors;

/**
 * The "trusts user certificates" value of an APK info screen. A tap on the answer
 * scans the code for a certificate check of its own.
 */
final class UserCertRow {

    private static final String KEY_SHOW = "show_user_cert_on_info";

    private UserCertRow() {
    }

    static boolean enabled(Activity context) {
        return PreferenceManager.getDefaultSharedPreferences(context).getBoolean(KEY_SHOW, false);
    }

    /** {@code apks} holds the base APK first, then the split APKs. */
    static void bind(Activity context, TextView value, List<File> apks) {
        value.setText(R.string.loading);
        AppExecutors.io().execute(() -> {
            try {
                // The manifest of the base APK names the network configuration.
                boolean trusts = UserCertPatcher.check(apks.get(0), false).networkConfig;
                AppExecutors.runOnUiIfAlive(context, () -> {
                    value.setText(trusts ? R.string.user_cert_trust_yes : R.string.user_cert_trust_no);
                    // The whole row opens the details, as the signature row does.
                    View row = (View) value.getParent();
                    TypedValue ripple = new TypedValue();
                    row.getContext().getTheme().resolveAttribute(
                            android.R.attr.selectableItemBackground, ripple, true);
                    row.setBackgroundResource(ripple.resourceId);
                    row.setFocusable(true);
                    View.OnClickListener open = v -> showCodeCheck(context, apks);
                    row.setOnClickListener(open);
                    value.setOnClickListener(open);
                });
            } catch (Exception e) {
                AppExecutors.runOnUiIfAlive(context, () -> value.setText("\u2014"));
            }
        });
    }

    private static void showCodeCheck(Activity context, List<File> apks) {
        AlertDialog dialog = DialogUtil.showHorizontal(BaseDialog.builder(context)
                .setTitle(R.string.check_user_certs_title)
                .setMessage(R.string.loading)
                .setPositiveButton(android.R.string.ok, null));
        AppFont.applyTo(dialog.findViewById(android.R.id.message));
        AppExecutors.io().execute(() -> {
            int text;
            try {
                boolean found = false;
                for (File apk : apks) {
                    if (UserCertPatcher.check(apk, true).codeChecks) {
                        found = true;
                        break;
                    }
                }
                text = found ? R.string.check_user_certs_code_found
                        : R.string.check_user_certs_code_not_found;
            } catch (Exception | OutOfMemoryError e) {
                text = R.string.check_user_certs_code_failed;
            }
            int result = text;
            AppExecutors.runOnUiIfAlive(context, () -> {
                if (dialog.isShowing()) dialog.setMessage(context.getString(result));
            });
        });
    }
}
