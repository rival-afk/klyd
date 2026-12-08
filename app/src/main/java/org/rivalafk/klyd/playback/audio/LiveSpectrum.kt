/*
 * Copyright (c) 2026 Klyd Project
 * LiveSpectrum.kt is part of Klyd.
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

package org.rivalafk.klyd.playback.audio

import android.util.Log

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Latest 64 log-spaced spectrum bands, in 0..1 normalized magnitude. Read from the UI thread.
 *
 * Analysis is opt-in: nothing is computed while the equalizer graph is not on screen, which keeps
 * the audio thread and the battery quiet during normal playback.
 */
object LiveSpectrum {
    const val BAND_COUNT = 64

    private const val WINDOW_SIZE = 1024
    private const val MIN_HZ = 40f
    private const val MAX_HZ = 16000f

    @Volatile private var current: FloatArray = FloatArray(BAND_COUNT)

    /** True only while a spectrum consumer (the EQ graph) is attached. */
    @Volatile var active: Boolean = false
        private set

    /** Notified when [active] changes, used to enable/disable the Visualizer. */
    @Volatile var onActiveChanged: ((Boolean) -> Unit)? = null

    private var lastVizLogMs = 0L
    private val waveformRe = FloatArray(WINDOW_SIZE)
    private val waveformIm = FloatArray(WINDOW_SIZE)
    private val hann =
        FloatArray(WINDOW_SIZE) { i ->
            (0.5 - 0.5 * cos(2.0 * PI * i / (WINDOW_SIZE - 1))).toFloat()
        }

    fun setActive(enabled: Boolean) {
        if (active == enabled) return
        active = enabled
        if (!enabled) current.fill(0f)
        onActiveChanged?.invoke(enabled)
    }

    fun update(values: FloatArray) {
        current = values.copyOf()
    }

    fun read(): FloatArray = current

    /**
     * Primary fallback source: Visualizer FFT magnitudes, which need no extra FFT on our side.
     * [fft] is the raw byte array from Visualizer.OnDataCaptureListener.
     */
    fun updateFromVisualizerFft(fft: ByteArray, samplingRate: Int) {
        if (!active || fft.size < 4 || samplingRate <= 0) return
        val bins = fft.size / 2
        val binHz = samplingRate.toFloat() / fft.size
        for (band in 0 until BAND_COUNT) {
            val frequency = MIN_HZ * (MAX_HZ / MIN_HZ).pow(band.toFloat() / (BAND_COUNT - 1))
            val bin = (frequency / binHz).toInt().coerceIn(1, bins - 1)
            var magnitude = 0f
            for (b in (bin - 2).coerceAtLeast(1)..(bin + 2).coerceAtMost(bins - 1)) {
                val real = fft[b * 2].toInt() and 0xFF
                val imaginary = fft[b * 2 + 1].toInt() and 0xFF
                magnitude = max(magnitude, maxOf(real, imaginary).toFloat())
            }
            current[band] = max(current[band] * 0.8f, (magnitude / 160f).coerceIn(0f, 1f))
        }
        val now = System.currentTimeMillis()
        if (now - lastVizLogMs > 2000L) {
            lastVizLogMs = now
            Log.w(
                "KlydSpectrum",
                "viz fft bytes=${fft.size} rate=$samplingRate max=${current.maxOrNull() ?: 0f}",
            )
        }
    }

    /** Secondary source: 8-bit Visualizer waveform data, analysed with our own FFT. */
    fun updateFromWaveform(waveform: ByteArray) {
        if (!active || waveform.size < WINDOW_SIZE) return
        for (i in 0 until WINDOW_SIZE) {
            val sample = (waveform[i].toInt() and 0xFF) - 128
            waveformRe[i] = sample.toFloat() / 128f * hann[i]
            waveformIm[i] = 0f
        }
        fft(waveformRe, waveformIm)
        val binHz = 48000f / WINDOW_SIZE
        for (band in 0 until BAND_COUNT) {
            val frequency = MIN_HZ * (MAX_HZ / MIN_HZ).pow(band.toFloat() / (BAND_COUNT - 1))
            val bin = (frequency / binHz).toInt().coerceIn(1, WINDOW_SIZE / 2 - 1)
            var magnitude = 0f
            for (b in (bin - 1).coerceAtLeast(1)..(bin + 1).coerceAtMost(WINDOW_SIZE / 2 - 1)) {
                magnitude = max(magnitude, sqrt(waveformRe[b] * waveformRe[b] + waveformIm[b] * waveformIm[b]))
            }
            val db = 20f * log10(magnitude / WINDOW_SIZE + 1e-7f)
            current[band] = max(current[band] * 0.85f, ((db + 80f) / 80f).coerceIn(0f, 1f))
        }
    }

    private fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]
                re[i] = re[j]
                re[j] = tr
                val ti = im[i]
                im[i] = im[j]
                im[j] = ti
            }
        }
        var length = 2
        while (length <= n) {
            val angle = -2.0 * PI / length
            val wr = cos(angle).toFloat()
            val wi = sin(angle).toFloat()
            var i = 0
            while (i < n) {
                var cr = 1f
                var ci = 0f
                val half = length shr 1
                for (k in 0 until half) {
                    val ur = re[i + k]
                    val ui = im[i + k]
                    val vr = re[i + k + half] * cr - im[i + k + half] * ci
                    val vi = re[i + k + half] * ci + im[i + k + half] * cr
                    re[i + k] = ur + vr
                    im[i + k] = ui + vi
                    re[i + k + half] = ur - vr
                    im[i + k + half] = ui - vi
                    val next = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = next
                }
                i += length
            }
            length = length shl 1
        }
    }
}
