/*
 * Copyright (c) 2023 Klyd Project
 * PlaybackSettings.kt is part of Klyd.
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
 
package org.rivalafk.klyd.playback

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import org.rivalafk.klyd.IntegerTable
import org.rivalafk.klyd.R
import org.rivalafk.klyd.playback.replaygain.ReplayGainMode
import org.rivalafk.klyd.playback.replaygain.ReplayGainPreAmp
import org.rivalafk.klyd.settings.Settings
import timber.log.Timber as L

/**
 * User configuration specific to the playback system.
 *
 * @author rival-afk (rival-afk)
 */
interface PlaybackSettings : Settings<PlaybackSettings.Listener> {
    /** The action to display on the playback bar. */
    val barAction: ActionMode
    /** Whether to start playback when a headset is plugged in. */
    val headsetAutoplay: Boolean
    /** The current ReplayGain configuration. */
    val replayGainMode: ReplayGainMode
    /** The current ReplayGain pre-amp configuration. */
    var replayGainPreAmp: ReplayGainPreAmp
    /**
     * Whether the adaptive loudness normalizer is engaged. When it is on,
     * ReplayGain is bypassed so the two systems do not fight each other.
     */
    val loudnessEnabled: Boolean
    /** How to play a song from a general list of songs, specified by [PlaySong] */
    val playInListWith: PlaySong
    /**
     * How to play a song from a parent item, specified by [PlaySong]. Null if to delegate to the UI
     * context.
     */
    val inParentPlaybackMode: PlaySong?
    /** Whether to keep shuffle on when playing a new Song. */
    val keepShuffle: Boolean
    /** Whether to rewind when the skip previous button is pressed before skipping back. */
    val rewindWithPrev: Boolean
    /** Whether a song should pause after every repeat. */
    val pauseOnRepeat: Boolean
    /** Whether to maintain the play/pause state when skipping or editing the queue */
    val rememberPause: Boolean
    /** Whether to always exit when task is removed, even if playing. */
    val exitOnTaskRemoval: Boolean

    /** Whether the internal parametric equalizer is engaged. */
    var equalizerEnabled: Boolean
    /** Pre-amplification in dB, applied after all filters. */
    var equalizerPreAmp: Float
    /** Low-shelf bass boost in dB. */
    var equalizerBass: Float
    /** High-shelf treble boost in dB. */
    var equalizerTreble: Float
    /** Gains in dB of the eight peaking bands. */
    var equalizerBands: FloatArray
    /** Playback tempo in percent (100 = original speed). */
    var tempoPercent: Int
    /** Playback pitch shift in semitones. */
    var pitchSemitones: Float

    interface Listener {
        /** Called when one of the ReplayGain configurations have changed. */
        fun onReplayGainSettingsChanged() {}

        /** Called when the adaptive loudness normalizer was toggled. */
        fun onLoudnessSettingsChanged() {}

        /** Called when [barAction] has changed. */
        fun onBarActionChanged() {}

        /** Called when [pauseOnRepeat] has changed. */
        fun onPauseOnRepeatChanged() {}

        /** Called when the equalizer configuration has changed. */
        fun onEqualizerSettingsChanged() {}

        /** Called when tempo or pitch has changed. */
        fun onPlaybackRateChanged() {}
    }
}

class PlaybackSettingsImpl @Inject constructor(@ApplicationContext context: Context) :
    Settings.Impl<PlaybackSettings.Listener>(context), PlaybackSettings {
    override val playInListWith: PlaySong
        get() =
            PlaySong.fromIntCode(
                sharedPreferences.getInt(
                    getString(R.string.set_key_play_in_list_with),
                    Int.MIN_VALUE,
                ),
            ) ?: PlaySong.FromAll

    override val inParentPlaybackMode: PlaySong?
        get() =
            PlaySong.fromIntCode(
                sharedPreferences.getInt(
                    getString(R.string.set_key_play_in_parent_with),
                    Int.MIN_VALUE,
                ),
            )

    override val barAction: ActionMode
        get() =
            ActionMode.fromIntCode(
                sharedPreferences.getInt(getString(R.string.set_key_bar_action), Int.MIN_VALUE),
            ) ?: ActionMode.NEXT

    override val headsetAutoplay: Boolean
        get() = sharedPreferences.getBoolean(getString(R.string.set_key_headset_autoplay), false)

    override val replayGainMode: ReplayGainMode
        get() =
            ReplayGainMode.fromIntCode(
                sharedPreferences.getInt(getString(R.string.set_key_replay_gain), Int.MIN_VALUE),
            ) ?: ReplayGainMode.DYNAMIC

    override var replayGainPreAmp: ReplayGainPreAmp
        get() =
            ReplayGainPreAmp(
                sharedPreferences.getFloat(getString(R.string.set_key_pre_amp_with), 0f),
                sharedPreferences.getFloat(getString(R.string.set_key_pre_amp_without), 0f),
            )
        set(value) {
            sharedPreferences.edit {
                putFloat(getString(R.string.set_key_pre_amp_with), value.with)
                putFloat(getString(R.string.set_key_pre_amp_without), value.without)
                apply()
            }
        }

    override val loudnessEnabled: Boolean
        get() =
            sharedPreferences.getBoolean(
                getString(R.string.set_key_loudness_enabled),
                true,
            )

    override val keepShuffle: Boolean
        get() = sharedPreferences.getBoolean(getString(R.string.set_key_keep_shuffle), true)

    override val rewindWithPrev: Boolean
        get() = sharedPreferences.getBoolean(getString(R.string.set_key_rewind_prev), true)

    override val pauseOnRepeat: Boolean
        get() = sharedPreferences.getBoolean(getString(R.string.set_key_repeat_pause), false)

    override val rememberPause: Boolean
        get() = sharedPreferences.getBoolean(getString(R.string.set_key_remember_pause), false)

    override val exitOnTaskRemoval: Boolean
        get() = sharedPreferences.getBoolean(getString(R.string.set_key_task_exit), false)

    override var equalizerEnabled: Boolean
        get() = sharedPreferences.getBoolean(getString(R.string.set_key_eq_enabled), false)
        set(value) {
            sharedPreferences.edit {
                putBoolean(getString(R.string.set_key_eq_enabled), value).apply()
            }
        }

    override var equalizerPreAmp: Float
        get() = sharedPreferences.getFloat(getString(R.string.set_key_eq_preamp), 0f)
        set(value) {
            sharedPreferences.edit { putFloat(getString(R.string.set_key_eq_preamp), value).apply() }
        }

    override var equalizerBass: Float
        get() = sharedPreferences.getFloat(getString(R.string.set_key_eq_bass), 0f)
        set(value) {
            sharedPreferences.edit { putFloat(getString(R.string.set_key_eq_bass), value).apply() }
        }

    override var equalizerTreble: Float
        get() = sharedPreferences.getFloat(getString(R.string.set_key_eq_treble), 0f)
        set(value) {
            sharedPreferences.edit { putFloat(getString(R.string.set_key_eq_treble), value).apply() }
        }

    override var equalizerBands: FloatArray
        get() =
            floatArrayOf(
                sharedPreferences.getFloat(getString(R.string.set_key_eq_band_0), 0f),
                sharedPreferences.getFloat(getString(R.string.set_key_eq_band_1), 0f),
                sharedPreferences.getFloat(getString(R.string.set_key_eq_band_2), 0f),
                sharedPreferences.getFloat(getString(R.string.set_key_eq_band_3), 0f),
                sharedPreferences.getFloat(getString(R.string.set_key_eq_band_4), 0f),
                sharedPreferences.getFloat(getString(R.string.set_key_eq_band_5), 0f),
                sharedPreferences.getFloat(getString(R.string.set_key_eq_band_6), 0f),
                sharedPreferences.getFloat(getString(R.string.set_key_eq_band_7), 0f),
            )
        set(value) {
            sharedPreferences.edit {
                for (index in 0 until 8) {
                    putFloat(
                        getString(bandKeys[index]),
                        value.getOrElse(index) { 0f },
                    )
                }
                apply()
            }
        }

    override var tempoPercent: Int
        get() = sharedPreferences.getInt(getString(R.string.set_key_tempo), 100)
        set(value) {
            sharedPreferences.edit { putInt(getString(R.string.set_key_tempo), value).apply() }
        }

    override var pitchSemitones: Float
        get() = sharedPreferences.getFloat(getString(R.string.set_key_pitch), 0f)
        set(value) {
            sharedPreferences.edit { putFloat(getString(R.string.set_key_pitch), value).apply() }
        }

    override fun migrate() {
        // MusicMode was converted to PlaySong in 3.2.0
        fun Int.migrateMusicMode() =
            when (this) {
                IntegerTable.MUSIC_MODE_SONGS -> PlaySong.FromAll
                IntegerTable.MUSIC_MODE_ALBUMS -> PlaySong.FromAlbum
                IntegerTable.MUSIC_MODE_ARTISTS -> PlaySong.FromArtist(null)
                IntegerTable.MUSIC_MODE_GENRES -> PlaySong.FromGenre(null)
                else -> null
            }

        if (sharedPreferences.contains(OLD_KEY_LIB_MUSIC_PLAYBACK_MODE)) {
            L.d("Migrating $OLD_KEY_LIB_MUSIC_PLAYBACK_MODE")

            val mode =
                sharedPreferences
                    .getInt(OLD_KEY_LIB_MUSIC_PLAYBACK_MODE, Int.MIN_VALUE)
                    .migrateMusicMode()

            sharedPreferences.edit {
                putInt(
                    getString(R.string.set_key_play_in_list_with),
                    mode?.intCode ?: Int.MIN_VALUE,
                )
                remove(OLD_KEY_LIB_MUSIC_PLAYBACK_MODE)
                apply()
            }
        }

        if (sharedPreferences.contains(OLD_KEY_DETAIL_MUSIC_PLAYBACK_MODE)) {
            L.d("Migrating $OLD_KEY_DETAIL_MUSIC_PLAYBACK_MODE")

            val mode =
                sharedPreferences
                    .getInt(OLD_KEY_DETAIL_MUSIC_PLAYBACK_MODE, Int.MIN_VALUE)
                    .migrateMusicMode()

            sharedPreferences.edit {
                putInt(
                    getString(R.string.set_key_play_in_parent_with),
                    mode?.intCode ?: Int.MIN_VALUE,
                )
                remove(OLD_KEY_DETAIL_MUSIC_PLAYBACK_MODE)
                apply()
            }
        }
    }

    override fun onSettingChanged(key: String, listener: PlaybackSettings.Listener) {
        when (key) {
            getString(R.string.set_key_replay_gain),
            getString(R.string.set_key_pre_amp_with),
            getString(R.string.set_key_pre_amp_without) -> {
                L.d("Dispatching ReplayGain setting change")
                listener.onReplayGainSettingsChanged()
            }
            getString(R.string.set_key_loudness_enabled) -> {
                L.d("Dispatching loudness setting change")
                listener.onLoudnessSettingsChanged()
                // ReplayGain must release or take over the stream immediately.
                listener.onReplayGainSettingsChanged()
            }
            getString(R.string.set_key_bar_action) -> {
                L.d("Dispatching bar action change")
                listener.onBarActionChanged()
            }
            getString(R.string.set_key_repeat_pause) -> {
                L.d("Dispatching pause on repeat change")
                listener.onPauseOnRepeatChanged()
            }
            getString(R.string.set_key_eq_enabled),
            getString(R.string.set_key_eq_preamp),
            getString(R.string.set_key_eq_bass),
            getString(R.string.set_key_eq_treble),
            getString(R.string.set_key_eq_band_0),
            getString(R.string.set_key_eq_band_1),
            getString(R.string.set_key_eq_band_2),
            getString(R.string.set_key_eq_band_3),
            getString(R.string.set_key_eq_band_4),
            getString(R.string.set_key_eq_band_5),
            getString(R.string.set_key_eq_band_6),
            getString(R.string.set_key_eq_band_7) -> {
                L.d("Dispatching equalizer setting change")
                listener.onEqualizerSettingsChanged()
            }
            getString(R.string.set_key_tempo), getString(R.string.set_key_pitch) -> {
                L.d("Dispatching playback rate change")
                listener.onPlaybackRateChanged()
            }
        }
    }

    private companion object {
        const val OLD_KEY_LIB_MUSIC_PLAYBACK_MODE = "klyd_library_playback_mode"
        const val OLD_KEY_DETAIL_MUSIC_PLAYBACK_MODE = "klyd_detail_playback_mode"
        val bandKeys =
            intArrayOf(
                R.string.set_key_eq_band_0,
                R.string.set_key_eq_band_1,
                R.string.set_key_eq_band_2,
                R.string.set_key_eq_band_3,
                R.string.set_key_eq_band_4,
                R.string.set_key_eq_band_5,
                R.string.set_key_eq_band_6,
                R.string.set_key_eq_band_7,
            )
    }
}
