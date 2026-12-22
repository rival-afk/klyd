/*
 * Copyright (c) 2022 Klyd Project
 * PlaybackBarFragment.kt is part of Klyd.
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

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import androidx.fragment.app.activityViewModels
import dagger.hilt.android.AndroidEntryPoint
import org.rivalafk.klyd.R
import org.rivalafk.klyd.databinding.FragmentPlaybackBarBinding
import org.rivalafk.klyd.detail.DetailViewModel
import org.rivalafk.klyd.image.CoverPalette
import org.rivalafk.klyd.music.resolve
import org.rivalafk.klyd.music.resolveNames
import org.rivalafk.klyd.playback.state.RepeatMode
import org.rivalafk.klyd.ui.TrackTextAnimator
import org.rivalafk.klyd.ui.ViewBindingFragment
import org.rivalafk.klyd.util.collectImmediately
import org.rivalafk.musikr.Music
import org.rivalafk.musikr.Song
import timber.log.Timber as L

/**
 * A [ViewBindingFragment] that shows the current playback state in a compact manner.
 *
 * @author rival-afk (rival-afk)
 */
@AndroidEntryPoint
class PlaybackBarFragment : ViewBindingFragment<FragmentPlaybackBarBinding>() {
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    private var trackTextAnimator: TrackTextAnimator? = null
    private var displayedSongUid: Music.UID? = null

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentPlaybackBarBinding.inflate(inflater)

    override fun onBindingCreated(
        binding: FragmentPlaybackBarBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)
        trackTextAnimator = TrackTextAnimator(binding.root)

        // --- UI SETUP ---
        binding.root.apply {
            setOnClickListener { playbackModel.openPlayback() }
            setOnLongClickListener {
                playbackModel.song.value?.let(detailModel::showAlbum)
                true
            }
        }

        // Set up marquee on song information
        binding.playbackSong.isSelected = true
        binding.playbackInfo.isSelected = true

        // Set up actions
        binding.playbackPlayPause.setOnClickListener { playbackModel.togglePlaying() }

        // -- VIEWMODEL SETUP ---
        collectImmediately(playbackModel.song, ::updateSong)
        collectImmediately(playbackModel.coverSeed, ::updatePalette)
        collectImmediately(playbackModel.isPlaying, ::updatePlaying)
        collectImmediately(playbackModel.positionDs, ::updatePosition)
        collectImmediately(
            playbackModel.currentBarAction,
            playbackModel.repeatMode,
            playbackModel.isShuffled,
            ::updateBarAction,
        )
    }

    override fun onDestroyBinding(binding: FragmentPlaybackBarBinding) {
        super.onDestroyBinding(binding)
        binding.playbackSecondaryAction.clearPendingIcon()
        // Marquee elements leak if they are not disabled when the views are destroyed.
        trackTextAnimator?.cancel(binding.playbackSong, binding.playbackInfo)
        trackTextAnimator = null
        displayedSongUid = null
        binding.playbackSong.isSelected = false
        binding.playbackInfo.isSelected = false
    }

    private fun updateSong(song: Song?) {
        if (song == null) {
            // Nothing to do.
            return
        }

        val context = requireContext()
        val binding = requireBinding()
        val animate = displayedSongUid != null && displayedSongUid != song.uid
        displayedSongUid = song.uid
        binding.playbackCover.bind(song)
        val title = song.name.resolve(context)
        val info = song.artists.resolveNames(context)
        val animator = trackTextAnimator
        if (animator != null) {
            animator.set(binding.playbackSong, title, animate, staggerMs = 0L, offsetDp = 4f)
            animator.set(binding.playbackInfo, info, animate, staggerMs = 35L, offsetDp = 5f)
        } else {
            binding.playbackSong.text = title
            binding.playbackInfo.text = info
        }
        binding.playbackProgressBar.max = song.durationMs.msToDs().toInt()
    }


    private fun updatePalette(seed: CoverPalette.CoverSeed?) {
        val binding = binding ?: return
        val palette = CoverPalette.playerPalette(seed, requireContext())
        binding.playbackSong.setTextColor(palette.text)
        binding.playbackInfo.setTextColor(palette.soft)
        binding.playbackPlayPause.apply {
            setBackgroundTintList(ColorStateList.valueOf(palette.main))
            setIconTint(ColorStateList.valueOf(palette.onMain))
        }
        binding.playbackSecondaryAction.apply {
            setBackgroundTintList(ColorStateList.valueOf(palette.side))
            setIconTint(
                ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(palette.main, palette.text),
                )
            )
            setStrokeColor(ColorStateList.valueOf(palette.line))
        }
        binding.playbackProgressBar.apply {
            setIndicatorColor(palette.main)
            setTrackColor(palette.line)
        }
    }

    private fun updatePlaying(isPlaying: Boolean) {
        requireBinding().playbackPlayPause.apply {
            isChecked = isPlaying
            setIconResourceAnimated(
                if (isPlaying) R.drawable.ic_pause_24 else R.drawable.ic_play_24
            )
        }
    }

    private fun updatePosition(positionDs: Long) {
        requireBinding().playbackProgressBar.progress = positionDs.toInt()
    }

    private fun updateBarAction(
        actionMode: ActionMode,
        repeatMode: RepeatMode,
        isShuffled: Boolean,
    ) {
        val binding = requireBinding()
        when (actionMode) {
            ActionMode.NEXT -> {
                L.d("Using skip next action")
                binding.playbackSecondaryAction.apply {
                    if (tag != actionMode) {
                        setIconResource(R.drawable.ic_skip_next_24)
                        contentDescription = getString(R.string.desc_skip_next)
                        setOnClickListener { playbackModel.next() }
                        isChecked = false
                        tag = actionMode
                    }
                }
            }
            ActionMode.REPEAT -> {
                L.d("Using repeat mode action")
                binding.playbackSecondaryAction.apply {
                    if (tag != actionMode) {
                        contentDescription = getString(R.string.desc_change_repeat)
                        setOnClickListener { playbackModel.toggleRepeatMode() }
                        tag = actionMode
                    }
                    setIconResource(repeatMode.icon)
                    isChecked = repeatMode != RepeatMode.NONE
                }
            }
            ActionMode.SHUFFLE -> {
                L.d("Using shuffle action")
                binding.playbackSecondaryAction.apply {
                    if (tag != actionMode) {
                        contentDescription = getString(R.string.desc_shuffle)
                        setOnClickListener { playbackModel.toggleShuffled() }
                        tag = actionMode
                    }
                    isChecked = isShuffled
                    setIconResourceAnimated(
                        if (isShuffled) {
                            R.drawable.ic_shuffle_on_24
                        } else {
                            R.drawable.ic_shuffle_off_slash_24
                        }
                    )
                }
            }
        }
    }
}
