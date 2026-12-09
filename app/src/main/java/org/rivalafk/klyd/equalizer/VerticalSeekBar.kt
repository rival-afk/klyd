/*
 * Copyright (c) 2026 Klyd Project
 * VerticalSeekBar.kt is part of Klyd.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.rivalafk.klyd.equalizer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import androidx.appcompat.widget.AppCompatSeekBar
import kotlin.math.roundToInt
import org.rivalafk.klyd.util.getAttrColorCompat

/**
 * A SeekBar drawn vertically with a thin track and a round thumb. Touch handling maps the
 * vertical position directly to [progress], so it does not rely on Canvas rotation quirks.
 *
 * The view owns touch handling instead of delegating to [android.widget.SeekBar], which means
 * [android.widget.SeekBar.OnSeekBarChangeListener.onProgressChanged] receives `fromUser = false`
 * for drags. [onUserProgressChanged] is the explicit user-driven signal consumers must use.
 */
class VerticalSeekBar
@JvmOverloads
constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.appcompat.R.attr.seekBarStyle,
) : AppCompatSeekBar(context, attrs, defStyleAttr) {
    private val density = resources.displayMetrics.density
    private val trackWidth = 3f * density
    private val thumbRadius = 7f * density
    private val edgeInset = thumbRadius + 2f * density

    /** Fired only for touch input, never for programmatic [progress] assignments. */
    var onUserProgressChanged: ((Int) -> Unit)? = null

    private val trackPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color =
                context
                    .getAttrColorCompat(com.google.android.material.R.attr.colorOutlineVariant)
                    .defaultColor
            style = Paint.Style.STROKE
            strokeWidth = trackWidth
            strokeCap = Paint.Cap.ROUND
        }

    private val thumbPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color =
                context
                    .getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary)
                    .defaultColor
            style = Paint.Style.FILL
        }

    override fun onDraw(canvas: Canvas) {
        val centerX = width / 2f
        val top = edgeInset
        val bottom = height - edgeInset
        if (bottom <= top) {
            return
        }
        canvas.drawLine(centerX, top, centerX, bottom, trackPaint)
        val fraction = if (max == 0) 0f else progress.toFloat() / max
        val thumbY = bottom - fraction * (bottom - top)
        canvas.drawCircle(centerX, thumbY, thumbRadius, thumbPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) {
            return false
        }
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                updateProgress(event.y)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                updateProgress(event.y)
                return true
            }
            MotionEvent.ACTION_UP -> {
                updateProgress(event.y)
                parent?.requestDisallowInterceptTouchEvent(false)
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun updateProgress(y: Float) {
        val top = edgeInset
        val bottom = height - edgeInset
        if (bottom <= top || max == 0) {
            return
        }
        val fraction = ((bottom - y) / (bottom - top)).coerceIn(0f, 1f)
        val newProgress = (fraction * max).roundToInt()
        progress = newProgress
        onUserProgressChanged?.invoke(newProgress)
    }
}
