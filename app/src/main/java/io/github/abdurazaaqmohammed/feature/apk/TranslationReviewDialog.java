package io.github.abdurazaaqmohammed.feature.apk;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.feature.apk.translate.ResourceStrings;
import io.github.abdurazaaqmohammed.ui.common.base.BaseDialog;
import io.github.abdurazaaqmohammed.ui.common.components.MpFields;
import io.github.abdurazaaqmohammed.ui.common.util.AppFont;
import io.github.abdurazaaqmohammed.ui.common.util.DialogUtil;
import io.github.abdurazaaqmohammed.ui.common.util.KeyboardUtil;
import io.github.abdurazaaqmohammed.ui.main.MainActivity;
import io.github.abdurazaaqmohammed.util.io.ProgressManager;
import io.github.abdurazaaqmohammed.util.misc.AppExecutors;

/** Shows the translations and lets the user change them before the build. */
final class TranslationReviewDialog {

    private TranslationReviewDialog() {
    }

    /** Call from a background thread. Blocks until the user decides. Returns false on cancel. */
    static boolean review(MainActivity context, List<ResourceStrings.Unit> units,
                          ProgressManager pm) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicBoolean build = new AtomicBoolean();
        AppExecutors.runOnUiIfAlive(context, () -> show(context, units, build, done));
        while (!done.await(500, TimeUnit.MILLISECONDS)) {
            pm.control().checkpoint();
            if (context.isDestroyed()) return false;
        }
        return build.get();
    }

    private static void show(MainActivity context, List<ResourceStrings.Unit> units,
                             AtomicBoolean build, CountDownLatch done) {
        MaterialAlertDialogBuilder builder = BaseDialog.builder(context);
        Context dialogContext = builder.getContext();
        int pad = Math.round(10 * dialogContext.getResources().getDisplayMetrics().density);
        ListView list = new ListView(dialogContext);
        BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() {
                return units.size();
            }

            @Override public Object getItem(int position) {
                return units.get(position);
            }

            @Override public long getItemId(int position) {
                return position;
            }

            @Override public View getView(int position, View view, ViewGroup parent) {
                TextView row = view instanceof TextView text ? text : new TextView(dialogContext);
                ResourceStrings.Unit unit = units.get(position);
                row.setPadding(pad, pad, pad, pad);
                row.setText((unit.failed ? "\u26A0 " : "") + unit.source + "\n\u2190 "
                        + (unit.result == null ? unit.source : unit.result));
                AppFont.applyTo(row);
                return row;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) ->
                edit(context, units.get(position), adapter));
        AlertDialog dialog = DialogUtil.showHorizontal(builder
                .setTitle(R.string.apk_translate_review_title)
                .setView(list)
                .setCancelable(false)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.apk_translate_build, (d, w) -> build.set(true)));
        dialog.setOnDismissListener(d -> done.countDown());
    }

    private static void edit(MainActivity context, ResourceStrings.Unit unit, BaseAdapter adapter) {
        MaterialAlertDialogBuilder builder = BaseDialog.builder(context);
        Context dialogContext = builder.getContext();
        TextInputLayout field = MpFields.outlinedText(dialogContext, unit.name, null, false);
        EditText input = field.getEditText();
        input.setSingleLine(false);
        input.setText(unit.result == null ? unit.source : unit.result);
        AlertDialog dialog = DialogUtil.showHorizontal(builder
                .setTitle(unit.source.length() > 80 ? unit.source.substring(0, 80) : unit.source)
                .setView(KeyboardUtil.boundedScroll(dialogContext, field))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, null));
        KeyboardUtil.resizeForIme(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = input.getText().toString();
            if (value.trim().isEmpty() || value.equals(unit.source)) {
                unit.result = null;
            } else {
                String checked = ApkTranslateDialog.check(unit.source, value);
                if (checked == null) {
                    field.setError(context.getString(R.string.apk_translate_bad_tokens));
                    return;
                }
                unit.result = checked;
            }
            unit.failed = false;
            adapter.notifyDataSetChanged();
            dialog.dismiss();
        });
    }
}
