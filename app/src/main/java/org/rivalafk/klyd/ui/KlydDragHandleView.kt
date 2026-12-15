/*
 * Copyright (c) 2026 Klyd Project
 * KlydDragHandleView.kt is part of Klyd.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.rivalafk.klyd.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors

/**
 * A purely visual bottom-sheet handle.
 *
 * Material's [com.google.android.material.bottomsheet.BottomSheetDragHandleView] advertises itself
 * to accessibility services as a draggable marker, which MIUI renders as a "move marker" tooltip.
 * Klyd's sheets are already labelled and draggable from their whole header, so this view removes
 * that extra accessibility/tooltip surface entirely.
 */
class KlydDragHandleView
@JvmOverloads
constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val handleWidth = 32f * resources.displayMetrics.density
    private val handleHeight = 4f * resources.displayMetrics.density
    private val minHeight = 24f * resources.displayMetrics.density

    init {
        contentDescription = null
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        tooltipText = null
        val color =
            MaterialColors.getColor(
                this,
                com.google.android.material.R.attr.colorOnSurfaceVariant,
            )
        paint.color = ColorUtils.setAlphaComponent(color, 0x66)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val desired = (minHeight + paddingTop + paddingBottom).toInt()
        val height =
            resolveSize(
                desired,
                if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
                    MeasureSpec.makeMeasureSpec(desired, MeasureSpec.EXACTLY)
                } else {
                    heightMeasureSpec
                },
            )
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = (width - handleWidth) / 2f
        val top = (height - handleHeight) / 2f
        canvas.drawRoundRect(
            left,
            top,
            left + handleWidth,
            top + handleHeight,
            handleHeight / 2f,
            handleHeight / 2f,
            paint,
        )
    }
}
