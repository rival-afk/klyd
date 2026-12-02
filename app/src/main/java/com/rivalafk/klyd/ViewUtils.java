package com.rivalafk.klyd;

import android.content.Context;
import android.graphics.Outline;
import android.view.View;
import android.view.ViewOutlineProvider;

public final class ViewUtils {
    private ViewUtils() {}

    public static float dp(Context c, float value) {
        return value * c.getResources().getDisplayMetrics().density;
    }

    /** Clips a view to rounded corners using the platform outline provider (no dependency needed). */
    public static void round(View view, float radiusDp) {
        float radius = dp(view.getContext(), radiusDp);
        view.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline outline) {
                outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
            }
        });
        view.setClipToOutline(true);
    }

    public static int withAlpha(int color, int alpha) {
        return (alpha << 24) | (color & 0x00FFFFFF);
    }
}
