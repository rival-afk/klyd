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

import android.os.Bundle
import android.view.LayoutInflater
import android.widget.TextView
import com.google.android.material.slider.Slider
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.rivalafk.klyd.R
import org.rivalafk.klyd.databinding.FragmentEqualizerBinding
import org.rivalafk.klyd.playback.PlaybackSettings
import org.rivalafk.klyd.playback.replaygain.formatDb
import org.rivalafk.klyd.ui.ViewBindingFragment

/** The equalizer tab: preamp, bass, treble, eight bands, tempo and pitch. */
@AndroidEntryPoint
class EqualizerFragment : ViewBindingFragment<FragmentEqualizerBinding>() {
    @Inject lateinit var playbackSettings: PlaybackSettings

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentEqualizerBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentEqualizerBinding, savedInstanceState: Bundle?) {
        binding.equalizerSwitch.isChecked = playbackSettings.equalizerEnabled
        binding.equalizerSwitch.setOnCheckedChangeListener { _, checked ->
            playbackSettings.equalizerEnabled = checked
        }

        bindDb(binding.eqPreampSlider, binding.eqPreampTicker, playbackSettings.equalizerPreAmp) {
            playbackSettings.equalizerPreAmp = it
        }
        bindDb(binding.eqBassSlider, binding.eqBassTicker, playbackSettings.equalizerBass) {
            playbackSettings.equalizerBass = it
        }
        bindDb(binding.eqTrebleSlider, binding.eqTrebleTicker, playbackSettings.equalizerTreble) {
            playbackSettings.equalizerTreble = it
        }

        val bands = playbackSettings.equalizerBands
        for (index in 0 until 8) {
            val slider =
                requireView().findViewById<Slider>(
                    resources.getIdentifier("eq_band_${index}_slider", "id", requireContext().packageName)
                )
            val ticker =
                requireView().findViewById<TextView>(
                    resources.getIdentifier("eq_band_${index}_ticker", "id", requireContext().packageName)
                )
            bindDb(slider, ticker, bands[index]) {
                val current = playbackSettings.equalizerBands
                current[index] = it
                playbackSettings.equalizerBands = current
            }
        }

        bindTempo(binding.eqTempoSlider, binding.eqTempoTicker)
        bindPitch(binding.eqPitchSlider, binding.eqPitchTicker)

        binding.eqResetButton.setOnClickListener {
            playbackSettings.equalizerEnabled = false
            binding.equalizerSwitch.isChecked = false
            listOf(binding.eqPreampSlider, binding.eqBassSlider, binding.eqTrebleSlider).forEach {
                it.value = 0f
            }
            for (index in 0 until 8) {
                requireView()
                    .findViewById<Slider>(
                        resources.getIdentifier(
                            "eq_band_${index}_slider",
                            "id",
                            requireContext().packageName,
                        ),
                    )
                    .value = 0f
            }
            playbackSettings.equalizerPreAmp = 0f
            playbackSettings.equalizerBass = 0f
            playbackSettings.equalizerTreble = 0f
            playbackSettings.equalizerBands = FloatArray(8)
            binding.eqTempoSlider.value = 100f
            binding.eqPitchSlider.value = 0f
            playbackSettings.tempoPercent = 100
            playbackSettings.pitchSemitones = 0f
        }
    }

    private fun bindDb(slider: Slider, ticker: TextView, value: Float, onChange: (Float) -> Unit) {
        slider.value = value.coerceIn(slider.valueFrom, slider.valueTo)
        ticker.text = value.formatDb(requireContext())
        slider.addOnChangeListener { _, newValue, fromUser ->
            ticker.text = newValue.formatDb(requireContext())
            if (fromUser) {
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
    }

    private fun bindPitch(slider: Slider, ticker: TextView) {
        val value = playbackSettings.pitchSemitones
        slider.value = value.coerceIn(slider.valueFrom, slider.valueTo)
        ticker.text = getString(R.string.fmt_eq_pitch, value.toInt())
        slider.addOnChangeListener { _, newValue, fromUser ->
            ticker.text =
                if (newValue.toInt() == 0) {
                    getString(R.string.fmt_eq_pitch_neutral)
                } else {
                    getString(R.string.fmt_eq_pitch, newValue.toInt())
                }
            if (fromUser) {
                playbackSettings.pitchSemitones = newValue
            }
        }
    }
}
