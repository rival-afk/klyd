/*
 * Copyright (c) 2026 Klyd Project
 * EqualizerFragment.kt is part of Klyd.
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

package org.rivalafk.klyd.equalizer

import android.annotation.SuppressLint
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.findNavController
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject
import kotlin.math.roundToInt
import org.rivalafk.klyd.R
import org.rivalafk.klyd.databinding.FragmentEqualizerBinding
import org.rivalafk.klyd.music.resolve
import org.rivalafk.klyd.music.resolveNames
import org.rivalafk.klyd.playback.PlaybackSettings
import org.rivalafk.klyd.playback.PlaybackViewModel
import org.rivalafk.klyd.ui.ViewBindingFragment
import org.rivalafk.musikr.Song

/** The equalizer tab: preamp, tone, eight vertical bands, tempo and pitch. */
@AndroidEntryPoint
class EqualizerFragment : ViewBindingFragment<FragmentEqualizerBinding>() {
    @Inject lateinit var playbackSettings: PlaybackSettings
    private val playbackModel: PlaybackViewModel by activityViewModels()

    private var nowPlayingJob: Job? = null
    private val bandSeeks = arrayOfNulls<VerticalSeekBar>(BAND_COUNT)
    private val bandValues = arrayOfNulls<TextView>(BAND_COUNT)

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentEqualizerBinding.inflate(inflater)

    @SuppressLint("ClickableViewAccessibility")
    override fun onBindingCreated(binding: FragmentEqualizerBinding, savedInstanceState: Bundle?) {
        binding.equalizerToolbar.setNavigationOnClickListener {
            requireActivity().findNavController(R.id.nav_host).navigateUp()
        }
        binding.equalizerSwitch.isChecked = playbackSettings.equalizerEnabled
        binding.equalizerSwitch.setOnCheckedChangeListener { _, checked ->
            playbackSettings.equalizerEnabled = checked
        }

        bindGain(
            binding.eqPreampSlider,
            binding.eqPreampTicker,
            playbackSettings.equalizerPreAmp,
            getString(R.string.set_eq_preamp),
        ) { playbackSettings.equalizerPreAmp = it }

        bindGain(
            binding.eqBassSlider,
            binding.eqBassTicker,
            playbackSettings.equalizerBass,
            getString(R.string.set_eq_bass),
        ) { playbackSettings.equalizerBass = it }

        bindGain(
            binding.eqTrebleSlider,
            binding.eqTrebleTicker,
            playbackSettings.equalizerTreble,
            getString(R.string.set_eq_treble),
        ) { playbackSettings.equalizerTreble = it }

        binding.eqPreampReset.setOnClickListener {
            binding.eqPreampSlider.value = 0f
            playbackSettings.equalizerPreAmp = 0f
        }
        binding.eqToneReset.setOnClickListener {
            binding.eqBassSlider.value = 0f
            binding.eqTrebleSlider.value = 0f
            playbackSettings.equalizerBass = 0f
            playbackSettings.equalizerTreble = 0f
        }
        binding.eqTempoReset.setOnClickListener {
            binding.eqTempoSlider.value = 100f
            binding.eqPitchSlider.value = 0f
            playbackSettings.tempoPercent = 100
            playbackSettings.pitchSemitones = 0f
        }

        val gains = playbackSettings.equalizerBands
        for (index in 0 until BAND_COUNT) {
            val seek =
                requireView()
                    .findViewById<VerticalSeekBar>(
                        resources.getIdentifier(
                            "eq_band_${index}_seek",
                            "id",
                            requireContext().packageName,
                        )
                    )
            val value =
                requireView()
                    .findViewById<TextView>(
                        resources.getIdentifier(
                            "eq_band_${index}_value",
                            "id",
                            requireContext().packageName,
                        )
                    )
            bandSeeks[index] = seek
            bandValues[index] = value

            seek.max = BAND_MAX_PROGRESS
            seek.progress = gainToProgress(gains[index])
            value.text = formatGain(gains[index])
            seek.setOnSeekBarChangeListener(
                object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                        val gain = progressToGain(progress)
                        value.text = formatGain(gain)
                        if (fromUser) {
                            val bands = playbackSettings.equalizerBands
                            bands[index] = gain
                            playbackSettings.equalizerBands = bands
                        }
                    }

                    override fun onStartTrackingTouch(seekBar: SeekBar) = Unit

                    override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
                }
            )
            value.setOnClickListener {
                showValueDialog(
                    title = getString(BAND_LABELS[index]),
                    current = progressToGain(seek.progress),
                    min = -12f,
                    max = 12f,
                    unit = getString(R.string.lbl_db),
                ) { newValue ->
                    seek.progress = gainToProgress(newValue)
                    val bands = playbackSettings.equalizerBands
                    bands[index] = newValue
                    playbackSettings.equalizerBands = bands
                }
            }
        }

        binding.eqBandsReset.setOnClickListener {
            for (index in 0 until BAND_COUNT) {
                bandSeeks[index]?.progress = gainToProgress(0f)
            }
            playbackSettings.equalizerBands = FloatArray(BAND_COUNT)
        }

        bindTempo(binding.eqTempoSlider, binding.eqTempoTicker)
        bindPitch(binding.eqPitchSlider, binding.eqPitchTicker)

        binding.eqResetButton.setOnClickListener {
            playbackSettings.equalizerEnabled = false
            binding.equalizerSwitch.isChecked = false
            binding.eqPreampSlider.value = 0f
            binding.eqBassSlider.value = 0f
            binding.eqTrebleSlider.value = 0f
            playbackSettings.equalizerPreAmp = 0f
            playbackSettings.equalizerBass = 0f
            playbackSettings.equalizerTreble = 0f
            for (index in 0 until BAND_COUNT) {
                bandSeeks[index]?.progress = gainToProgress(0f)
            }
            playbackSettings.equalizerBands = FloatArray(BAND_COUNT)
            binding.eqTempoSlider.value = 100f
            binding.eqPitchSlider.value = 0f
            playbackSettings.tempoPercent = 100
            playbackSettings.pitchSemitones = 0f
        }

        // Mirror the mini-player so the EQ screen always shows what is currently playing.
        nowPlayingJob =
            viewLifecycleOwner.lifecycleScope.launch {
                launch {
                    playbackModel.song.collectLatest { song -> updateNowPlaying(binding, song) }
                }
                launch {
                    playbackModel.positionDs.collectLatest { positionDs ->
                        binding.eqNpProgress.progress = (positionDs / 100).toInt()
                    }
                }
            }
    }

    override fun onDestroyBinding(binding: FragmentEqualizerBinding) {
        nowPlayingJob?.cancel()
        nowPlayingJob = null
        super.onDestroyBinding(binding)
    }

    private fun updateNowPlaying(
        binding: FragmentEqualizerBinding,
        song: Song?,
    ) {
        if (song == null) {
            binding.eqNpTitle.text = getString(R.string.def_track)
            binding.eqNpInfo.text = ""
            binding.eqNpProgress.progress = 0
            return
        }
        binding.eqNpCover.bind(song)
        binding.eqNpTitle.text = song.name.resolve(requireContext())
        binding.eqNpInfo.text = song.artists.resolveNames(requireContext())
        binding.eqNpProgress.max = (song.durationMs / 100).toInt().coerceAtLeast(1)
    }

    private fun bindGain(
        slider: Slider,
        ticker: TextView,
        value: Float,
        title: String,
        onChange: (Float) -> Unit,
    ) {
        slider.value = value.coerceIn(slider.valueFrom, slider.valueTo)
        ticker.text = formatGain(slider.value)
        slider.addOnChangeListener { _, newValue, fromUser ->
            ticker.text = formatGain(newValue)
            if (fromUser) {
                onChange(newValue)
            }
        }
        ticker.setOnClickListener {
            showValueDialog(
                title,
                slider.value,
                slider.valueFrom,
                slider.valueTo,
                getString(R.string.lbl_db),
            ) { newValue ->
                slider.value = newValue.coerceIn(slider.valueFrom, slider.valueTo)
                onChange(newValue)
            }
        }
    }

    private fun bindTempo(slider: Slider, ticker: TextView) {
        val value = playbackSettings.tempoPercent.toFloat()
        slider.value = value.coerceIn(slider.valueFrom, slider.valueTo)
        ticker.text = getString(R.string.fmt_eq_tempo, value.toInt())
        slider.addOnChangeListener { _, newValue, fromUser ->
            ticker.text = getString(R.string.fmt_eq_tempo, newValue.toInt())
            if (fromUser) {
                playbackSettings.tempoPercent = newValue.toInt()
            }
        }
        ticker.setOnClickListener {
            showValueDialog(
                getString(R.string.set_eq_tempo),
                slider.value,
                slider.valueFrom,
                slider.valueTo,
                "%",
                decimals = 0,
            ) { newValue ->
                slider.value = newValue.coerceIn(slider.valueFrom, slider.valueTo)
                playbackSettings.tempoPercent = newValue.roundToInt()
            }
        }
    }

    private fun bindPitch(slider: Slider, ticker: TextView) {
        val value = playbackSettings.pitchSemitones
        slider.value = value.coerceIn(slider.valueFrom, slider.valueTo)
        ticker.text = formatPitch(value)
        slider.addOnChangeListener { _, newValue, fromUser ->
            ticker.text = formatPitch(newValue)
            if (fromUser) {
                playbackSettings.pitchSemitones = newValue
            }
        }
        ticker.setOnClickListener {
            showValueDialog(
                getString(R.string.set_eq_pitch),
                slider.value,
                slider.valueFrom,
                slider.valueTo,
                getString(R.string.lbl_semitones),
                decimals = 1,
            ) { newValue ->
                slider.value = newValue.coerceIn(slider.valueFrom, slider.valueTo)
                playbackSettings.pitchSemitones = newValue
            }
        }
    }

    private fun showValueDialog(
        title: String,
        current: Float,
        min: Float,
        max: Float,
        unit: String,
        decimals: Int = 1,
        onSet: (Float) -> Unit,
    ) {
        val view = layoutInflater.inflate(R.layout.dialog_eq_value, null)
        val input = view.findViewById<EditText>(R.id.eq_value_input)
        view.findViewById<TextView>(R.id.eq_value_unit).text = unit
        input.setText(String.format(Locale.getDefault(), "%.${decimals}f", current))
        input.setSelection(input.text.length)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.set_eq_enter_value)
            .setMessage(getString(R.string.set_eq_enter_value_desc, title))
            .setView(view)
            .setPositiveButton(R.string.lbl_ok) { _, _ ->
                val parsed =
                    input.text
                        .toString()
                        .replace(',', '.')
                        .toFloatOrNull()
                        ?.coerceIn(min, max)
                if (parsed != null) {
                    onSet(parsed)
                }
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    private fun formatGain(value: Float) =
        String.format(Locale.getDefault(), "%+.1f", value)


    private fun formatPitch(value: Float): String =
        if (kotlin.math.abs(value) < 0.05f) {
            getString(R.string.fmt_eq_pitch_neutral)
        } else {
            getString(R.string.fmt_eq_pitch, value)
        }

    private fun gainToProgress(gain: Float) =
        (((gain.coerceIn(-12f, 12f) + 12f) / 24f) * BAND_MAX_PROGRESS).roundToInt()

    private fun progressToGain(progress: Int) =
        (progress.toFloat() / BAND_MAX_PROGRESS * 24f) - 12f

    private companion object {
        const val BAND_COUNT = 8
        const val BAND_MAX_PROGRESS = 240
        val BAND_LABELS =
            intArrayOf(
                R.string.set_eq_band_60,
                R.string.set_eq_band_150,
                R.string.set_eq_band_400,
                R.string.set_eq_band_1k,
                R.string.set_eq_band_2k,
                R.string.set_eq_band_4k,
                R.string.set_eq_band_8k,
                R.string.set_eq_band_16k,
            )
    }
}
