/*
 * Copyright (c) 2026 Klyd Project
 * SpectrumHillsLayout.kt is part of Klyd.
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
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.Choreographer
import android.widget.FrameLayout
import kotlin.math.abs
import org.rivalafk.klyd.playback.audio.LiveSpectrum

/**
 * Draws live spectrum "hills" behind the eight vertical band sliders of the lower equalizer.
 * Nothing is analysed while this view is detached, so playback stays cheap elsewhere.
 */
class SpectrumHillsLayout
@JvmOverloads
constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    private val fillPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(70, 255, 255, 255)
        }
    private val strokePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(130, 255, 255, 255)
            strokeWidth = 2f * resources.displayMetrics.density
        }
    private val displayed = FloatArray(LiveSpectrum.BAND_COUNT)
    private val path = Path()
    private var lastFrameNanos = 0L

    private val frameCallback =
        object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (frameTimeNanos - lastFrameNanos >= 32_000_000L) {
                    lastFrameNanos = frameTimeNanos
                    val target = LiveSpectrum.read()
                    var maxDelta = 0f
                    for (i in displayed.indices) {
                        val delta = (target[i] - displayed[i]) * 0.3f
                        displayed[i] += delta
                        maxDelta = maxOf(maxDelta, abs(delta))
                    }
                    if (maxDelta > 0.001f) invalidate()
                }
                Choreographer.getInstance().postFrameCallback(this)
            }
        }

    init {
        setWillNotDraw(false)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        LiveSpectrum.setActive(true)
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    override fun onDetachedFromWindow() {
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        LiveSpectrum.setActive(false)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val step = w / (LiveSpectrum.BAND_COUNT - 1)
        val amplitude = h * 0.8f

        path.rewind()
        path.moveTo(0f, h)
        for (i in displayed.indices) {
            path.lineTo(i * step, h - displayed[i] * amplitude)
        }
        path.lineTo(w, h)
        path.close()
        canvas.drawPath(path, fillPaint)

        path.rewind()
        path.moveTo(0f, h - displayed[0] * amplitude)
        for (i in 1 until displayed.size) {
            path.lineTo(i * step, h - displayed[i] * amplitude)
        }
        canvas.drawPath(path, strokePaint)
    }
}
