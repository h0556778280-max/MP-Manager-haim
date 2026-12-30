package io.github.abdurazaaqmohammed.feature.apk.translate;

import android.content.Context;

import java.util.List;

/**
 * Bridges to the ML Kit translate engine without the base app ever depending
 * on ML Kit. The engine and its pre-seeded English-Hebrew model live together
 * in one installable file: the {@code :mlkit} add-on split APK (package
 * {@code io.github.abdurazaaqmohammed.mlkit}, class
 * {@code MlKitTranslateEngineImpl}), built from the same signed App Bundle as
 * the base app and installed into this app's own already-installed copy via
 * {@code io.github.abdurazaaqmohammed.feature.apk.InstallUtil#installOwnAddonWithDialog}.
 *
 * <p>Android only picks up a newly-installed split's code on the next launch,
 * so {@link #isAddonInstalled} can return false right after the add-on file
 * is installed until the app restarts.
 */
public final class MlKitTranslator {

    private static final String IMPL_CLASS = "io.github.abdurazaaqmohammed.mlkit.MlKitTranslateEngineImpl";

    private MlKitTranslator() {
    }

    /** Whether the {@code :mlkit} add-on split is installed and its class is loadable. */
    public static boolean isAddonInstalled(Context context) {
        try {
            Class.forName(IMPL_CLASS, false, context.getClassLoader());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Translates {@code texts} from {@code source} to {@code target}, both BCP-47 tags. */
    public static List<String> translate(Context context, String source, String target,
                                         List<String> texts) throws Exception {
        TranslateEngine engine;
        try {
            Class<?> impl = Class.forName(IMPL_CLASS, true, context.getClassLoader());
            engine = (TranslateEngine) impl.getDeclaredConstructor().newInstance();
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("The translation add-on is not installed.", e);
        }
        return engine.translate(context, source, target, texts);
    }
}
