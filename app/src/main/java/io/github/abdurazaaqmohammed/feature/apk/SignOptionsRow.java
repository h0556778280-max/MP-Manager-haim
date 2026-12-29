package io.github.abdurazaaqmohammed.feature.apk;

import android.content.SharedPreferences;
import android.view.Gravity;
import android.widget.LinearLayout;

import androidx.preference.PreferenceManager;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.checkbox.MaterialCheckBox;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.ui.common.util.AppFont;
import io.github.abdurazaaqmohammed.ui.common.util.UiButtons;
import io.github.abdurazaaqmohammed.ui.main.MainActivity;

/**
 * The "sign automatically" checkbox plus a button that opens the signing settings, and the
 * "replace existing file" checkbox. This is the same row the original single-APK clone dialog
 * shows, shared here so every dialog that writes its own APK and can sign the result offers
 * the same choices.
 */
final class SignOptionsRow {
    final LinearLayout view;
    private final MaterialCheckBox autosign;
    private final MaterialCheckBox replace;

    private SignOptionsRow(LinearLayout view, MaterialCheckBox autosign, MaterialCheckBox replace) {
        this.view = view;
        this.autosign = autosign;
        this.replace = replace;
    }

    /** Whether the user left "sign automatically" checked. Saved as soon as it changes. */
    boolean isChecked() {
        return autosign.isChecked();
    }

    /** Whether the action should replace the existing file instead of creating a new one. */
    boolean isReplace() {
        return replace.isChecked();
    }

    static SignOptionsRow build(MainActivity context, android.content.Context dialogContext) {
        LinearLayout column = new LinearLayout(dialogContext);
        column.setOrientation(LinearLayout.VERTICAL);

        LinearLayout row = new LinearLayout(dialogContext);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int top = Math.round(8 * dialogContext.getResources().getDisplayMetrics().density);
        row.setPadding(0, top, 0, 0);
        column.addView(row);

        SharedPreferences settings = PreferenceManager.getDefaultSharedPreferences(context);
        MaterialCheckBox autosign = new MaterialCheckBox(dialogContext);
        autosign.setText(R.string.auto_sign);
        autosign.setChecked(settings.getBoolean("autosign", true));
        AppFont.applyTo(autosign);
        autosign.setOnCheckedChangeListener((button, checked) ->
                settings.edit().putBoolean("autosign", checked).apply());
        row.addView(autosign, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        MaterialButton signSettings = UiButtons.create(dialogContext,
                R.string.sign_set, R.drawable.baseline_settings_24, UiButtons.Variant.OUTLINED);
        signSettings.setOnClickListener(context.uiHelper.showSignSettingsDialog());
        row.addView(signSettings);

        MaterialCheckBox replace = new MaterialCheckBox(dialogContext);
        replace.setText(R.string.replace_existing_file);
        replace.setChecked(settings.getBoolean("replace_output", false));
        AppFont.applyTo(replace);
        replace.setOnCheckedChangeListener((button, checked) ->
                settings.edit().putBoolean("replace_output", checked).apply());
        column.addView(replace);

        return new SignOptionsRow(column, autosign, replace);
    }
}
