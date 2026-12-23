package io.github.abdurazaaqmohammed.ui.common.base;

import android.content.Context;
import android.content.res.Configuration;

/** Lowers the density on screens that are narrower than 400 dp. */
public final class SmallScreen {

    private static final int TARGET_WIDTH_DP = 400;
    private static final float MIN_FACTOR = 0.75f;

    private SmallScreen() {
    }

    public static Context wrap(Context base) {
        Configuration current = base.getResources().getConfiguration();
        int width = current.smallestScreenWidthDp;
        if (width <= 0 || width >= TARGET_WIDTH_DP) return base;
        float factor = Math.max(width / (float) TARGET_WIDTH_DP, MIN_FACTOR);
        Configuration override = new Configuration();
        override.fontScale = current.fontScale;
        override.densityDpi = Math.round(current.densityDpi * factor);
        override.smallestScreenWidthDp = Math.round(width / factor);
        return base.createConfigurationContext(override);
    }
}
