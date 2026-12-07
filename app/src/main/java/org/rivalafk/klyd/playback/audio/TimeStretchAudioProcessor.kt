/*
 * Copyright (c) 2026 Klyd Project
 * TimeStretchAudioProcessor.kt is part of Klyd.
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

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.EMPTY_BUFFER
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.ceil

/**
 * High-quality tempo/pitch processor backed by Signalsmith Stretch.
 *
 * Media3's built-in Sonic processor is fast but gets noticeably rough when slowing music down.
 * Music Speed Changer uses zplane Elastique for this; Signalsmith Stretch is an open-source
 * spectral stretcher that sounds much closer to it (and preserves formants while pitch shifting).
 */
@UnstableApi
class TimeStretchAudioProcessor : BaseAudioProcessor() {
    @Volatile private var speed = 1f
    @Volatile private var pitch = 1f
    private var nativeSpeed = 1f
    private var nativePitch = 1f
    private var applyAtRealtimeMs = Long.MAX_VALUE

    private var pendingSampleRate = 0
    private var pendingChannelCount = 0
    private var sampleRate = 0
    private var channelCount = 0

    private var nativeHandle = 0L
    private var inputFramesQueued = 0L
    private var outputFramesProduced = 0L
    private var outputFraction = 0.0

    private var pendingOutput: ByteBuffer = EMPTY_BUFFER
    private var ending = false
    private var tailProduced = false

    fun setSpeed(value: Float) {
        val coerced = value.coerceIn(0.01f, 10f)
        if (speed == coerced) return
        speed = coerced
        // Keep the current sound running while the new tempo is being prepared, then switch
        // once at a buffer boundary instead of changing parameters mid-stream.
        applyAtRealtimeMs = SystemClock.elapsedRealtime() + SWITCH_DELAY_MS
    }

    fun setPitch(value: Float) {
        val coerced = value.coerceIn(0.01f, 16f)
        if (pitch == coerced) return
        pitch = coerced
        applyAtRealtimeMs = SystemClock.elapsedRealtime() + SWITCH_DELAY_MS
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        pendingSampleRate = inputAudioFormat.sampleRate
        pendingChannelCount = inputAudioFormat.channelCount
        return AudioFormat(
            inputAudioFormat.sampleRate,
            inputAudioFormat.channelCount,
            C.ENCODING_PCM_16BIT,
        )
    }

    override fun isActive(): Boolean =
        super.isActive() &&
            (abs(speed - 1f) > CLOSE_THRESHOLD || abs(pitch - 1f) > CLOSE_THRESHOLD)

    override fun onFlush(streamMetadata: StreamMetadata) {
        pendingOutput = EMPTY_BUFFER
        ending = false
        tailProduced = false
        inputFramesQueued = 0L
        outputFramesProduced = 0L
        outputFraction = 0.0

        if (!isActive() || pendingSampleRate <= 0 || pendingChannelCount <= 0) {
            releaseNative()
            return
        }

        if (nativeHandle == 0L ||
            sampleRate != pendingSampleRate ||
            channelCount != pendingChannelCount
        ) {
            releaseNative()
            nativeHandle = NativeStretch.nativeCreate(pendingSampleRate, pendingChannelCount)
            sampleRate = pendingSampleRate
            channelCount = pendingChannelCount
        }

        if (nativeHandle != 0L) {
            NativeStretch.nativeReset(nativeHandle)
            NativeStretch.nativeSetParameters(nativeHandle, speed, pitch)
            nativeSpeed = speed
            nativePitch = pitch
            applyAtRealtimeMs = Long.MAX_VALUE
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val handle = nativeHandle
        if (handle == 0L || channelCount <= 0) {
            inputBuffer.position(inputBuffer.limit())
            return
        }

        applyPendingParametersIfDue()

        val bytesPerFrame = channelCount * 2
        val frames = inputBuffer.remaining() / bytesPerFrame
        if (frames <= 0) {
            inputBuffer.position(inputBuffer.limit())
            return
        }

        val exact = frames.toDouble() / speed + outputFraction
        var outputFrames = exact.toInt()
        if (outputFrames < 1) {
            // Keep the stream moving even at extreme speed ratios; the fraction debt is repaid
            // on the next buffer.
            outputFrames = 1
        }
        outputFraction = exact - outputFrames

        val outputBytes = outputFrames * bytesPerFrame
        val output =
            ByteBuffer.allocateDirect(outputBytes).order(ByteOrder.nativeOrder())
        val inputSlice = inputBuffer.slice().order(ByteOrder.nativeOrder())
        val written =
            NativeStretch.nativeProcess(
                handle,
                inputSlice,
                frames,
                output,
                outputFrames,
            )
        inputBuffer.position(inputBuffer.limit())
        inputFramesQueued += frames

        if (written > 0) {
            output.position(0)
            output.limit(written * bytesPerFrame)
            pendingOutput = output
            outputFramesProduced += written
        } else {
            pendingOutput = EMPTY_BUFFER
        }
    }

    override fun onQueueEndOfStream() {
        ending = true
    }

    override fun getOutput(): ByteBuffer {
        val current = pendingOutput
        if (current.hasRemaining()) {
            pendingOutput = EMPTY_BUFFER
            return current
        }
        pendingOutput = EMPTY_BUFFER

        if (ending && !tailProduced) {
            produceTail()
            val tail = pendingOutput
            if (tail.hasRemaining()) {
                pendingOutput = EMPTY_BUFFER
                return tail
            }
        }
        return EMPTY_BUFFER
    }

    override fun isEnded(): Boolean =
        ending && tailProduced && !pendingOutput.hasRemaining()

    override fun onReset() {
        releaseNative()
        speed = 1f
        pitch = 1f
        nativeSpeed = 1f
        nativePitch = 1f
        applyAtRealtimeMs = Long.MAX_VALUE
        pendingSampleRate = 0
        pendingChannelCount = 0
        sampleRate = 0
        channelCount = 0
        inputFramesQueued = 0L
        outputFramesProduced = 0L
        outputFraction = 0.0
        pendingOutput = EMPTY_BUFFER
        ending = false
        tailProduced = false
    }

    /**
     * Returns the media duration corresponding to a playout duration, using the actual number of
     * input/output frames processed so far. ExoPlayer uses this for the seek bar and position.
     */
    fun getMediaDuration(playoutDuration: Long): Long {
        if (!isActive()) return playoutDuration
        val produced = outputFramesProduced
        if (produced <= 0L) return (playoutDuration * speed).toLong()
        return Util.scaleLargeTimestamp(playoutDuration, inputFramesQueued, produced)
    }

    override fun getDurationAfterProcessorApplied(durationUs: Long): Long {
        if (speed <= 0f) return durationUs
        return (durationUs / speed).toLong()
    }

    private fun produceTail() {
        tailProduced = true
        val handle = nativeHandle
        if (handle == 0L || channelCount <= 0 || sampleRate <= 0) return

        val inputLatency = NativeStretch.nativeInputLatency(handle)
        val outputLatency = NativeStretch.nativeOutputLatency(handle)
        val capacityFrames =
            (ceil(inputLatency.toDouble() / speed).toInt() + outputLatency + 4)
                .coerceAtLeast(1)
        val bytesPerFrame = channelCount * 2
        val output =
            ByteBuffer.allocateDirect(capacityFrames * bytesPerFrame)
                .order(ByteOrder.nativeOrder())
        val written = NativeStretch.nativeFlush(handle, output, capacityFrames)
        if (written > 0) {
            output.position(0)
            output.limit(written * bytesPerFrame)
            pendingOutput = output
            outputFramesProduced += written
        }
    }

    private fun applyPendingParametersIfDue() {
        val handle = nativeHandle
        if (handle == 0L || applyAtRealtimeMs == Long.MAX_VALUE) return
        if (SystemClock.elapsedRealtime() < applyAtRealtimeMs) return
        if (nativeSpeed != speed || nativePitch != pitch) {
            NativeStretch.nativeSetParameters(handle, speed, pitch)
            nativeSpeed = speed
            nativePitch = pitch
        }
        applyAtRealtimeMs = Long.MAX_VALUE
    }

    private fun releaseNative() {
        if (nativeHandle != 0L) {
            NativeStretch.nativeDestroy(nativeHandle)
            nativeHandle = 0L
        }
    }

    private companion object {
        private const val CLOSE_THRESHOLD = 0.0001f
        private const val SWITCH_DELAY_MS = 150L
    }
}
