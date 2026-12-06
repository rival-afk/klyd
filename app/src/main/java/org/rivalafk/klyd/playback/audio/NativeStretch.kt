/*
 * Copyright (c) 2026 Klyd Project
 * NativeStretch.kt is part of Klyd.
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

import androidx.annotation.Keep
import java.nio.ByteBuffer

/** JNI bridge to the bundled Signalsmith Stretch implementation. */
@Keep
object NativeStretch {
    init {
        System.loadLibrary("klyd_stretch")
    }

    @JvmStatic external fun nativeCreate(sampleRate: Int, channels: Int): Long

    @JvmStatic external fun nativeDestroy(handle: Long)

    @JvmStatic external fun nativeReset(handle: Long)

    @JvmStatic external fun nativeSetParameters(handle: Long, speed: Float, pitch: Float)

    @JvmStatic external fun nativeInputLatency(handle: Long): Int

    @JvmStatic external fun nativeOutputLatency(handle: Long): Int

    /**
     * Processes [inputFrames] interleaved 16-bit frames from [inputBuffer] into [outputFrames]
     * interleaved 16-bit frames in [outputBuffer]. Both buffers must be direct.
     */
    @JvmStatic external fun nativeProcess(
        handle: Long,
        inputBuffer: ByteBuffer,
        inputFrames: Int,
        outputBuffer: ByteBuffer,
        outputFrames: Int,
    ): Int

    /** Drains the tail of the stream after end-of-stream. Returns written frames. */
    @JvmStatic external fun nativeFlush(
        handle: Long,
        outputBuffer: ByteBuffer,
        outputCapacityFrames: Int,
    ): Int
}
