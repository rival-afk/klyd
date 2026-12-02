package com.rivalafk.klyd;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.FrameLayout;

/** A square view that never grows past maxSizePx. */
public final class SquareFrameLayout extends FrameLayout {
    private int maxSizePx = Integer.MAX_VALUE;

    public SquareFrameLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public void setMaxSizePx(int px) {
        if (maxSizePx == px) return;
        maxSizePx = px;
        requestLayout();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        if (MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED) {
            width = getSuggestedMinimumWidth();
        }
        int size = Math.min(width, maxSizePx);
        int heightMode = MeasureSpec.getMode(heightSpec);
        if (heightMode == MeasureSpec.EXACTLY) {
            size = Math.min(size, MeasureSpec.getSize(heightSpec));
        }
        setMeasuredDimension(size, size);
    }
}
