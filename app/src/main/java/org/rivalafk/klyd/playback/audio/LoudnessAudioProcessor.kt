/*
 * Copyright (c) 2026 Klyd Project
 * LoudnessAudioProcessor.kt is part of Klyd.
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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.tan
import org.rivalafk.klyd.playback.PlaybackSettings

/**
 * Adaptive loudness normalizer with a genuine BS.1770 K-weighted meter.
 *
 * Unlike Spotify's fixed -14 LUFS playback normalization, this processor:
 *
 *  - aims at a deliberately loud -10 LUFS, so normal tracks are not pushed down;
 *  - limits attenuation to 6 dB, so a loud master is never made "much quieter";
 *  - uses the available 16-bit peak headroom for upward gain, and caps every
 *    sample at [PEAK_CEILING] so a quiet-but-peaky master is not clipped;
 *  - applies only part of the short-term (fragment) correction, so verses and
 *    choruses keep most of their intended dynamic contrast.
 *
 * The chain order is stretcher -> EQ -> this processor -> limiter, matching the
 * existing MSC-style playback chain.
 */
@UnstableApi
class LoudnessAudioProcessor
@Inject
constructor(
    private val playbackSettings: PlaybackSettings,
) : BaseAudioProcessor(), PlaybackSettings.Listener {
    @Volatile private var enabled = playbackSettings.loudnessEnabled
    @Volatile private var resetRequested = false
    private var sampleRate = 48_000
    private var channels = 2
    private var meter: Meter? = null
    private var gain = 1f
    private var targetGain = 1f
    private var attackCoeff = 0f
    private var releaseCoeff = 0f
    private var frame = FloatArray(2)

    fun attach() {
        playbackSettings.registerListener(this)
    }

    fun release() {
        playbackSettings.unregisterListener(this)
    }

    override fun onLoudnessSettingsChanged() {
        enabled = playbackSettings.loudnessEnabled
        // The audio thread owns the meter; ask it to clear stale state instead
        // of touching the filter memory from the settings thread.
        resetRequested = true
    }

    override fun onConfigure(
        inputAudioFormat: AudioProcessor.AudioFormat,
    ): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        sampleRate = inputAudioFormat.sampleRate
        channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        frame = FloatArray(channels)
        attackCoeff = (1.0 - exp(-1.0 / (ATTACK_SECONDS * sampleRate))).toFloat()
        releaseCoeff = (1.0 - exp(-1.0 / (RELEASE_SECONDS * sampleRate))).toFloat()
        meter = Meter(sampleRate, channels)
        resetState()
        return inputAudioFormat
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        resetState()
    }

    override fun onReset() {
        super.onReset()
        resetState()
    }

    private fun resetState() {
        meter?.reset()
        gain = 1f
        targetGain = 1f
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (resetRequested) {
            resetState()
            resetRequested = false
        }
        val pos = inputBuffer.position()
        val limit = inputBuffer.limit()
        val byteCount = limit - pos
        val out = replaceOutputBuffer(byteCount).order(ByteOrder.LITTLE_ENDIAN)
        if (!enabled) {
            out.put(inputBuffer.slice())
            inputBuffer.position(limit)
            out.flip()
            return
        }

        val frames = byteCount / (2 * channels)
        if (frames <= 0) {
            inputBuffer.position(limit)
            out.flip()
            return
        }
        val inShorts = inputBuffer.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val outShorts = out.asShortBuffer()
        val activeMeter = meter
        val inv = 1f / 32768f

        for (frameIndex in 0 until frames) {
            val base = frameIndex * channels
            var framePeak = 0f
            for (c in 0 until channels) {
                val x = inShorts.get(base + c) * inv
                frame[c] = x
                val a = abs(x)
                if (a > framePeak) framePeak = a
                val update = activeMeter?.push(c, x)
                if (update != null) {
                    updateTarget(update)
                }
            }

            val coeff = if (targetGain < gain) attackCoeff else releaseCoeff
            gain += coeff * (targetGain - gain)
            var applied = gain
            if (framePeak > PEAK_CEILING) {
                applied = min(applied, PEAK_CEILING / framePeak)
            }
            for (c in 0 until channels) {
                val value = (frame[c] * applied).coerceIn(-PEAK_CEILING, PEAK_CEILING)
                outShorts.put((value * 32767f).roundToInt().toShort())
            }
        }

        inputBuffer.position(limit)
        out.position(frames * channels * 2)
        out.flip()
    }

    private fun updateTarget(update: Meter.Update) {
        val shortLufs = update.shortTermLufs
        val integratedLufs = update.integratedLufs

        // Do not pump silence or the noise floor up to the target.
        if (shortLufs.isNaN() || shortLufs < SILENCE_LUFS) {
            return
        }

        val trackDb =
            if (integratedLufs.isNaN()) {
                0.0
            } else {
                (TARGET_LUFS - integratedLufs).coerceIn(-MAX_CUT_DB, MAX_BOOST_DB)
            }
        val fragmentDb =
            ((TARGET_LUFS - shortLufs) - trackDb)
                .coerceIn(-MAX_FRAGMENT_DB, MAX_FRAGMENT_DB) * FRAGMENT_STRENGTH
        val desiredDb = trackDb + fragmentDb
        val loudnessGain =
            (10.0.pow(desiredDb / 20.0).toFloat()).coerceIn(MIN_GAIN, MAX_GAIN)

        // The output is 16-bit PCM, so upward gain is limited by the peak
        // headroom of the current 100 ms window. This is the main reason the
        // result sounds louder than Spotify instead of quieter: quiet material
        // is lifted, loud material is only reduced when it actually needs it.
        val peakCap =
            if (update.peak > 0.0001f) {
                (PEAK_CEILING / update.peak).coerceIn(MIN_GAIN, MAX_GAIN)
            } else {
                MAX_GAIN
            }
        targetGain = min(loudnessGain, peakCap)
    }

    /**
     * A compact streaming BS.1770 meter. It keeps 100 ms sub-block sums, builds
     * 400 ms gating blocks every 100 ms, and exposes a 3 s short-term loudness
     * plus a gated integrated loudness for the current track.
     */
    private class Meter(
        private val sampleRate: Int,
        private val channels: Int,
    ) {
        private val analysisChannels = min(channels, 2)
        private val filters =
            Array(analysisChannels) {
                arrayOf(
                    LoudnessAudioProcessor.highShelf(sampleRate.toDouble()),
                    LoudnessAudioProcessor.highPass(sampleRate.toDouble()),
                )
            }
        private val subFrames = max(1, (sampleRate * 0.1).roundToInt())
        private val subSums = Array(analysisChannels) { DoubleArray(SHORT_BLOCKS) }
        private val currentSum = DoubleArray(analysisChannels)
        private val blockEnergies = ArrayList<Double>(1024)
        private var ringIndex = 0
        private var validSubBlocks = 0
        private var framesInSub = 0
        private var channelCursor = 0
        private var peak = 0f

        fun reset() {
            for (bank in filters) {
                for (filter in bank) filter.reset()
            }
            for (sums in subSums) sums.fill(0.0)
            currentSum.fill(0.0)
            blockEnergies.clear()
            ringIndex = 0
            validSubBlocks = 0
            framesInSub = 0
            channelCursor = 0
            peak = 0f
        }

        fun push(channel: Int, value: Float): Update? {
            if (channel < analysisChannels) {
                var filtered = value
                for (filter in filters[channel]) {
                    filtered = filter.process(filtered)
                }
                currentSum[channel] += filtered.toDouble() * filtered
            }
            val magnitude = abs(value)
            if (magnitude > peak) peak = magnitude

            channelCursor++
            if (channelCursor < channels) return null
            channelCursor = 0
            framesInSub++
            if (framesInSub < subFrames) return null
            framesInSub = 0
            return finishSubBlock()
        }

        private fun finishSubBlock(): Update {
            for (c in 0 until analysisChannels) {
                subSums[c][ringIndex] = currentSum[c]
                currentSum[c] = 0.0
            }
            ringIndex = (ringIndex + 1) % SHORT_BLOCKS
            validSubBlocks = min(validSubBlocks + 1, SHORT_BLOCKS)

            if (validSubBlocks >= GATE_SUB_BLOCKS) {
                val blockEnergy = energy(GATE_SUB_BLOCKS)
                if (blockEnergy > 0.0) {
                    blockEnergies.add(blockEnergy)
                    if (blockEnergies.size > MAX_GATE_BLOCKS) {
                        blockEnergies.removeAt(0)
                    }
                }
            }

            val shortEnergy = energy(SHORT_BLOCKS)
            val update =
                Update(
                    integratedLufs = integratedLufs(),
                    shortTermLufs = LoudnessAudioProcessor.toLufs(shortEnergy),
                    peak = peak,
                )
            peak = 0f
            return update
        }

        private fun energy(count: Int): Double {
            val n = min(count, validSubBlocks)
            if (n <= 0) return 0.0
            var total = 0.0
            for (c in 0 until analysisChannels) {
                var index = ringIndex - 1
                var taken = 0
                while (taken < n) {
                    if (index < 0) index += SHORT_BLOCKS
                    total += subSums[c][index]
                    index--
                    taken++
                }
            }
            return total / (n * 0.1 * sampleRate)
        }

        private fun integratedLufs(): Double {
            if (blockEnergies.isEmpty()) return Double.NaN
            var ungatedSum = 0.0
            var ungatedCount = 0
            for (energy in blockEnergies) {
                val lufs = LoudnessAudioProcessor.toLufs(energy)
                if (lufs > ABSOLUTE_GATE_LUFS) {
                    ungatedSum += energy
                    ungatedCount++
                }
            }
            if (ungatedCount == 0) return Double.NaN
            val relativeGate =
                LoudnessAudioProcessor.toLufs(ungatedSum / ungatedCount) - 10.0
            var gatedSum = 0.0
            var gatedCount = 0
            for (energy in blockEnergies) {
                val lufs = LoudnessAudioProcessor.toLufs(energy)
                if (lufs > ABSOLUTE_GATE_LUFS && lufs > relativeGate) {
                    gatedSum += energy
                    gatedCount++
                }
            }
            return if (gatedCount > 0) {
                LoudnessAudioProcessor.toLufs(gatedSum / gatedCount)
            } else {
                Double.NaN
            }
        }

        data class Update(
            val integratedLufs: Double,
            val shortTermLufs: Double,
            val peak: Float,
        )

        private companion object {
            const val SHORT_BLOCKS = 30
            const val GATE_SUB_BLOCKS = 4
            const val MAX_GATE_BLOCKS = 36_000
            const val ABSOLUTE_GATE_LUFS = -70.0
        }
    }

    private class Biquad(
        private val b0: Float,
        private val b1: Float,
        private val b2: Float,
        private val a1: Float,
        private val a2: Float,
    ) {
        private var z1 = 0f
        private var z2 = 0f

        fun process(x: Float): Float {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }

        fun reset() {
            z1 = 0f
            z2 = 0f
        }
    }

    private companion object {
        const val TARGET_LUFS = -10.0
        const val MAX_BOOST_DB = 9.0
        const val MAX_CUT_DB = 6.0
        const val MAX_FRAGMENT_DB = 6.0
        const val FRAGMENT_STRENGTH = 0.35
        const val SILENCE_LUFS = -50.0
        const val PEAK_CEILING = 0.985f
        const val MIN_GAIN = 0.25118864f // -12 dB
        const val MAX_GAIN = 2.8183829f // +9 dB
        const val ATTACK_SECONDS = 0.030
        const val RELEASE_SECONDS = 0.800

        fun highShelf(sampleRate: Double): Biquad {
            val f0 = 1681.974450955533
            val gainDb = 3.999843853973347
            val q = 0.7071752369554196
            val k = tan(PI * f0 / sampleRate)
            val vh = 10.0.pow(gainDb / 20.0)
            val vb = vh.pow(0.4996667741545416)
            val a0 = 1.0 + k / q + k * k
            return Biquad(
                b0 = ((vh + vb * k / q + k * k) / a0).toFloat(),
                b1 = (2.0 * (k * k - vh) / a0).toFloat(),
                b2 = ((vh - vb * k / q + k * k) / a0).toFloat(),
                a1 = (2.0 * (k * k - 1.0) / a0).toFloat(),
                a2 = ((1.0 - k / q + k * k) / a0).toFloat(),
            )
        }

        fun highPass(sampleRate: Double): Biquad {
            val f0 = 38.13547087602444
            val q = 0.5003270373238773
            val k = tan(PI * f0 / sampleRate)
            val a0 = 1.0 + k / q + k * k
            return Biquad(
                b0 = 1f,
                b1 = -2f,
                b2 = 1f,
                a1 = (2.0 * (k * k - 1.0) / a0).toFloat(),
                a2 = ((1.0 - k / q + k * k) / a0).toFloat(),
            )
        }

        fun toLufs(energy: Double): Double =
            if (energy > 0.0) -0.691 + 10.0 * log10(energy) else Double.NEGATIVE_INFINITY
    }
}
