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

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Latest 64 log-spaced spectrum bands, in 0..1 normalized dB. Read from the UI thread. */
object LiveSpectrum {
    const val BAND_COUNT = 64

    @Volatile private var current: FloatArray = FloatArray(BAND_COUNT)

    fun update(values: FloatArray) {
        current = values.copyOf()
    }

    fun read(): FloatArray = current

    /** Fallback source when the audio processor is bypassed: 8-bit Visualizer waveform data. */
    fun updateFromWaveform(waveform: ByteArray) {
        val n = 1024
        if (waveform.size < n) return
        val re = FloatArray(n)
        val im = FloatArray(n)
        for (i in 0 until n) {
            val sample = (waveform[i].toInt() and 0xFF) - 128
            re[i] = sample.toFloat() / 128f * (0.5f - 0.5f * cos(2.0 * PI * i / (n - 1))).toFloat()
        }
        fft(re, im)
        for (band in 0 until BAND_COUNT) {
            val frequency = MIN_HZ * (MAX_HZ / MIN_HZ).pow(band.toFloat() / (BAND_COUNT - 1))
            val bin = (frequency / (48000f / n)).toInt().coerceIn(1, n / 2 - 1)
            var magnitude = 0f
            for (b in (bin - 1).coerceAtLeast(1)..(bin + 1).coerceAtMost(n / 2 - 1)) {
                magnitude = max(magnitude, sqrt(re[b] * re[b] + im[b] * im[b]))
            }
            val db = 20f * log10(magnitude / n + 1e-7f)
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

    private const val MIN_HZ = 40f
    private const val MAX_HZ = 16000f
}
