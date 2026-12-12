/*
 * Copyright (c) 2021 Klyd Project
 * PlaybackPanelFragment.kt is part of Klyd.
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

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.annotation.DrawableRes
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.view.updatePadding
import androidx.dynamicanimation.animation.SpringForce
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.navigation.findNavController
import com.google.android.material.button.MaterialButton
import dagger.hilt.android.AndroidEntryPoint
import kotlin.math.abs
import org.rivalafk.klyd.R
import org.rivalafk.klyd.databinding.FragmentPlaybackPanelBinding
import org.rivalafk.klyd.detail.DetailViewModel
import org.rivalafk.klyd.list.ListViewModel
import org.rivalafk.klyd.music.ReactionSource
import org.rivalafk.klyd.music.ReactionState
import org.rivalafk.klyd.music.resolve
import org.rivalafk.klyd.music.resolveNames
import org.rivalafk.klyd.playback.queue.QueueViewModel
import org.rivalafk.klyd.playback.state.RepeatMode
import org.rivalafk.klyd.playback.ui.StyledSeekBar
import org.rivalafk.klyd.playback.ui.stepper.Direction
import org.rivalafk.klyd.playback.ui.stepper.StepperOverlay
import org.rivalafk.klyd.playback.ui.swiper.CarouselTransformer
import org.rivalafk.klyd.playback.ui.swiper.CoverPagerAdapter
import org.rivalafk.klyd.playback.ui.swiper.UserAwarePagerCallback
import org.rivalafk.klyd.ui.ViewBindingFragment
import org.rivalafk.klyd.util.collectImmediately
import org.rivalafk.klyd.util.dampen
import org.rivalafk.klyd.util.recycler
import org.rivalafk.klyd.util.showToast
import org.rivalafk.klyd.util.smoothScrollByPageTo
import org.rivalafk.klyd.util.systemBarInsetsCompat
import org.rivalafk.musikr.MusicParent
import org.rivalafk.musikr.Playlist
import org.rivalafk.musikr.Song
import timber.log.Timber as L

/**
 * A [ViewBindingFragment] more information about the currently playing song, alongside all
 * available controls.
 *
 * @author rival-afk (rival-afk)
 *
 * TODO: Improve flickering situation on play button
 */
@AndroidEntryPoint
class PlaybackPanelFragment :
    ViewBindingFragment<FragmentPlaybackPanelBinding>(),
    Toolbar.OnMenuItemClickListener,
    StyledSeekBar.Listener,
    StepperOverlay.Listener {
    private val coverPagerAdapter =
        CoverPagerAdapter(this) { song -> likeFromCover(song) }
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    private val listModel: ListViewModel by activityViewModels()
    private val queueModel: QueueViewModel by viewModels()
    private var userAwarePagerCallback: UserAwarePagerCallback? = null
    private var repeatIconRes: Int? = null
    private var shuffleIconRes: Int? = null
    private var repeatState: Boolean? = null
    private var shuffleState: Boolean? = null
    private var playingState: Boolean? = null
    private var volumeReceiverRegistered = false
    private val audioManager by lazy {
        requireContext().getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }
    private val volumeReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.getIntExtra(AudioManager.EXTRA_VOLUME_STREAM_TYPE, -1) !=
                    AudioManager.STREAM_MUSIC
                ) {
                    return
                }
                binding?.playbackMute?.isChecked =
                    audioManager.isStreamMute(AudioManager.STREAM_MUSIC)
            }
        }

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentPlaybackPanelBinding.inflate(inflater)

    override fun onBindingCreated(
        binding: FragmentPlaybackPanelBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)

        // Remember the current state so the first update does not animate from nothing.
        repeatState = binding.playbackRepeat.isChecked
        shuffleState = binding.playbackShuffle.isChecked
        playingState = binding.playbackPlayPause.isChecked

        // --- UI SETUP ---
        binding.root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.systemBarInsetsCompat
            view.updatePadding(bottom = bars.bottom)
            insets
        }

        binding.playbackToolbar.apply {
            setNavigationOnClickListener { playbackModel.openMain() }
            setOnMenuItemClickListener(this@PlaybackPanelFragment)
        }

        binding.playbackPager?.apply {
            // intentional LTR override since thepager is a chronological element
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            adapter = coverPagerAdapter
            userAwarePagerCallback =
                UserAwarePagerCallback(this) {
                        // Posting the queue goto command prevents the seekbar pos from desyncing
                        // from the song's duration, which creates a visual flicker in the seekbar.
                        post { queueModel.goto(it) }
                    }
                    .also { it.attach() }
            setPageTransformer(CarouselTransformer())
            recycler().apply {
                // Make it possible to collapse the bottom sheet from the ViewPager's touch area.
                isNestedScrollingEnabled = false
                // Visual effect consistency
                // TODO: Custom overscroll?
                overScrollMode = View.OVER_SCROLL_NEVER
            }
            // Make it easier to collapse the bottom sheet
            dampen()
            offscreenPageLimit = 1
        }

        // Set up fast seek overlay
        binding.playbackSong.apply {
            isSelected = true
            setOnClickListener { navigateToCurrentSong() }
        }
        binding.playbackArtist.apply {
            isSelected = true
            setOnClickListener {
                if (playbackModel.parent.value is Playlist) {
                    navigateToCurrentPlaylist()
                } else {
                    navigateToCurrentArtist()
                }
            }
        }
        binding.playbackAlbum?.apply {
            isSelected = true
            setOnClickListener { navigateToCurrentPlaylist() }
        }

        binding.playbackSeekBar?.listener = this

        // Set up actions
        // TODO: Add better playback button accessibility
        binding.playbackRepeat.setOnClickListener { playbackModel.toggleRepeatMode() }
        binding.playbackSkipPrev.setOnClickListener { playbackModel.prev() }
        binding.playbackPlayPause.apply {
            @SuppressLint("RestrictedApi")
            setCornerSpringForce(
                SpringForce().apply {
                    stiffness = 700f
                    dampingRatio = 0.9f
                },
            )
            setOnClickListener { playbackModel.togglePlaying() }
        }
        binding.playbackSkipNext.setOnClickListener { playbackModel.next() }
        binding.playbackShuffle.setOnClickListener { playbackModel.toggleShuffled() }

        binding.playbackMute.apply {
            isChecked = audioManager.isStreamMute(AudioManager.STREAM_MUSIC)
            setOnClickListener {
                val mute = !audioManager.isStreamMute(AudioManager.STREAM_MUSIC)
                audioManager.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE,
                    0,
                )
                isChecked = mute
            }
        }
        binding.playbackLike.setOnClickListener {
            val song = playbackModel.song.value ?: return@setOnClickListener
            val liked =
                ReactionState.toggleLike(song, currentPlaylistName(), ReactionSource.PLAYBACK)
            if (liked) requireContext().showToast(R.string.lng_liked)
        }
        binding.playbackLyrics.setOnClickListener {
            requireActivity().findNavController(R.id.nav_host).navigate(R.id.open_lyrics)
        }

        // Dragging the sheet can turn into a long-press on these buttons, which shows a
        // system tooltip over the controls. Consume long presses instead.
        binding.playbackRepeat.setOnLongClickListener { true }
        binding.playbackShuffle.setOnLongClickListener { true }
        binding.playbackMute.setOnLongClickListener { true }
        binding.playbackLike.setOnLongClickListener { true }
        binding.playbackLyrics.setOnLongClickListener { true }
        binding.playbackMore?.setOnClickListener {
            playbackModel.song.value?.let {
                listModel.openMenu(R.menu.playback_song, it, PlaySong.ByItself)
            }
        }

        // --- VIEWMODEL SETUP --
        collectImmediately(playbackModel.song, ::updateSong)
        collectImmediately(playbackModel.parent, ::updateParent)
        collectImmediately(playbackModel.positionDs, ::updatePosition)
        collectImmediately(playbackModel.repeatMode, ::updateRepeat)
        collectImmediately(playbackModel.isPlaying, ::updatePlaying)
        collectImmediately(playbackModel.isShuffled, ::updateShuffled)
        collectImmediately(playbackModel.pagerQueue, ::updatePager)
        collectImmediately(ReactionState.state) { updateReactionIcons(playbackModel.song.value) }
    }

    // FIXME: Old code!! Maybe not necessary anymore?
    //    override fun onStart() {
    //        super.onStart()
    //        playbackModel.song.value?.let { requireBinding().playbackCover.bind(it) }
    //        requireBinding().root.viewTreeObserver.addOnGlobalLayoutListener(this)
    //    }

    //    override fun onStop() {
    //        super.onStop()
    //        requireBinding().root.viewTreeObserver.removeOnGlobalLayoutListener(this)
    //    }

    //    override fun onGlobalLayout() {
    //        if (binding == null || lastCoverWidth < 0) {
    //            return
    //        }
    // Hacky workaround for cover radius not being preserved in between sizing changes
    // (i.e split screen or landscape mode)
    // For some reason ConstraintLayout does several passes on 1:1 elements that causes their
    // size to radically change, so we wait until it stabilizes and then force an image
    // reload if needed. Optimistically this is a no-op from coil caching, but when the cover
    // did accidentally load the wrong image (with weird corner radius intended for bigger
    // covers) we can force it to reload.
    // If this breaks, it's fine since we also started a load as we normally did w/state
    // updates, so the cover will not break.
    //        val binding = requireBinding()
    //        val coverWidth = binding.playbackCover.width
    //        if (lastCoverWidth != coverWidth) {
    //            lastCoverWidth = coverWidth
    //        } else {
    //            playbackModel.song.value?.let { binding.playbackCover.bind(it) }
    //            lastCoverWidth = -1
    //        }
    //    }

    override fun onStart() {
        super.onStart()
        if (!volumeReceiverRegistered) {
            ContextCompat.registerReceiver(
                requireContext(),
                volumeReceiver,
                IntentFilter(AudioManager.VOLUME_CHANGED_ACTION),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            volumeReceiverRegistered = true
        }
    }

    override fun onStop() {
        if (volumeReceiverRegistered) {
            requireContext().unregisterReceiver(volumeReceiver)
            volumeReceiverRegistered = false
        }
        super.onStop()
    }

    override fun onDestroyBinding(binding: FragmentPlaybackPanelBinding) {
        binding.playbackRepeat.clearPendingIcon()
        binding.playbackSong.isSelected = false
        binding.playbackArtist.isSelected = false
        binding.playbackAlbum?.isSelected = false
        binding.playbackToolbar.setOnMenuItemClickListener(null)
        userAwarePagerCallback?.release()
        binding.playbackPager?.adapter = null
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_open_equalizer) {
            L.d("Opening Klyd equalizer")
            // The playback panel is a child of MainFragment, so use the outer nav host explicitly.
            requireActivity().findNavController(R.id.nav_host).navigate(R.id.open_equalizer)
            return true
        }

        val song = playbackModel.song.value ?: return false
        when (item.itemId) {
            R.id.action_like -> {
                val liked = ReactionState.toggleLike(song, currentPlaylistName(), ReactionSource.MENU)
                requireContext().showToast(if (liked) R.string.lng_liked else R.string.lng_like_removed)
                return true
            }
            R.id.action_dislike -> {
                val disliked =
                    ReactionState.toggleDislike(song, currentPlaylistName(), ReactionSource.MENU)
                requireContext().showToast(if (disliked) R.string.lng_disliked else R.string.lng_dislike_removed)
                if (disliked) playbackModel.next()
                return true
            }
        }

        return false
    }

    private fun likeFromCover(song: Song): Boolean {
        val liked = ReactionState.toggleLike(song, currentPlaylistName(), ReactionSource.DOUBLE_TAP)
        if (liked) requireContext().showToast(R.string.lng_liked)
        return liked
    }

    private fun currentPlaylistName(): String? =
        (playbackModel.parent.value as? Playlist)?.name?.resolve(requireContext())

    override fun onSeekConfirmed(positionDs: Long) {
        playbackModel.seekTo(positionDs)
    }

    private fun updateSong(song: Song?) {
        if (song == null) {
            // Nothing to do.
            return
        }

        val binding = requireBinding()
        val context = requireContext()
        L.d("Updating song display: $song")
        binding.playbackSong.text = song.name.resolve(context)
        binding.playbackArtist.text = song.artists.resolveNames(context)
        val playlist = playbackModel.parent.value as? Playlist
        binding.playbackAlbum?.text = playlist?.name?.resolve(context).orEmpty()
        binding.playbackAlbum?.visibility = if (playlist != null) View.VISIBLE else View.GONE
        binding.playbackSeekBar?.durationDs = song.durationMs.msToDs()
        updateReactionIcons(song)
    }

    private fun updateReactionIcons(song: Song?) {
        val binding = binding ?: return
        binding.playbackLike.apply {
            isEnabled = song != null
            isChecked = song != null && ReactionState.isLiked(song.uid)
        }
    }

    private fun updateParent(parent: MusicParent?) {
        val binding = requireBinding()
        val context = requireContext()
        binding.playbackToolbar.subtitle =
            parent?.run { name.resolve(context) } ?: context.getString(R.string.lbl_all_songs)
        playbackModel.song.value?.let(::updateSong)
    }

    private fun updatePosition(positionDs: Long) {
        requireBinding().playbackSeekBar?.positionDs = positionDs
    }

    private fun updateRepeat(repeatMode: RepeatMode) {
        val iconRes = repeatMode.icon
        if (repeatIconRes == iconRes && repeatState == (repeatMode != RepeatMode.NONE)) {
            return
        }
        repeatIconRes = iconRes
        repeatState = repeatMode != RepeatMode.NONE
        animateStateChange(requireBinding().playbackRepeat, repeatMode != RepeatMode.NONE, iconRes)
    }

    private fun updatePlaying(isPlaying: Boolean) {
        if (playingState == isPlaying) {
            return
        }
        playingState = isPlaying
        animateStateChange(
            requireBinding().playbackPlayPause,
            isPlaying,
            if (isPlaying) R.drawable.ic_pause_24 else R.drawable.ic_play_24,
        )
        requireBinding().playbackSeekBar?.setWaveEnabled(isPlaying)
    }

    private fun updateShuffled(isShuffled: Boolean) {
        if (shuffleState == isShuffled && shuffleIconRes == shuffledIcon(isShuffled)) {
            return
        }
        shuffleState = isShuffled
        shuffleIconRes = shuffledIcon(isShuffled)
        animateStateChange(requireBinding().playbackShuffle, isShuffled, shuffleIconRes!!)
    }

    private fun shuffledIcon(isShuffled: Boolean) =
        if (isShuffled) R.drawable.ic_shuffle_on_24 else R.drawable.ic_shuffle_off_24

    /**
     * Fade the icon out and in over 0.5s. The checked state is switched while the icon is hidden,
     * so only the icon changes visibly; no tint/stroke churn means no blink or jitter.
     */
    private fun animateStateChange(
        button: MaterialButton,
        checked: Boolean,
        @DrawableRes iconRes: Int? = null,
    ) {
        val oldIcon = button.icon?.mutate()
        if (oldIcon == null) {
            button.isChecked = checked
            if (iconRes != null) button.setIconResource(iconRes)
            return
        }
        var swapped = false
        ValueAnimator.ofFloat(0f, 1f)
            .apply {
                duration = STATE_MORPH_MS
                interpolator = AccelerateDecelerateInterpolator()
                addUpdateListener { animator ->
                    val progress = animator.animatedValue as Float
                    val fade =
                        if (progress < ICON_SWAP_POINT) {
                            1f - progress / ICON_SWAP_POINT
                        } else {
                            (progress - ICON_SWAP_POINT) / (1f - ICON_SWAP_POINT)
                        }
                    if (!swapped && progress >= ICON_SWAP_POINT) {
                        swapped = true
                        button.isChecked = checked
                        if (iconRes != null) {
                            button.setIconResource(iconRes)
                            button.icon?.mutate()?.alpha = 0
                        }
                    }
                    val icon = button.icon?.mutate()
                    icon?.alpha = (fade * 255f).toInt().coerceIn(0, 255)
                }
                addListener(
                    object : android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: android.animation.Animator) {
                            if (!swapped) {
                                button.isChecked = checked
                                if (iconRes != null) button.setIconResource(iconRes)
                            }
                            button.icon?.mutate()?.alpha = 255
                        }
                    }
                )
            }
            .start()
    }

    private fun updatePager(queue: PagerQueue) {
        // Right now there's easily 140ms of frame skipping when going next/prev. This is primarily
        // the fault of specifically the nested bottom sheet UI setup, which is intractable to
        // optimize. If I don't do multiple remeasures/relayouts on every slightest state
        // instability
        // I will suddenly encounter insane issues where the sheet fails to measure, appears below
        // the sidebar, flies away, not changing with ui scale, etc, often only on third-party OEM
        // ROMs that randomly mangle  SDK APIs and the SystemUI chrome for no reason.
        //
        // Historically this was not an issue, as I did not animate next/prev. Now I do, and it's
        // highly noticeable. So at least for plain next/prev I have to hack around it, do not
        // execute any transition until the state has fully adjudicated and laid out the UI. It's
        // not effective for swiping but there's nothing I can do there.
        //
        // Eventually one day Claude Fable 6.7 will probably be able to figure out that you need to
        // reflect into System.FoobaCrumbo::beegieConnector(GoolaUtils.PlubBud) and call it
        // specifically with 0x189B31FA alongside disabling the AndroidX Helpo SuperCharge by
        // manually clobbering `BottomSheetM2InternalBoogieCompat::scrimbloManager` to null for it
        // to not actually randomly mangle the sheets and do it in 1 clean layout, but for now I
        // must do this to keep my sanity.
        //
        // Actual snippet here was codex, just cleaned & adapted it / cognitive ownership
        requireBinding().playbackPager.apply {
            if (!isAttachedToWindow) {
                post { updatePagerImpl(queue) }
                return
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && isHardwareAccelerated) {
                // New version using post-Q frame hooks
                viewTreeObserver.registerFrameCommitCallback {
                    post { postOnAnimation { updatePagerImpl(queue) } }
                }
                postInvalidateOnAnimation()
            } else {
                // Let current layout happen, then wait for the next to conclude
                postOnAnimation { postOnAnimation { updatePagerImpl(queue) } }
            }
        }
    }

    private fun updatePagerImpl(queue: PagerQueue) {
        // Android insanity means this may be executed after view destruction
        // but only on some devices.
        val binding = binding ?: return

        val command = playbackModel.pagerCommand.consume()
        if (command == null) {
            // This probably shouldn't happen in practice, as QueueViewModel directly
            // attaches to PlaybackStateManager and will basically always initialize
            // with a command as a result.
            //
            // If it does happen we should just make sure the UI state is aligned. Don't
            // want broken UI.
            coverPagerAdapter.update(queue.queue, null)
            binding.playbackPager.setCurrentItem(queue.index, false)
            return
        }

        if (command.update != null) {
            // queue needs to be updated.
            coverPagerAdapter.update(queue.queue, command.update)
        }

        if (command.scroll != null) {
            // we need to scroll, however the smooth scroll only really looks best
            // when we are only doing next/prev due to various factors. better to
            // just not animate on outright gotos or queue updates
            val delta = binding.playbackPager.currentItem - command.scroll
            if (delta == 0) {
                // user scroll, carry on
                return
            }
            if (command.update == null && abs(delta) == 1) {
                binding.playbackPager.smoothScrollByPageTo(command.scroll)
            } else {
                binding.playbackPager.setCurrentItem(command.scroll, false)
            }
        }
    }

    private fun navigateToCurrentSong() {
        playbackModel.song.value?.let(detailModel::showSong)
    }

    private fun navigateToCurrentArtist() {
        playbackModel.song.value?.let(detailModel::showArtist)
    }

    private fun navigateToCurrentPlaylist() {
        (playbackModel.parent.value as? Playlist)?.let(detailModel::showPlaylist)
    }

    override fun seek(direction: Direction) {
        when (direction) {
            Direction.FORWARDS -> playbackModel.stepForward()
            Direction.BACKWARDS -> playbackModel.stepBackwards()
        }
    }

    private companion object {
        const val STATE_MORPH_MS = 500L
        const val ICON_SWAP_POINT = 0.5f
    }
}
