package io.github.abdurazaaqmohammed.feature.apk.translate;

import android.content.Context;

import java.util.List;

/**
 * Contract for an on-device translation engine. The base app depends only on
 * this interface, never on ML Kit itself: the implementation
 * ({@code io.github.abdurazaaqmohammed.mlkit.MlKitTranslateEngineImpl}) lives
 * in the separate {@code :mlkit} add-on split, loaded through
 * {@link MlKitTranslator} once that split is installed. See
 * docs/TRANSLATE_ADDON.md.
 */
public interface TranslateEngine {

    /** Translates {@code texts} from {@code source} to {@code target}, both BCP-47 tags. */
    List<String> translate(Context context, String source, String target, List<String> texts)
            throws Exception;
}
