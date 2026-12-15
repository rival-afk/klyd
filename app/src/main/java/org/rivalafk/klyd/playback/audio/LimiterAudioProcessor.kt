/*
 * Copyright (c) 2026 Klyd Project
 * LimiterAudioProcessor.kt is part of Klyd.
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
import androidx.media3.common.audio.AudioProcessor.EMPTY_BUFFER
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Look-ahead brick-wall limiter matching Music Speed Changer's `ExportLimiter`.
 *
 * MSC places its limiter after the equalizer, so a boosted preamp/band never
 * leaves the app above full scale. Klyd previously ended the chain at the
 * equalizer, which allowed clipping whenever the MSC-style +3 dB preamp or a
 * positive band was used. This processor closes that gap.
 *
 * Parameters reconstructed from the aarch64 binary: ceiling 0.988553,
 * 5 ms look-ahead and a 200 ms release (`1 - exp(-1 / (0.200 * fs))`).
 * The limiter is intentionally *not* sample-exact with MSC (that would also
 * require MSC's decoder and phase estimator); it matches the level and
 * transient behaviour closely enough for playback parity.
 */
@UnstableApi
class LimiterAudioProcessor : BaseAudioProcessor() {
    private var sampleRate = 48_000
    private var channels = 2
    private var lookaheadFrames = 0
    private var releaseCoeff = 0f
    private var attackCoeff = 0f

    private var delay = FloatArray(0)
    private var ringSize = 0

    // Monotonic deque of peaks covering [writeIndex - lookahead, writeIndex].
    private var dequeIndex = LongArray(0)
    private var dequePeak = FloatArray(0)
    private var head = 0
    private var countOfPeaks = 0

    private var writeIndex = 0L
    private var gain = 1f

    private var ending = false
    private var tailProduced = false
    private var tailBuffer: ByteBuffer = EMPTY_BUFFER

    override fun onConfigure(
        inputAudioFormat: AudioProcessor.AudioFormat,
    ): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        sampleRate = inputAudioFormat.sampleRate
        channels = inputAudioFormat.channelCount.coerceAtLeast(1)

        lookaheadFrames = ceil(LOOKAHEAD_SECONDS * sampleRate).toInt().coerceAtLeast(1)
        // One extra slot for the monotonic deque (the window can momentarily
        // hold lookahead + 2 entries between push and drop).
        ringSize = lookaheadFrames + 2
        delay = FloatArray(ringSize * channels)
        dequeIndex = LongArray(ringSize)
        dequePeak = FloatArray(ringSize)
        tailBuffer = ByteBuffer.allocateDirect(lookaheadFrames * channels * 2)
            .order(ByteOrder.nativeOrder())

        releaseCoeff = (1.0 - exp(-1.0 / (RELEASE_SECONDS * sampleRate))).toFloat()
        // A short attack smooths the gain step while the look-ahead has already
        // lowered it before the peak reaches the output.
        attackCoeff = (1.0 - exp(-1.0 / (ATTACK_SECONDS * sampleRate))).toFloat()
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
        head = 0
        countOfPeaks = 0
        writeIndex = 0L
        gain = 1f
        ending = false
        tailProduced = false
        delay.fill(0f)
    }

    override fun onQueueEndOfStream() {
        ending = true
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val pos = inputBuffer.position()
        val limit = inputBuffer.limit()
        val byteCount = limit - pos
        val frames = byteCount / (2 * channels)
        val out = replaceOutputBuffer(frames * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        if (frames <= 0) {
            inputBuffer.position(limit)
            out.flip()
            return
        }

        val inShorts = inputBuffer.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val outShorts = out.asShortBuffer()
        val inv = 1f / 32768f

        for (frame in 0 until frames) {
            val inBase = frame * channels
            var peak = 0f
            val delayBase = ((writeIndex % ringSize).toInt()) * channels
            for (c in 0 until channels) {
                val s = inShorts.get(inBase + c) * inv
                delay[delayBase + c] = s
                val a = abs(s)
                if (a > peak) peak = a
            }
            pushPeak(writeIndex, peak)
            dropOldPeaks(writeIndex - lookaheadFrames)
            val windowPeak = dequePeak[head]
            val target = if (windowPeak > CEILING) CEILING / windowPeak else 1f
            gain += (if (target < gain) attackCoeff else releaseCoeff) * (target - gain)
            if (gain < 0f) gain = 0f else if (gain > 1f) gain = 1f

            val outIndex = writeIndex - lookaheadFrames
            if (outIndex < 0L) {
                for (c in 0 until channels) outShorts.put(0)
            } else {
                val readBase = ((outIndex % ringSize).toInt()) * channels
                for (c in 0 until channels) {
                    val v = (delay[readBase + c] * gain).coerceIn(-CEILING, CEILING)
                    outShorts.put((v * 32767f).roundToInt().toShort())
                }
            }
            writeIndex++
        }

        inputBuffer.position(limit)
        out.position(frames * channels * 2)
        out.flip()
    }

    /**
     * Media3 drains the normal buffer first, then asks for the look-ahead tail.
     * Without this the last 5 ms of every track would be dropped.
     */
    override fun getOutput(): ByteBuffer {
        val normal = super.getOutput()
        if (normal.hasRemaining()) return normal
        if (ending && !tailProduced) {
            tailProduced = true
            return buildTail()
        }
        return EMPTY_BUFFER
    }

    private fun buildTail(): ByteBuffer {
        tailBuffer.clear()
        val tailShorts = tailBuffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val first = writeIndex - lookaheadFrames
        if (first < 0L) {
            tailBuffer.limit(0)
            return tailBuffer
        }
        for (index in first until writeIndex) {
            val base = ((index % ringSize).toInt()) * channels
            var peak = 0f
            for (c in 0 until channels) {
                val a = abs(delay[base + c])
                if (a > peak) peak = a
            }
            val target = if (peak > CEILING) CEILING / peak else 1f
            gain += (if (target < gain) attackCoeff else releaseCoeff) * (target - gain)
            if (gain < 0f) gain = 0f else if (gain > 1f) gain = 1f
            for (c in 0 until channels) {
                val v = (delay[base + c] * gain).coerceIn(-CEILING, CEILING)
                tailShorts.put((v * 32767f).roundToInt().toShort())
            }
        }
        tailBuffer.position(0)
        tailBuffer.limit(lookaheadFrames * channels * 2)
        return tailBuffer
    }

    private fun pushPeak(index: Long, peak: Float) {
        while (countOfPeaks > 0) {
            val back = (head + countOfPeaks - 1) % ringSize
            if (dequePeak[back] > peak) break
            countOfPeaks--
        }
        val slot = (head + countOfPeaks) % ringSize
        dequeIndex[slot] = index
        dequePeak[slot] = peak
        countOfPeaks++
    }

    private fun dropOldPeaks(minIndex: Long) {
        while (countOfPeaks > 0 && dequeIndex[head] < minIndex) {
            head = (head + 1) % ringSize
            countOfPeaks--
        }
    }

    private companion object {
        const val CEILING = 0.988553f
        const val LOOKAHEAD_SECONDS = 0.005
        const val RELEASE_SECONDS = 0.200
        const val ATTACK_SECONDS = 0.001
    }
}
