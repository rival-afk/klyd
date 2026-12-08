/*
 * Copyright (c) 2026 Klyd Project
 * SpectrumCaptureAudioProcessor.kt is part of Klyd.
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

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** Pass-through processor that feeds a small real-time FFT for the equalizer graph. */
@UnstableApi
class SpectrumCaptureAudioProcessor : BaseAudioProcessor() {
    private val windowSize = 1024
    private val window = FloatArray(windowSize)
    private val real = FloatArray(windowSize)
    private val imag = FloatArray(windowSize)
    private val bars = FloatArray(LiveSpectrum.BAND_COUNT)
    private var windowIndex = 0
    private var sampleRate = 44100
    private var pcmFloat = false
    private var lastLogMs = 0L

    init {
        for (i in 0 until windowSize) {
            window[i] = (0.5 - 0.5 * cos(2.0 * PI * i / (windowSize - 1))).toFloat()
        }
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (
            inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        pcmFloat = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        sampleRate = inputAudioFormat.sampleRate
        return inputAudioFormat
    }

    override fun isActive(): Boolean = true

    override fun queueInput(inputBuffer: ByteBuffer) {
        val pos = inputBuffer.position()
        val limit = inputBuffer.limit()
        val out = replaceOutputBuffer(limit - pos)

        // Pass the audio through byte-for-byte; work on a duplicate so the sink sees no changes.
        val source = inputBuffer.duplicate()
        source.position(pos)
        source.limit(limit)
        out.put(source)
        inputBuffer.position(limit)
        out.flip()

        if (!LiveSpectrum.active) {
            if (windowIndex != 0) {
                window.fill(0f)
                windowIndex = 0
                bars.fill(0f)
            }
            return
        }

        val reader =
            inputBuffer.duplicate().apply {
                position(pos)
                limit(limit)
                order(ByteOrder.LITTLE_ENDIAN)
            }
        val step = if (pcmFloat) 4 else 2
        var offset = pos
        while (offset + step <= limit) {
            val sample =
                if (pcmFloat) reader.getFloat(offset) else reader.getShort(offset) / 32768f
            real[windowIndex] = sample * window[windowIndex]
            imag[windowIndex] = 0f
            windowIndex++
            if (windowIndex == windowSize) {
                analyse()
                windowIndex = 0
            }
            offset += step
        }
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        window.fill(0f)
        windowIndex = 0
    }

    private fun analyse() {
        fft(real, imag)
        val binHz = sampleRate.toFloat() / windowSize
        for (band in 0 until LiveSpectrum.BAND_COUNT) {
            val frequency =
                MIN_HZ * (MAX_HZ / MIN_HZ).pow(band.toFloat() / (LiveSpectrum.BAND_COUNT - 1))
            val bin = (frequency / binHz).toInt().coerceIn(1, windowSize / 2 - 1)
            var magnitude = 0f
            for (b in (bin - 1).coerceAtLeast(1)..(bin + 1).coerceAtMost(windowSize / 2 - 1)) {
                magnitude = max(magnitude, sqrt(real[b] * real[b] + imag[b] * imag[b]))
            }
            val db = 20f * log10(magnitude / windowSize + 1e-7f)
            val normalized = ((db + 80f) / 80f).coerceIn(0f, 1f)
            bars[band] = max(bars[band] * 0.82f, normalized)
        }
        LiveSpectrum.update(bars)
        val now = System.currentTimeMillis()
        if (now - lastLogMs > 2000L) {
            lastLogMs = now
            Log.w("KlydSpectrum", "proc max=${bars.maxOrNull() ?: 0f} float=$pcmFloat sr=$sampleRate")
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
            val wLenRe = cos(angle).toFloat()
            val wLenIm = sin(angle).toFloat()
            var i = 0
            while (i < n) {
                var wr = 1f
                var wi = 0f
                val half = length shr 1
                for (k in 0 until half) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + half] * wr - im[i + k + half] * wi
                    val vIm = re[i + k + half] * wi + im[i + k + half] * wr
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + half] = uRe - vRe
                    im[i + k + half] = uIm - vIm
                    val nextWr = wr * wLenRe - wi * wLenIm
                    wi = wr * wLenIm + wi * wLenRe
                    wr = nextWr
                }
                i += length
            }
            length = length shl 1
        }
    }

    private companion object {
        const val MIN_HZ = 40f
        const val MAX_HZ = 16000f
    }
}
