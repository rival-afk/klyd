/*
 * Copyright (c) 2026 Klyd Project
 * EqualizerAudioProcessor.kt is part of Klyd.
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

package org.rivalafk.klyd.playback.equalizer

import android.util.Log

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import javax.inject.Inject
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Center frequencies of the eight equalizer bands, in Hz. */
val EqualizerFrequencies = floatArrayOf(60f, 150f, 400f, 1000f, 2000f, 4000f, 8000f, 16000f)

/** A snapshot of the user's equalizer configuration. */
data class EqualizerConfig(
    val enabled: Boolean,
    val preampDb: Float,
    val bassDb: Float,
    val trebleDb: Float,
    val bands: FloatArray,
) {
    fun isNeutral() =
        !enabled ||
            (preampDb == 0f &&
                bassDb == 0f &&
                trebleDb == 0f &&
                bands.all { it == 0f })
}

/**
 * An [AudioProcessor] implementing a ten-band parametric equalizer:
 * eight peaking filters at [EqualizerFrequencies], a low shelf for bass, a high shelf for
 * treble and a final preamp gain. Everything runs on the interleaved 16-bit PCM stream, exactly
 * like [org.rivalafk.klyd.playback.replaygain.ReplayGainAudioProcessor].
 */
@OptIn(UnstableApi::class)
class EqualizerAudioProcessor
@Inject
constructor() : BaseAudioProcessor() {
    @Volatile private var config: EqualizerConfig = neutralConfig()
    @Volatile private var dsp: Dsp? = null
    private var sampleRate = 44100
    private var channels = 2
    private var debugLogged = false

    /** Push a new configuration from the UI thread. Safe to call during playback. */
    fun update(newConfig: EqualizerConfig) {
        config = newConfig.copy(bands = newConfig.bands.copyOf())
        rebuild()
    }

    private fun rebuild() {
        debugLogged = false
        dsp =
            if (config.isNeutral()) {
                null
            } else {
                Dsp(config, sampleRate.toFloat(), channels)
            }
        Log.w(
            "KlydEq",
            "rebuild enabled=${config.enabled} neutral=${config.isNeutral()} dsp=${dsp != null} " +
                "preamp=${config.preampDb} bass=${config.bassDb} treble=${config.trebleDb} " +
                "bands=${config.bands.joinToString { String.format("%.1f", it) }}",
        )
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        sampleRate = inputAudioFormat.sampleRate
        channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        rebuild()
        return inputAudioFormat
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        dsp?.reset()
    }

    override fun onReset() {
        super.onReset()
        dsp?.reset()
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val pos = inputBuffer.position()
        val limit = inputBuffer.limit()
        val buffer = replaceOutputBuffer(limit - pos)
        val active = dsp
        if (active == null) {
            buffer.put(inputBuffer.slice())
        } else {
            var frame = 0
            var inSum = 0.0
            var outSum = 0.0
            for (i in pos until limit step 2) {
                val sample = inputBuffer.getLeShort(i).toFloat() / 32768f
                val processed = active.process(frame % channels, sample)
                buffer.putLeShort(
                    processed.coerceIn(-1f, 1f).times(32767f).toInt().toShort()
                )
                if (!debugLogged) {
                    inSum += sample.toDouble() * sample
                    outSum += processed.toDouble() * processed
                }
                frame++
            }
            if (!debugLogged && (limit - pos) / 2 > 0) {
                debugLogged = true
                val count = (limit - pos) / 2
                Log.w(
                    "KlydEq",
                    "rms in=${sqrt(inSum / count)} out=${sqrt(outSum / count)} " +
                        "frames=$count channels=$channels",
                )
            }
        }
        inputBuffer.position(limit)
        buffer.flip()
    }

    private fun ByteBuffer.getLeShort(at: Int) =
        get(at + 1).toInt().shl(8).or(get(at).toInt().and(0xFF)).toShort()

    private fun ByteBuffer.putLeShort(short: Short) {
        put(short.toByte())
        put(short.toInt().shr(8).toByte())
    }

    private class Dsp(config: EqualizerConfig, sampleRate: Float, channels: Int) {
        private val filters: Array<Array<Biquad>>
        private val preamp = 10f.pow(config.preampDb / 20f)

        init {
            val coefficients = mutableListOf<Coefficients>()
            coefficients.add(lowShelf(120f, sampleRate, config.bassDb))
            coefficients.add(highShelf(5000f, sampleRate, config.trebleDb))
            EqualizerFrequencies.forEachIndexed { index, frequency ->
                coefficients.add(peaking(frequency, sampleRate, config.bands.getOrElse(index) { 0f }))
            }
            filters =
                Array(channels) {
                    coefficients.map { Biquad(it) }.toTypedArray()
                }
        }

        fun process(channel: Int, sample: Float): Float {
            var value = sample
            for (filter in filters[channel % filters.size]) {
                value = filter.process(value)
            }
            return value * preamp
        }

        fun reset() {
            for (bank in filters) {
                for (filter in bank) {
                    filter.reset()
                }
            }
        }
    }

    private data class Coefficients(
        val b0: Float,
        val b1: Float,
        val b2: Float,
        val a1: Float,
        val a2: Float,
    ) {
        companion object {
            val IDENTITY = Coefficients(1f, 0f, 0f, 0f, 0f)
        }
    }

    /** Transposed direct-form II biquad. */
    private class Biquad(c: Coefficients) {
        private var z1 = 0f
        private var z2 = 0f
        private val b0 = c.b0
        private val b1 = c.b1
        private val b2 = c.b2
        private val a1 = c.a1
        private val a2 = c.a2

        fun process(value: Float): Float {
            val out = b0 * value + z1
            z1 = b1 * value - a1 * out + z2
            z2 = b2 * value - a2 * out
            return out
        }

        fun reset() {
            z1 = 0f
            z2 = 0f
        }
    }

    companion object {
        fun neutralConfig() =
            EqualizerConfig(
                enabled = false,
                preampDb = 0f,
                bassDb = 0f,
                trebleDb = 0f,
                bands = FloatArray(EqualizerFrequencies.size),
            )

        /** Magnitude response in dB at [frequencies] for [config], matching the live DSP. */
        fun magnitudeResponseDb(
            config: EqualizerConfig,
            sampleRate: Float,
            frequencies: FloatArray,
        ): FloatArray {
            // A disabled EQ applies no DSP, so its response is a flat 0 dB line.
            if (!config.enabled) return FloatArray(frequencies.size)
            val coefficients = mutableListOf<Coefficients>()
            coefficients.add(lowShelf(120f, sampleRate, config.bassDb))
            coefficients.add(highShelf(5000f, sampleRate, config.trebleDb))
            EqualizerFrequencies.forEachIndexed { index, frequency ->
                coefficients.add(
                    peaking(frequency, sampleRate, config.bands.getOrElse(index) { 0f })
                )
            }
            val gain = 10f.pow(config.preampDb / 20f)
            return FloatArray(frequencies.size) { index ->
                val w = 2.0 * PI * frequencies[index] / sampleRate
                var magnitude = 1.0
                for (c in coefficients) {
                    val cosW = cos(w)
                    val sinW = -sin(w)
                    val cos2 = cos(2.0 * w)
                    val sin2 = -sin(2.0 * w)
                    val bReal = c.b0 + c.b1 * cosW + c.b2 * cos2
                    val bImag = c.b1 * sinW + c.b2 * sin2
                    val aReal = 1.0 + c.a1 * cosW + c.a2 * cos2
                    val aImag = c.a1 * sinW + c.a2 * sin2
                    magnitude *=
                        sqrt(bReal * bReal + bImag * bImag) /
                            sqrt(aReal * aReal + aImag * aImag)
                }
                (20.0 * log10(magnitude * gain)).toFloat()
            }
        }

        /** RBJ peaking EQ with a fixed Q of 1.0. */
        private fun peaking(frequency: Float, sampleRate: Float, gainDb: Float): Coefficients {
            if (gainDb == 0f || frequency >= sampleRate / 2f) return Coefficients.IDENTITY
            val w0 = 2.0 * PI * frequency / sampleRate
            val alpha = sin(w0) / 2.0 // Q = 1.0
            val a = 10.0.pow(gainDb / 40.0)
            val c = cos(w0)
            val b0 = 1.0 + alpha * a
            val b1 = -2.0 * c
            val b2 = 1.0 - alpha * a
            val a0 = 1.0 + alpha / a
            val a1 = -2.0 * c
            val a2 = 1.0 - alpha / a
            return Coefficients(
                (b0 / a0).toFloat(),
                (b1 / a0).toFloat(),
                (b2 / a0).toFloat(),
                (a1 / a0).toFloat(),
                (a2 / a0).toFloat(),
            )
        }

        /** RBJ low shelf, slope S = 1.0. */
        private fun lowShelf(frequency: Float, sampleRate: Float, gainDb: Float): Coefficients {
            if (gainDb == 0f || frequency >= sampleRate / 2f) return Coefficients.IDENTITY
            val w0 = 2.0 * PI * frequency / sampleRate
            val c = cos(w0)
            val a = 10.0.pow(gainDb / 40.0)
            // Shelf slope S = 1: alpha = sin(w0)/2 * sqrt((A + 1/A) * (1/S - 1) + 2).
            val alpha = sin(w0) / 2.0 * sqrt(2.0)
            val b0 = a * ((a + 1.0) - (a - 1.0) * c + 2.0 * sqrt(a) * alpha)
            val b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * c)
            val b2 = a * ((a + 1.0) - (a - 1.0) * c - 2.0 * sqrt(a) * alpha)
            val a0 = (a + 1.0) + (a - 1.0) * c + 2.0 * sqrt(a) * alpha
            val a1 = -2.0 * ((a - 1.0) + (a + 1.0) * c)
            val a2 = (a + 1.0) + (a - 1.0) * c - 2.0 * sqrt(a) * alpha
            return Coefficients(
                (b0 / a0).toFloat(),
                (b1 / a0).toFloat(),
                (b2 / a0).toFloat(),
                (a1 / a0).toFloat(),
                (a2 / a0).toFloat(),
            )
        }

        /** RBJ high shelf, slope S = 1.0. */
        private fun highShelf(frequency: Float, sampleRate: Float, gainDb: Float): Coefficients {
            if (gainDb == 0f || frequency >= sampleRate / 2f) return Coefficients.IDENTITY
            val w0 = 2.0 * PI * frequency / sampleRate
            val c = cos(w0)
            val a = 10.0.pow(gainDb / 40.0)
            val alpha = sin(w0) / 2.0 * sqrt(2.0)
            val b0 = a * ((a + 1.0) + (a - 1.0) * c + 2.0 * sqrt(a) * alpha)
            val b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * c)
            val b2 = a * ((a + 1.0) + (a - 1.0) * c - 2.0 * sqrt(a) * alpha)
            val a0 = (a + 1.0) - (a - 1.0) * c + 2.0 * sqrt(a) * alpha
            val a1 = 2.0 * ((a - 1.0) - (a + 1.0) * c)
            val a2 = (a + 1.0) - (a - 1.0) * c - 2.0 * sqrt(a) * alpha
            return Coefficients(
                (b0 / a0).toFloat(),
                (b1 / a0).toFloat(),
                (b2 / a0).toFloat(),
                (a1 / a0).toFloat(),
                (a2 / a0).toFloat(),
            )
        }
    }
}
