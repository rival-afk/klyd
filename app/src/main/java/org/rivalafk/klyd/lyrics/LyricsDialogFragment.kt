/*
 * Copyright (c) 2026 Klyd Project
 * LyricsDialogFragment.kt is part of Klyd.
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

package org.rivalafk.klyd.lyrics

import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.rivalafk.klyd.R
import org.rivalafk.klyd.databinding.FragmentLyricsBinding
import org.rivalafk.klyd.music.resolve
import org.rivalafk.klyd.music.resolveNames
import org.rivalafk.klyd.playback.PlaybackViewModel
import org.rivalafk.klyd.util.collectImmediately
import org.rivalafk.klyd.util.showToast
import org.rivalafk.klyd.util.systemBarInsetsCompat
import org.rivalafk.musikr.Song

/**
 * Full-screen, synchronized lyrics view. The active line stays near the vertical center, follows
 * playback, and fades in/out instead of jumping. Tapping a line seeks to it.
 */
@AndroidEntryPoint
class LyricsDialogFragment : DialogFragment() {
    private var _binding: FragmentLyricsBinding? = null
    private val binding get() = requireNotNull(_binding)

    private val playbackModel: PlaybackViewModel by activityViewModels()
    private val lyricsAdapter = LyricsAdapter()

    private var currentSong: Song? = null
    private var currentLyrics: LyricsResult? = null
    private var currentLineIndex = -1
    private var lastPositionDs = 0L
    private var fetchJob: Job? = null
    private var listHeight = 0
    private var userScrollUntil = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, R.style.Theme_Klyd_LyricsDialog)
        isCancelable = true
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        super.onCreateDialog(savedInstanceState).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setDimAmount(0f)
                addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            }
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View =
        FragmentLyricsBinding.inflate(inflater, container, false).also { _binding = it }.root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val binding = requireNotNull(_binding)

        binding.lyricsRoot.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.systemBarInsetsCompat
            v.updatePadding(top = bars.top, bottom = bars.bottom)
            insets
        }

        binding.lyricsToolbar.setNavigationOnClickListener { dismiss() }
        binding.lyricsList.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = lyricsAdapter
            itemAnimator = null
            addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
                val height = bottom - top
                if (height > 0 && height != listHeight) {
                    listHeight = height
                    updateListPadding()
                }
            }
            addOnScrollListener(
                object : RecyclerView.OnScrollListener() {
                    override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                        if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                            // Let the reader browse without the auto-follow yanking the list back.
                            userScrollUntil = SystemClock.uptimeMillis() + USER_SCROLL_GRACE_MS
                        }
                    }
                }
            )
        }

        lyricsAdapter.onLineClick = { line ->
            val startMs = line.startMs
            if (startMs != null) {
                playbackModel.seekTo(startMs / 100)
                userScrollUntil = 0L
            }
        }

        binding.lyricsRetry.setOnClickListener { currentSong?.let { load(it, force = true) } }
        binding.lyricsRefresh.setOnClickListener { currentSong?.let { load(it, force = true) } }
        binding.lyricsCopy.setOnClickListener { copyLyrics() }
        binding.lyricsShare.setOnClickListener { shareLyrics() }

        showLoading()

        collectImmediately(playbackModel.song, ::onSongChanged)
        collectImmediately(playbackModel.positionDs, ::onPositionChanged)
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.setLayout(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
        )
    }

    override fun onDestroyView() {
        fetchJob?.cancel()
        binding.lyricsList.adapter = null
        _binding = null
        super.onDestroyView()
    }

    private fun onSongChanged(song: Song?) {
        if (song == null) {
            currentSong = null
            currentLyrics = null
            showEmpty()
            return
        }
        if (song.uid == currentSong?.uid) {
            return
        }
        binding.lyricsToolbar.subtitle = song.artists.resolveNames(requireContext())
        load(song, force = false)
    }

    private fun load(song: Song, force: Boolean) {
        fetchJob?.cancel()
        currentSong = song
        currentLyrics = null
        currentLineIndex = -1
        lyricsAdapter.submit(emptyList(), true)
        showLoading()

        val context = requireContext()
        val title = song.name.resolve(context)
        val artist = song.artists.resolveNames(context)
        if (force) {
            LyricsRepository.invalidate(title, artist, song.durationMs)
        }

        fetchJob =
            viewLifecycleOwner.lifecycleScope.launch {
                val result = LyricsRepository.fetch(title, artist, song.durationMs)
                if (currentSong?.uid != song.uid || _binding == null) {
                    return@launch
                }
                applyLyrics(result)
            }
    }

    private fun applyLyrics(result: LyricsResult?) {
        if (result == null || result.lines.isEmpty()) {
            currentLyrics = null
            showEmpty()
            return
        }

        currentLyrics = result
        currentLineIndex = -1
        lyricsAdapter.submit(result.lines, result.synced)

        binding.lyricsStatus.isVisible = false
        binding.lyricsBottom.isVisible = true
        binding.lyricsSource.isVisible = true
        val source =
            getString(R.string.lbl_lyrics_source, result.source) +
                if (result.synced) " · ${getString(R.string.lbl_lyrics_synced)}" else ""
        binding.lyricsSource.text = source

        binding.lyricsList.post {
            if (_binding == null) return@post
            updateListPadding()
            refreshCurrentLine(animate = false)
        }
    }

    private fun showLoading() {
        binding.lyricsStatus.isVisible = true
        binding.lyricsProgress.isVisible = true
        binding.lyricsEmpty.isVisible = false
        binding.lyricsRetry.isVisible = false
        binding.lyricsBottom.isVisible = false
    }

    private fun showEmpty() {
        binding.lyricsStatus.isVisible = true
        binding.lyricsProgress.isVisible = false
        binding.lyricsEmpty.isVisible = true
        binding.lyricsRetry.isVisible = true
        binding.lyricsBottom.isVisible = false
    }

    private fun onPositionChanged(positionDs: Long) {
        lastPositionDs = positionDs
        val lyrics = currentLyrics ?: return
        if (!lyrics.synced) return
        val index = lineIndexAt(lyrics.lines, positionDs * 100)
        if (index == currentLineIndex) return
        currentLineIndex = index
        lyricsAdapter.setCurrentIndex(index)
        if (index >= 0 && SystemClock.uptimeMillis() >= userScrollUntil) {
            centerLine(index, animate = true)
        }
    }

    private fun refreshCurrentLine(animate: Boolean) {
        val lyrics = currentLyrics ?: return
        if (!lyrics.synced) return
        val index = lineIndexAt(lyrics.lines, lastPositionDs * 100)
        currentLineIndex = index
        lyricsAdapter.setCurrentIndex(index)
        if (index >= 0) {
            centerLine(index, animate)
        }
    }

    private fun centerLine(index: Int, animate: Boolean) {
        val list = _binding?.lyricsList ?: return
        if (!list.isLaidOut) return
        if (animate) {
            list.smoothScrollToPosition(index)
        } else {
            (list.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(index, 0)
        }
    }

    private fun updateListPadding() {
        val list = _binding?.lyricsList ?: return
        if (listHeight <= 0) return
        val offset = (CENTER_OFFSET_DP * resources.displayMetrics.density).toInt()
        val padding = (listHeight / 2 - offset).coerceAtLeast(0)
        if (list.paddingTop == padding && list.paddingBottom == padding) {
            return
        }
        list.setPadding(0, padding, 0, padding)
        refreshCurrentLine(animate = false)
    }

    private fun lineIndexAt(lines: List<LyricLine>, positionMs: Long): Int {
        var result = -1
        for (index in lines.indices) {
            val start = lines[index].startMs ?: continue
            if (start <= positionMs) {
                result = index
            } else {
                break
            }
        }
        return result
    }

    private fun copyLyrics() {
        val text = currentLyrics?.plainText ?: return
        val clipboard =
            requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.lbl_lyrics), text))
        requireContext().showToast(R.string.lng_lyrics_copied)
    }

    private fun shareLyrics() {
        val lyrics = currentLyrics ?: return
        val song = currentSong ?: return
        val context = requireContext()
        val title = song.name.resolve(context)
        val artist = song.artists.resolveNames(context)
        val intent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, title)
                putExtra(Intent.EXTRA_TEXT, "$title — $artist\n\n${lyrics.plainText}")
            }
        runCatching {
            startActivity(Intent.createChooser(intent, getString(R.string.lbl_lyrics_share)))
        }
    }

    private companion object {
        private const val CENTER_OFFSET_DP = 34
        private const val USER_SCROLL_GRACE_MS = 5_000L
    }
}
