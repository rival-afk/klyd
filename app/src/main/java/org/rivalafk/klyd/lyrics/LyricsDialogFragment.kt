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
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.PathInterpolator
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.RecyclerView
import dagger.hilt.android.AndroidEntryPoint
import kotlin.math.abs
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
    private var audioManager: AudioManager? = null
    private var outputLatencyMs = 0L
    private val audioDeviceCallback =
        object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                updateOutputLatency()
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                updateOutputLatency()
            }
        }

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

        audioManager =
            requireContext().getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        audioManager?.registerAudioDeviceCallback(
            audioDeviceCallback,
            Handler(Looper.getMainLooper()),
        )
        updateOutputLatency()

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
        audioManager?.unregisterAudioDeviceCallback(audioDeviceCallback)
        audioManager = null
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
        val index = lineIndexAt(lyrics.lines, audiblePositionMs(positionDs))
        if (index == currentLineIndex) return
        currentLineIndex = index
        lyricsAdapter.setCurrentIndex(index)
        if (index >= 0 && SystemClock.uptimeMillis() >= userScrollUntil) {
            centerLine(index, animate = true)
        }
    }

    /**
     * Bluetooth and wired audio paths add output latency before sound reaches the listener.
     * Delaying the lyric clock by that amount keeps the highlighted line aligned with what is
     * actually heard through the headset.
     */
    private fun audiblePositionMs(positionDs: Long): Long =
        (positionDs * 100L - outputLatencyMs).coerceAtLeast(0L)

    private fun updateOutputLatency() {
        val manager = audioManager
        if (manager == null) {
            applyOutputLatency(0L)
            return
        }
        val devices =
            try {
                manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            } catch (_: Throwable) {
                return
            }
        var bluetooth = false
        var wired = false
        for (device in devices) {
            when (device.type) {
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_BLE_BROADCAST,
                AudioDeviceInfo.TYPE_HEARING_AID -> bluetooth = true
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_USB_DEVICE -> wired = true
            }
        }
        applyOutputLatency(
            when {
                bluetooth -> BLUETOOTH_LATENCY_MS
                wired -> WIRED_LATENCY_MS
                else -> 0L
            }
        )
    }

    private fun applyOutputLatency(latencyMs: Long) {
        if (latencyMs == outputLatencyMs) return
        outputLatencyMs = latencyMs
        onPositionChanged(lastPositionDs)
    }

    private fun refreshCurrentLine(animate: Boolean) {
        val lyrics = currentLyrics ?: return
        if (!lyrics.synced) return
        val index = lineIndexAt(lyrics.lines, audiblePositionMs(lastPositionDs))
        currentLineIndex = index
        lyricsAdapter.setCurrentIndex(index)
        if (index >= 0) {
            centerLine(index, animate)
        }
    }

    private fun centerLine(index: Int, animate: Boolean) {
        val list = _binding?.lyricsList ?: return
        if (!list.isLaidOut) return
        val layoutManager = list.layoutManager as? LinearLayoutManager ?: return
        if (animate) {
            val scroller = LyricsCenterSmoothScroller(list)
            scroller.targetPosition = index
            layoutManager.startSmoothScroll(scroller)
        } else {
            layoutManager.scrollToPositionWithOffset(index, 0)
        }
    }

    /**
     * Longer, decelerating scroll than the framework's quick snap, aligning the active line to
     * the same top padding used by [updateListPadding].
     */
    private inner class LyricsCenterSmoothScroller(
        private val recyclerView: RecyclerView,
    ) : LinearSmoothScroller(recyclerView.context) {
        override fun getVerticalSnapPreference(): Int = SNAP_TO_START

        override fun calculateSpeedPerPixel(displayMetrics: DisplayMetrics): Float =
            SCROLL_MS_PER_INCH / displayMetrics.densityDpi

        override fun onTargetFound(
            targetView: View,
            state: RecyclerView.State,
            action: RecyclerView.SmoothScroller.Action,
        ) {
            val dy = targetView.top - recyclerView.paddingTop
            if (dy == 0) {
                action.update(0, 0, 1, SCROLL_INTERPOLATOR)
                return
            }
            val distance = abs(dy)
            val duration =
                (SCROLL_BASE_MS + distance * SCROLL_MS_PER_PX)
                    .toInt()
                    .coerceIn(SCROLL_MIN_MS, SCROLL_MAX_MS)
            action.update(0, dy, duration, SCROLL_INTERPOLATOR)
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
        private const val BLUETOOTH_LATENCY_MS = 200L
        private const val WIRED_LATENCY_MS = 35L
        private const val SCROLL_BASE_MS = 160f
        private const val SCROLL_MS_PER_PX = 0.42f
        private const val SCROLL_MS_PER_INCH = 180f
        private const val SCROLL_MIN_MS = 220
        private const val SCROLL_MAX_MS = 560
        private val SCROLL_INTERPOLATOR = PathInterpolator(0.2f, 0f, 0f, 1f)
    }
}
