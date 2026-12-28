package io.github.abdurazaaqmohammed.feature.apk;

import android.app.Activity;
import android.content.Context;
import android.os.Environment;
import android.text.TextUtils;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputLayout;
import com.reandroid.apk.ApkModule;
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock;

import java.io.File;
import java.io.IOException;

import io.github.abdurazaaqmohammed.ui.editor.FilePickerDialog;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.ui.common.components.MpFields;
import io.github.abdurazaaqmohammed.ui.common.util.AppFont;
import io.github.abdurazaaqmohammed.ui.common.util.UiButtons;
import io.github.abdurazaaqmohammed.ui.main.ApkManifestEditor;

/**
 * The quick-edit fields of the multi-action dialog. An empty field keeps the
 * current value of the APK.
 */
final class QuickEditPanel {

    final LinearLayout view;
    private final TextInputLayout appName;
    private final TextInputLayout packageName;
    private final TextInputLayout versionCode;
    private final TextInputLayout versionName;
    private final TextInputLayout minSdk;
    private final TextInputLayout targetSdk;
    private final int[] installLocation = {-1};
    private String iconPath;

    /** The clone action sets the package name itself, so it hides that field here. */
    QuickEditPanel(Activity activity, Context context, File apk, boolean withPackage,
                   boolean withIcon) throws IOException {
        view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        String currentPackage;
        String currentVersion = "";
        String currentCode = "";
        String currentMin = "";
        String currentTarget = "";
        try (ApkModule module = ApkModule.loadApkFile(apk)) {
            AndroidManifestBlock manifest = module.getAndroidManifest();
            currentPackage = manifest.getPackageName();
            if (manifest.getVersionName() != null) currentVersion = manifest.getVersionName();
            if (manifest.getVersionCode() != null) currentCode = String.valueOf(manifest.getVersionCode());
            if (manifest.getMinSdkVersion() != null) currentMin = String.valueOf(manifest.getMinSdkVersion());
            if (manifest.getTargetSdkVersion() != null) currentTarget = String.valueOf(manifest.getTargetSdkVersion());
        }
        appName = add(context, context.getString(R.string.appname), "", InputType.TYPE_CLASS_TEXT);
        packageName = withPackage ? add(context, context.getString(R.string.pkgName),
                currentPackage, InputType.TYPE_CLASS_TEXT) : null;
        versionCode = add(context, context.getString(R.string.version_code), currentCode, InputType.TYPE_CLASS_NUMBER);
        versionName = add(context, context.getString(R.string.version_name), currentVersion, InputType.TYPE_CLASS_TEXT);
        minSdk = add(context, context.getString(R.string.me_min_sdk_v), currentMin, InputType.TYPE_CLASS_NUMBER);
        targetSdk = add(context, context.getString(R.string.me_target_sdk_v), currentTarget, InputType.TYPE_CLASS_NUMBER);
        CharSequence[] locations = context.getResources().getStringArray(R.array.install_locations);
        TextInputLayout location = MpFields.exposedSelect(context,
                context.getString(R.string.install_location), locations, -1,
                index -> installLocation[0] = index);
        EditText locationInput = location.getEditText();
        if (locationInput != null) locationInput.setText("");
        view.addView(location);
        if (withIcon) addIconButton(activity, context);
    }

    private void addIconButton(Activity activity, Context context) {
        MaterialButton button = new MaterialButton(context, null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
        button.setText(R.string.select_icon);
        button.setMinHeight(UiButtons.dp(context, 48));
        AppFont.applyTo(button);
        button.setOnClickListener(v -> {
            FilePickerDialog.Properties properties = new FilePickerDialog.Properties();
            properties.selection_mode = FilePickerDialog.SINGLE_MODE;
            properties.selection_type = FilePickerDialog.FILE_SELECT;
            properties.root = Environment.getExternalStorageDirectory();
            properties.offset = Environment.getExternalStorageDirectory();
            properties.preferenceKey = "icon";
            properties.extensions = new String[]{"png", "webp", "jpg", "jpeg"};
            FilePickerDialog picker = new FilePickerDialog(activity, properties);
            picker.setTitle(context.getString(R.string.select_icon));
            picker.setDialogSelectionListener(files -> {
                if (files == null || files.length == 0 || TextUtils.isEmpty(files[0])) return;
                iconPath = files[0];
                button.setText(new File(iconPath).getName());
            });
            picker.show();
        });
        view.addView(button);
    }

    private TextInputLayout add(Context context, String label, String value, int inputType) {
        TextInputLayout field = MpFields.outlinedText(context, label, null, false);
        EditText input = field.getEditText();
        input.setInputType(inputType);
        input.setText(value);
        input.setTag(value);
        view.addView(field);
        return field;
    }

    /** Returns the entered value, or null if the user did not change the field. */
    private static String changed(TextInputLayout field) {
        if (field == null) return null;
        EditText input = field.getEditText();
        String value = input.getText().toString().trim();
        return value.isEmpty() || value.equals(input.getTag()) ? null : value;
    }

    /** Returns null and marks the field if a value is not valid. */
    ApkManifestEditor.Changes read() {
        ApkManifestEditor.Changes changes = new ApkManifestEditor.Changes();
        changes.iconPath = iconPath;
        changes.appName = changed(appName);
        changes.packageName = changed(packageName);
        changes.versionCode = changed(versionCode);
        changes.versionName = changed(versionName);
        changes.minSdk = changed(minSdk);
        changes.targetSdk = changed(targetSdk);
        if (installLocation[0] >= 0) changes.installLocation = String.valueOf(installLocation[0]);
        if (changes.packageName != null
                && !ApkCoexistenceCloner.isValidPackageName(changes.packageName)) {
            packageName.setError(view.getContext().getString(R.string.invalid_pkg_name));
            return null;
        }
        return changes;
    }
}
