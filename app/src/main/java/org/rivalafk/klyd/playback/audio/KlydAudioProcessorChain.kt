/*
 * Copyright (c) 2026 Klyd Project
 * KlydAudioProcessorChain.kt is part of Klyd.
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

import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor

/**
 * Media3 audio chain that replaces ExoPlayer's built-in Sonic stretcher with
 * [TimeStretchAudioProcessor].
 *
 * Music Speed Changer runs its equalizer *after* the time/pitch stretcher and
 * immediately before the export limiter. Keeping the same order matters because
 * the stretcher's phase decisions are made on the un-equalized signal and the
 * EQ then shapes the stretched output. [LimiterAudioProcessor] mirrors MSC's
 * 0.988553 ceiling / 5 ms look-ahead / 200 ms release so boosted bands cannot
 * clip the output.
 */
@UnstableApi
class KlydAudioProcessorChain(
    preProcessors: Array<AudioProcessor>,
    postProcessors: Array<AudioProcessor>,
    private val silenceSkippingProcessor: SilenceSkippingAudioProcessor,
    private val stretcher: TimeStretchAudioProcessor,
) : AudioProcessorChain {
    private val processors =
        preProcessors +
            arrayOf<AudioProcessor>(silenceSkippingProcessor, stretcher) +
            postProcessors

    override fun getAudioProcessors(): Array<AudioProcessor> = processors

    override fun applyPlaybackParameters(
        playbackParameters: PlaybackParameters,
    ): PlaybackParameters {
        stretcher.setSpeed(playbackParameters.speed)
        stretcher.setPitch(playbackParameters.pitch)
        return playbackParameters
    }

    override fun applySkipSilenceEnabled(skipSilenceEnabled: Boolean): Boolean {
        silenceSkippingProcessor.setEnabled(skipSilenceEnabled)
        return skipSilenceEnabled
    }

    override fun getMediaDuration(playoutDuration: Long): Long =
        stretcher.getMediaDuration(playoutDuration)

    override fun getSkippedOutputFrameCount(): Long =
        silenceSkippingProcessor.skippedFrames
}
