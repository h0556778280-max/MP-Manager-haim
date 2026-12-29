package io.github.abdurazaaqmohammed.feature.apk;

import io.github.abdurazaaqmohammed.utils.LegacyUtils;
import io.github.abdurazaaqmohammed.util.archive.ZipCompat;
import net.lingala.zip4j.exception.ZipException;
import java.util.function.Consumer;
import java.io.EOFException;
import android.content.Context;
import android.content.SharedPreferences;
import android.widget.EditText;
import android.widget.LinearLayout;

import androidx.appcompat.app.AlertDialog;
import androidx.preference.PreferenceManager;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;
import com.reandroid.apk.ApkModule;
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock;

import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.model.FileHeader;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Future;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.re.apk.SignWrapper;
import io.github.abdurazaaqmohammed.ui.common.base.BaseDialog;
import io.github.abdurazaaqmohammed.ui.common.components.MpFeedback;
import io.github.abdurazaaqmohammed.ui.common.components.MpFields;
import io.github.abdurazaaqmohammed.ui.common.util.DialogUtil;
import io.github.abdurazaaqmohammed.ui.main.MainActivity;
import io.github.abdurazaaqmohammed.util.io.FileUtils;
import io.github.abdurazaaqmohammed.util.io.ProgressManager;
import io.github.abdurazaaqmohammed.util.misc.AppExecutors;
import io.github.abdurazaaqmohammed.util.misc.ErrorUtil;
import io.github.abdurazaaqmohammed.utils.ApkZipAlignUtil;
import mt.modder.hub.apkCloner.util.ApkCloner;

/**
 * Runs APK actions on the APK files of a split bundle (APKS, XAPK, APKM).
 * Each APK gets its own folder. The newest APK in that folder is the current version.
 * All APK files get one signature before they go into the new bundle.
 */
public final class SplitBundleTools {

    /** An open bundle and its work folder. */
    public static final class Session {
        final File bundle;
        final File workDir;
        final List<String> entries = new ArrayList<>();
        final List<File> originals = new ArrayList<>();
        final List<Long> stamps = new ArrayList<>();

        Session(File bundle, File workDir) {
            this.bundle = bundle;
            this.workDir = workDir;
        }

        int baseIndex() {
            for (int i = 0; i < entries.size(); i++) {
                if (entries.get(i).toLowerCase(Locale.ROOT).endsWith("base.apk")) return i;
            }
            for (int i = 0; i < entries.size(); i++) {
                String name = new File(entries.get(i)).getName().toLowerCase(Locale.ROOT);
                if (!name.startsWith("config.") && !name.startsWith("split_")) return i;
            }
            return 0;
        }

        /** The newest APK in the folder of this entry. */
        File current(int index) {
            File original = originals.get(index);
            File best = original;
            File[] files = original.getParentFile().listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f.getName().toLowerCase(Locale.ROOT).endsWith(".apk")
                            && f.lastModified() > best.lastModified()) {
                        best = f;
                    }
                }
            }
            return best;
        }

        boolean changed() {
            for (int i = 0; i < originals.size(); i++) {
                File now = current(i);
                if (!now.equals(originals.get(i)) || now.lastModified() != stamps.get(i)) return true;
            }
            return false;
        }
    }

    /** Receives an open session and its base APK. */
    public interface Ready {
        void accept(Session session, File base);
    }

    interface BundleWork {
        void run(Session session, ProgressManager pm) throws Exception;
    }

    private SplitBundleTools() {
    }

    public static boolean isBundle(File file) {
        if (file == null) return false;
        String n = file.getName().toLowerCase(Locale.ROOT);
        return n.endsWith(".apks") || n.endsWith(".apk+") || n.endsWith(".xapk") || n.endsWith(".apkm") || n.endsWith(".aspk");
    }

    /** Extracts only the base APK of the bundle, to show its info. */
    static void extractBase(MainActivity context, File bundle, Consumer<File> ready) {
        AppExecutors.io().execute(() -> {
            try (ZipFile zip = new ZipFile(bundle)) {
                FileHeader base = null;
                for (FileHeader header : zip.getFileHeaders()) {
                    String path = header.getFileName().toLowerCase(Locale.ROOT);
                    if (header.isDirectory() || !path.endsWith(".apk")) continue;
                    String name = new File(path).getName();
                    if (name.equals("base.apk")) {
                        base = header;
                        break;
                    }
                    if (base == null && !name.startsWith("config.") && !name.startsWith("split_")) {
                        base = header;
                    }
                }
                if (base == null) {
                    throw new IOException(context.getString(R.string.no_apk_files_found));
                }
                File out = new File(context.getCacheDir(),
                        "split_base_" + System.currentTimeMillis() + ".apk");
                extract(zip, bundle, base, out);
                AppExecutors.runOnUiIfAlive(context, () -> ready.accept(out));
            } catch (Exception e) {
                AppExecutors.runOnUiIfAlive(context, () -> new ErrorUtil(context).showError(e));
            }
        });
    }

    /** Installs all APK files of the bundle. */
    static void install(MainActivity context, File bundle) {
        if (!LegacyUtils.aboveSdk20) {
            MpFeedback.show(context, context.getString(R.string.split_install_unsupported),
                    context.findViewById(R.id.bottomBar));
            return;
        }
        AppExecutors.io().execute(() -> {
            try (ZipFile zip = new ZipFile(bundle)) {
                List<File> apks = new ArrayList<>();
                File dir = new File(context.getCacheDir(), "split_install_" + System.currentTimeMillis());
                if (!dir.mkdirs() && !dir.isDirectory()) throw new IOException(dir.getPath());
                for (FileHeader header : zip.getFileHeaders()) {
                    if (header.isDirectory()
                            || !header.getFileName().toLowerCase(Locale.ROOT).endsWith(".apk")) {
                        continue;
                    }
                    File out = new File(dir, new File(header.getFileName()).getName());
                    extract(zip, bundle, header, out);
                    apks.add(out);
                }
                if (apks.isEmpty()) {
                    throw new IOException(context.getString(R.string.no_apk_files_found));
                }
                AppExecutors.runOnUiIfAlive(context, () ->
                        InstallUtil.installSplitApksWithDialog(context, apks, bundle.getName()));
            } catch (Exception | OutOfMemoryError e) {
                AppExecutors.runOnUiIfAlive(context, () -> new ErrorUtil(context).showError(e));
            }
        });
    }

    private static void extract(ZipFile zip, File bundle, FileHeader header, File out)
            throws Exception {
        try (InputStream in = zip.getInputStream(header);
             OutputStream os = new FileOutputStream(out)) {
            copy(in, os);
        } catch (EOFException | ZipException cappedRead) {
            ZipCompat.extractEntryTolerant(bundle, header.getFileName(), out);
        }
    }

    /** Extracts the APK files of the bundle, then gives the session to the caller. */
    public static void open(MainActivity context, File bundle, Ready ready) {
        ProgressManager pm = progress(context, bundle);
        AppExecutors.io().execute(() -> {
            try {
                // A temporary cache folder, not a folder next to the bundle: it is
                // removed once the action that needed it finishes (see runAll).
                File workDir = new File(context.getCacheDir(), "split_open_" + System.currentTimeMillis());
                Session session = new Session(bundle, workDir);
                try (ZipFile zip = new ZipFile(bundle)) {
                    for (FileHeader header : zip.getFileHeaders()) {
                        String name = header.getFileName();
                        if (header.isDirectory() || !name.toLowerCase(Locale.ROOT).endsWith(".apk")) continue;
                        String apkName = new File(name).getName();
                        File dir = new File(workDir, session.entries.size() + "_"
                                + apkName.substring(0, apkName.length() - 4));
                        if (!dir.mkdirs() && !dir.isDirectory()) throw new IOException(dir.getPath());
                        File out = new File(dir, apkName);
                        try (InputStream in = zip.getInputStream(header);
                             OutputStream os = new FileOutputStream(out)) {
                            copy(in, os);
                        }
                        session.entries.add(name);
                        session.originals.add(out);
                        session.stamps.add(out.lastModified());
                    }
                }
                if (session.entries.isEmpty()) {
                    throw new IOException(context.getString(R.string.no_apk_files_found));
                }
                AppExecutors.runOnUiIfAlive(context, () ->
                        ready.accept(session, session.current(session.baseIndex())));
            } catch (Exception e) {
                AppExecutors.runOnUiIfAlive(context, () -> new ErrorUtil(context).showError(e));
            } finally {
                pm.onFinished();
                pm.dismiss();
            }
        });
    }

    /** Optimizes each APK, signs all of them, and writes a new bundle. */
    public static void optimizeAll(MainActivity context, Session session) {
        SharedPreferences settings = PreferenceManager.getDefaultSharedPreferences(context);
        boolean replace = settings.getBoolean("replace_output", false);
        SignWrapper.requireAuth(context, signer -> runAll(context, session, "_opt", (s, pm) -> {
            boolean delete = settings.getBoolean("delFiles", true);
            for (int i = 0; i < s.entries.size(); i++) {
                pm.control().checkpoint();
                pm.setText(s.originals.get(i).getName());
                ApkOptimizer.optimize(context, s.current(i), delete, settings, pm.getLogger());
            }
        }, signer, null, replace));
    }

    /** Asks for a package name, then clones each APK with that name. */
    public static void cloneAll(MainActivity context, Session session) {
        String oldPackage;
        try (ApkModule module = ApkModule.loadApkFile(session.current(session.baseIndex()))) {
            oldPackage = module.getAndroidManifest().getPackageName();
        } catch (Exception e) {
            new ErrorUtil(context).showError(e);
            return;
        }
        MaterialAlertDialogBuilder builder = BaseDialog.builder(context);
        Context dialogContext = builder.getContext();
        TextInputLayout field = MpFields.outlinedText(dialogContext,
                context.getString(R.string.clone), null, false);
        EditText input = field.getEditText();
        input.setText(ApkCloner.changeEndCharacter(oldPackage));
        LinearLayout column = new LinearLayout(dialogContext);
        column.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(12 * dialogContext.getResources().getDisplayMetrics().density);
        column.setPadding(pad, pad / 2, pad, 0);
        column.addView(field);
        AlertDialog dialog = DialogUtil.showHorizontal(builder
                .setTitle(R.string.clone)
                .setView(column)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.clone, null));
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String newPackage = input.getText().toString().trim();
            if (!ApkCoexistenceCloner.isValidPackageName(newPackage) || newPackage.equals(oldPackage)) {
                field.setError(context.getString(R.string.invalid_pkg_name));
                return;
            }
            dialog.dismiss();
            boolean replace = PreferenceManager.getDefaultSharedPreferences(context)
                    .getBoolean("replace_output", false);
            SignWrapper.requireAuth(context, signer -> runAll(context, session, "_clone", (s, pm) -> {
                for (int i = 0; i < s.entries.size(); i++) {
                    pm.control().checkpoint();
                    pm.setText(s.originals.get(i).getName());
                    File source = s.current(i);
                    ApkCloner cloner = new ApkCloner(context, new ApkCloner.ApkClonerCallBack() {
                        @Override public void onMessage(String message) {
                            pm.getLogger().logMessage(message);
                        }
                        @Override public void onProgress(int done, int total) {
                            pm.control().checkpoint();
                        }
                    });
                    cloner.setPath(source.getPath(), oldPackage, newPackage);
                    cloner.processApk();
                }
            }, signer, new String[]{oldPackage, newPackage}, replace));
        });
    }

    /** Makes all APK files trust user certificates, then writes a new bundle. */
    public static void trustUserCertificatesAll(MainActivity context, Session session) {
        UserCertDialog.ask(context, (deep, debuggable, autosign, replace) -> {
            BundleWork work = (s, pm) -> {
                for (int i = 0; i < s.entries.size(); i++) {
                    pm.control().checkpoint();
                    pm.setText(s.originals.get(i).getName());
                    File source = s.current(i);
                    File output = new File(source.getParentFile(), "usercert.apk");
                    if (UserCertPatcher.patch(source, output, deep, debuggable, pm.getLogger())) {
                        //noinspection ResultOfMethodCallIgnored
                        output.setLastModified(Math.max(System.currentTimeMillis(),
                                source.lastModified() + 1000));
                    }
                }
            };
            if (autosign) {
                SignWrapper.requireAuth(context, signer ->
                        runAll(context, session, "_usercert", work, signer, null, replace));
            } else {
                runAll(context, session, "_usercert", work, null, null, replace);
            }
        });
    }

    /** Signs all current APK files and writes a new bundle. */
    public static void repack(MainActivity context, Session session, Runnable afterSuccess) {
        boolean replace = PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean("replace_output", false);
        SignWrapper.requireAuth(context, signer ->
                runAll(context, session, "_modified", (s, pm) -> syncVersion(s), signer, null,
                        replace, afterSuccess));
    }

    static void runAll(MainActivity context, Session session, String suffix,
                       BundleWork work, SignWrapper signer, String[] rename, boolean replace) {
        runAll(context, session, suffix, work, signer, rename, replace, null);
    }

    private static void runAll(MainActivity context, Session session, String suffix,
                               BundleWork work, SignWrapper signer, String[] rename,
                               boolean replace, Runnable afterSuccess) {
        ProgressManager pm = progress(context, session.bundle);
        Future<?> future = AppExecutors.io().submit(() -> {
            File output = null;
            try {
                work.run(session, pm);
                if (signer != null) signer.setControl(pm.control());
                List<File> signed = new ArrayList<>();
                int count = session.entries.size();
                for (int i = 0; i < count; i++) {
                    pm.control().checkpoint();
                    File apk = session.current(i);
                    // Sign a copy. The sources stay as they are if a step fails.
                    File copy = new File(session.workDir, "signed_" + i + ".apk");
                    if (signer != null) {
                        pm.setText(context.getString(R.string.signing_, apk.getName()));
                        signer.signApk(apk, copy, pm, i * 90 / count, (i + 1) * 90 / count);
                    } else {
                        FileUtils.copyFile(apk, copy);
                        pm.setScaledProgress(i + 1, count, 0, 90);
                    }
                    signed.add(copy);
                }
                String name = session.bundle.getName();
                int dot = name.lastIndexOf('.');
                output = FileUtils.getUnusedFile(new File(session.bundle.getParentFile(),
                        name.substring(0, dot) + suffix + name.substring(dot)));
                write(session, signed, output, rename);
                output = FileUtils.finishOutput(session.bundle, output, replace);
                File result = output;
                AppExecutors.runOnUiIfAlive(context, () -> {
                    MpFeedback.show(context, context.getString(R.string.saved) + " " + result.getName(),
                            context.findViewById(R.id.bottomBar));
                    context.refreshAllPanes();
                    if (afterSuccess != null) afterSuccess.run();
                });
            } catch (OutOfMemoryError oom) {
                if (output != null) //noinspection ResultOfMethodCallIgnored
                    output.delete();
                AppExecutors.runOnUiIfAlive(context, () -> new ErrorUtil(context).showError(
                        new OutOfMemoryError(context.getString(R.string.out_of_memory_operation))));
            } catch (Exception e) {
                if (output != null) //noinspection ResultOfMethodCallIgnored
                    output.delete();
                if (!pm.isCancelling()) {
                    AppExecutors.runOnUiIfAlive(context, () -> new ErrorUtil(context).showError(e));
                }
            } finally {
                // The work folder is temporary: remove it whether this run
                // succeeded, failed, or was cancelled.
                com.reandroid.apkeditor.Util.deleteDir(session.workDir);
                pm.onFinished();
                pm.dismiss();
            }
        });
        pm.bindFuture(future);
    }

    /** Android rejects a split set if the version codes or package names differ. */
    private static void syncVersion(Session session) throws IOException {
        int base = session.baseIndex();
        String packageName;
        Integer versionCode;
        try (ApkModule module = ApkModule.loadApkFile(session.current(base))) {
            packageName = module.getAndroidManifest().getPackageName();
            versionCode = module.getAndroidManifest().getVersionCode();
        }
        for (int i = 0; i < session.entries.size(); i++) {
            if (i == base) continue;
            File apk = session.current(i);
            File output = new File(apk.getParentFile(), "synced.apk");
            try (ApkModule module = ApkModule.loadApkFile(apk)) {
                module.setLoadDefaultFramework(false);
                AndroidManifestBlock manifest = module.getAndroidManifest();
                boolean samePackage = packageName.equals(manifest.getPackageName());
                boolean sameVersion = versionCode == null || versionCode.equals(manifest.getVersionCode());
                if (samePackage && sameVersion) continue;
                manifest.setPackageName(packageName);
                if (versionCode != null) manifest.setVersionCode(versionCode);
                manifest.refresh();
                module.writeApk(output);
            }
            try {
                ApkZipAlignUtil.ensureInstallable(output);
            } catch (Exception e) {
                throw new IOException(e);
            }
            //noinspection ResultOfMethodCallIgnored
            output.setLastModified(Math.max(System.currentTimeMillis(), apk.lastModified() + 1000));
        }
    }

    /** Copies the bundle. Replaces the APK entries and renames package references. */
    private static void write(Session session, List<File> signed, File output, String[] rename)
            throws IOException {
        try (ZipFile source = new ZipFile(session.bundle);
             ZipOutputStream zip = new ZipOutputStream(
                     new BufferedOutputStream(new FileOutputStream(output)))) {
            zip.setLevel(Deflater.NO_COMPRESSION);
            for (FileHeader header : source.getFileHeaders()) {
                if (header.isDirectory()) continue;
                String name = header.getFileName();
                int index = session.entries.indexOf(name);
                String target = rename != null ? name.replace(rename[0], rename[1]) : name;
                zip.putNextEntry(new ZipEntry(target));
                if (index >= 0) {
                    try (InputStream in = new FileInputStream(signed.get(index))) {
                        copy(in, zip);
                    }
                } else if (rename != null && name.endsWith(".json")) {
                    ByteArrayOutputStream meta = new ByteArrayOutputStream();
                    try (InputStream in = source.getInputStream(header)) {
                        copy(in, meta);
                    }
                    String text = new String(meta.toByteArray(), StandardCharsets.UTF_8);
                    zip.write(text.replace("\"" + rename[0] + "\"", "\"" + rename[1] + "\"")
                            .replace("Android/obb/" + rename[0], "Android/obb/" + rename[1])
                            .replace("." + rename[0] + ".obb", "." + rename[1] + ".obb")
                            .getBytes(StandardCharsets.UTF_8));
                } else {
                    try (InputStream in = source.getInputStream(header)) {
                        copy(in, zip);
                    }
                }
                zip.closeEntry();
            }
        }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[65536];
        int n;
        while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
    }

    private static ProgressManager progress(MainActivity context, File bundle) {
        return new ProgressManager(context, false)
                .setOperation(R.string.split_bundle)
                .setFile(bundle.getName())
                .setProgress(0, 100)
                .setCancellable(true)
                .setHideable(true)
                .show();
    }
}
