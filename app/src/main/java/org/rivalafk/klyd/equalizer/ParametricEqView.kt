/*
 * Copyright (c) 2026 Klyd Project
 * ParametricEqView.kt is part of Klyd.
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
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import org.rivalafk.klyd.playback.audio.LiveSpectrum
import org.rivalafk.klyd.playback.equalizer.EqualizerFrequencies

/**
 * Monochrome Fruity-Parametric-EQ style view: live spectrum "hills" plus the EQ magnitude curve
 * with a draggable dot on each of the eight bands.
 */
class ParametricEqView
@JvmOverloads
constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    private val gridPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(45, 255, 255, 255)
            strokeWidth = dp(1f)
        }
    private val spectrumFill =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(55, 255, 255, 255)
        }
    private val spectrumStroke =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(120, 255, 255, 255)
            strokeWidth = dp(1.5f)
        }
    private val curvePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
            strokeWidth = dp(2.5f)
        }
    private val dotPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
    private val labelPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(180, 255, 255, 255)
            textSize = dp(10f)
            textAlign = Paint.Align.CENTER
        }

    private val displayedSpectrum = FloatArray(LiveSpectrum.BAND_COUNT)
    private val spectrumPath = Path()
    private val hillPath = Path()
    private val curvePath = Path()
    private var lastFrameNanos = 0L
    private var responseDb: FloatArray = FloatArray(LiveSpectrum.BAND_COUNT)

    /** Current band gains in dB, used to place the dots. */
    var bandGains: FloatArray = FloatArray(EqualizerFrequencies.size)

    /** Called when a dot is dragged to a new gain. */
    var onBandChanged: ((index: Int, gainDb: Float) -> Unit)? = null

    private var draggingBand = -1

    private val frameCallback =
        object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                // 30 fps is enough for spectrum hills and halves the redraw cost of the EQ screen.
                if (frameTimeNanos - lastFrameNanos >= 32_000_000L) {
                    lastFrameNanos = frameTimeNanos
                    val target = LiveSpectrum.read()
                    var maxDelta = 0f
                    for (i in displayedSpectrum.indices) {
                        val delta = (target[i] - displayedSpectrum[i]) * 0.28f
                        displayedSpectrum[i] += delta
                        maxDelta = maxOf(maxDelta, abs(delta))
                    }
                    if (maxDelta > 0.001f || draggingBand >= 0) invalidate()
                }
                Choreographer.getInstance().postFrameCallback(this)
            }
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

    fun setResponse(values: FloatArray) {
        responseDb = values.copyOf()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val top = dp(8f)
        val bottom = h - dp(20f)
        val plotHeight = bottom - top

        // Frequency grid at the eight band frequencies.
        for (frequency in EqualizerFrequencies) {
            val x = xFor(frequency, w)
            canvas.drawLine(x, top, x, bottom, gridPaint)
            canvas.drawText(frequencyLabel(frequency), x, h - dp(5f), labelPaint)
        }
        canvas.drawLine(0f, top + plotHeight / 2f, w, top + plotHeight / 2f, gridPaint)

        // Spectrum hills.
        spectrumPath.rewind()
        val step = w / (LiveSpectrum.BAND_COUNT - 1)
        spectrumPath.moveTo(0f, bottom)
        for (i in displayedSpectrum.indices) {
            val x = i * step
            val y = bottom - displayedSpectrum[i] * plotHeight * 0.85f
            spectrumPath.lineTo(x, y)
        }
        spectrumPath.lineTo(w, bottom)
        spectrumPath.close()
        canvas.drawPath(spectrumPath, spectrumFill)
        hillPath.rewind()
        hillPath.moveTo(0f, bottom - displayedSpectrum[0] * plotHeight * 0.85f)
        for (i in 1 until displayedSpectrum.size) {
            hillPath.lineTo(i * step, bottom - displayedSpectrum[i] * plotHeight * 0.85f)
        }
        canvas.drawPath(hillPath, spectrumStroke)

        // EQ magnitude curve with band dots.
        curvePath.rewind()
        for (i in responseDb.indices) {
            val frequency =
                MIN_HZ * (MAX_HZ / MIN_HZ).pow(i.toFloat() / (responseDb.size - 1))
            val x = xFor(frequency, w)
            val y = yForDb(responseDb[i], top, plotHeight)
            if (i == 0) curvePath.moveTo(x, y) else curvePath.lineTo(x, y)
        }
        canvas.drawPath(curvePath, curvePaint)

        EqualizerFrequencies.forEachIndexed { index, frequency ->
            val x = xFor(frequency, w)
            val gain = bandGains.getOrElse(index) { 0f }
            val y = yForDb(gain, top, plotHeight)
            canvas.drawCircle(x, y, dp(if (draggingBand == index) 8f else 6f), dotPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_MOVE,
            -> {
                val x = event.x
                val w = width.toFloat()
                draggingBand =
                    EqualizerFrequencies.indices.minByOrNull { index ->
                        abs(xFor(EqualizerFrequencies[index], w) - x)
                    } ?: -1
                if (draggingBand >= 0) {
                    val top = dp(8f)
                    val plotHeight = height - dp(20f) - top
                    val db = ((top + plotHeight / 2f - event.y) / (plotHeight / 2f)) * MAX_DB
                    val gain = db.coerceIn(-MAX_DB, MAX_DB)
                    bandGains = bandGains.copyOf().also { it[draggingBand] = gain }
                    onBandChanged?.invoke(draggingBand, gain)
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL,
            -> {
                draggingBand = -1
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun xFor(frequency: Float, width: Float): Float {
        val min = log10(MIN_HZ)
        val max = log10(MAX_HZ)
        return ((log10(frequency.coerceIn(MIN_HZ, MAX_HZ)) - min) / (max - min) * width)
    }

    private fun yForDb(db: Float, top: Float, plotHeight: Float): Float =
        (top + plotHeight / 2f - (db.coerceIn(-MAX_DB, MAX_DB) / MAX_DB) * (plotHeight / 2f))

    private fun frequencyLabel(frequency: Float) =
        if (frequency >= 1000f) "${(frequency / 1000f).toInt()}k" else frequency.toInt().toString()

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private companion object {
        const val MIN_HZ = 40f
        const val MAX_HZ = 16000f
        const val MAX_DB = 18f
    }
}
