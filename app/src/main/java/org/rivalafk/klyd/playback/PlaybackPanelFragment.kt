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

import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import androidx.appcompat.widget.Toolbar
import androidx.core.view.updatePadding
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.findNavController
import com.google.android.material.R as MR
import dagger.hilt.android.AndroidEntryPoint
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.rivalafk.klyd.R
import org.rivalafk.klyd.databinding.FragmentPlaybackPanelBinding
import org.rivalafk.klyd.detail.DetailViewModel
import org.rivalafk.klyd.image.CoverPalette
import org.rivalafk.klyd.list.ListViewModel
import org.rivalafk.klyd.lyrics.LyricsRepository
import org.rivalafk.klyd.music.ReactionSource
import org.rivalafk.klyd.music.ReactionState
import org.rivalafk.klyd.music.resolve
import org.rivalafk.klyd.music.resolveNames
import org.rivalafk.klyd.playback.queue.QueueViewModel
import org.rivalafk.klyd.playback.state.RepeatMode
import org.rivalafk.klyd.playback.ui.StyledSeekBar
import org.rivalafk.klyd.playback.ui.swiper.CarouselTransformer
import org.rivalafk.klyd.playback.ui.swiper.CoverPagerAdapter
import org.rivalafk.klyd.playback.ui.swiper.UserAwarePagerCallback
import org.rivalafk.klyd.ui.TrackTextAnimator
import org.rivalafk.klyd.ui.ViewBindingFragment
import org.rivalafk.klyd.util.collectImmediately
import org.rivalafk.klyd.util.dampen
import org.rivalafk.klyd.util.getAttrColorCompat
import org.rivalafk.klyd.util.recycler
import org.rivalafk.klyd.util.smoothScrollByPageTo
import org.rivalafk.klyd.util.systemBarInsetsCompat
import org.rivalafk.musikr.Music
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
    StyledSeekBar.Listener {
    private val coverPagerAdapter =
        CoverPagerAdapter { song, startsSeries -> likeFromCover(song, startsSeries) }
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    private val listModel: ListViewModel by activityViewModels()
    private val queueModel: QueueViewModel by viewModels()


    private var userAwarePagerCallback: UserAwarePagerCallback? = null
    private var lyricsJob: Job? = null
    private var styledSongUid: Music.UID? = null
    private var displayedSongUid: Music.UID? = null
    private var displayedAlbum: String? = null
    private var playerPalette: CoverPalette.PlayerPalette? = null
    private var trackTextAnimator: TrackTextAnimator? = null

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentPlaybackPanelBinding.inflate(inflater)

    override fun onBindingCreated(
        binding: FragmentPlaybackPanelBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)
        trackTextAnimator = TrackTextAnimator(binding.root)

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
        binding.playbackPlayPause.configurePlayPauseMorph()
        binding.playbackRepeat.setOnClickListener { playbackModel.toggleRepeatMode() }
        binding.playbackSkipPrev.setOnClickListener { playbackModel.prev() }
        binding.playbackPlayPause.setOnClickListener { playbackModel.togglePlaying() }
        binding.playbackSkipNext.setOnClickListener { playbackModel.next() }
        binding.playbackShuffle.setOnClickListener { playbackModel.toggleShuffled() }

        binding.playbackDislike.setOnClickListener {
            val song = playbackModel.song.value ?: return@setOnClickListener
            val disliked =
                ReactionState.toggleDislike(song, currentPlaylistName(), ReactionSource.PLAYBACK)
            if (disliked) playbackModel.next()
        }
        binding.playbackLike.setOnClickListener {
            val song = playbackModel.song.value ?: return@setOnClickListener
            val liked =
                ReactionState.toggleLike(song, currentPlaylistName(), ReactionSource.PLAYBACK)
            if (liked) binding.playbackLike.pop()
        }
        binding.playbackLyrics.setOnClickListener {
            requireActivity().findNavController(R.id.nav_host).navigate(R.id.open_lyrics)
        }

        // Dragging the sheet can turn into a long-press on these buttons, which shows a
        // system tooltip over the controls. Consume long presses instead.
        binding.playbackRepeat.setOnLongClickListener { true }
        binding.playbackShuffle.setOnLongClickListener { true }
        binding.playbackDislike.setOnLongClickListener { true }
        binding.playbackLike.setOnLongClickListener { true }
        binding.playbackLyrics.setOnLongClickListener { true }
        binding.playbackMore?.setOnClickListener {
            playbackModel.song.value?.let {
                listModel.openMenu(R.menu.playback_song, it, PlaySong.ByItself)
            }
        }

        // --- VIEWMODEL SETUP --
        collectImmediately(playbackModel.song, ::updateSong)
        collectImmediately(playbackModel.coverSeed, ::updatePlayerPalette)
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

    override fun onDestroyBinding(binding: FragmentPlaybackPanelBinding) {
        styledSongUid = null
        displayedSongUid = null
        displayedAlbum = null
        playerPalette = null
        val album = binding.playbackAlbum
        if (album != null) {
            trackTextAnimator?.cancel(binding.playbackSong, binding.playbackArtist, album)
        } else {
            trackTextAnimator?.cancel(binding.playbackSong, binding.playbackArtist)
        }
        trackTextAnimator = null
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
                ReactionState.toggleLike(song, currentPlaylistName(), ReactionSource.MENU)
                return true
            }
            R.id.action_dislike -> {
                val disliked =
                    ReactionState.toggleDislike(song, currentPlaylistName(), ReactionSource.MENU)
                if (disliked) playbackModel.next()
                return true
            }
        }

        return false
    }

    private fun likeFromCover(song: Song, startsSeries: Boolean): Boolean =
        ReactionState.toggleLike(
            song,
            currentPlaylistName(),
            if (startsSeries) ReactionSource.DOUBLE_TAP else ReactionSource.COVER_TAP,
        )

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
        val animate = displayedSongUid != null && displayedSongUid != song.uid
        displayedSongUid = song.uid
        val title = song.name.resolve(context)
        val artist = song.artists.resolveNames(context)
        val playlist = playbackModel.parent.value as? Playlist
        val albumText = playlist?.name?.resolve(context).orEmpty()
        val albumChanged = playlist != null && displayedAlbum != albumText
        displayedAlbum = if (playlist != null) albumText else null
        val animator = trackTextAnimator
        if (animator != null) {
            animator.set(binding.playbackSong, title, animate, staggerMs = 0L, offsetDp = 4f)
            animator.set(binding.playbackArtist, artist, animate, staggerMs = 35L, offsetDp = 5f)
        } else {
            binding.playbackSong.text = title
            binding.playbackArtist.text = artist
        }
        binding.playbackAlbum?.apply {
            if (animator != null && playlist != null) {
                animator.set(this, albumText, animate || albumChanged, staggerMs = 70L, offsetDp = 5f)
            } else {
                text = albumText
            }
            visibility = if (playlist != null) View.VISIBLE else View.GONE
        }
        binding.playbackSeekBar?.durationDs = song.durationMs.msToDs()
        if (styledSongUid != song.uid) {
            styledSongUid = song.uid
            updateLyricsAvailability(song)
        }
        updateReactionIcons(song)
    }

    private fun updateReactionIcons(song: Song?) {
        val binding = binding ?: return
        val context = requireContext()
        val liked = song != null && ReactionState.isLiked(song.uid)
        val disliked = song != null && ReactionState.isDisliked(song.uid)
        val palette = playerPalette
        binding.playbackLike.apply {
            isEnabled = song != null
            alpha = if (song != null) 1f else 0.4f
            isChecked = liked
            setIconResourceAnimated(
                if (liked) R.drawable.ic_heart_24 else R.drawable.ic_heart_outline_24
            )
            animateIconTint(
                if (liked) {
                    palette?.main
                        ?: context
                            .getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary)
                            .defaultColor
                } else {
                    palette?.text
                        ?: context.getAttrColorCompat(MR.attr.colorOnSurfaceVariant).defaultColor
                }
            )
        }
        binding.playbackDislike.apply {
            isEnabled = song != null
            alpha = if (song != null) 1f else 0.4f
            isChecked = disliked
            setIconResourceAnimated(
                if (disliked) {
                    R.drawable.ic_heart_slash_filled_24
                } else {
                    R.drawable.ic_heart_broken_24
                }
            )
        }
    }

    private fun updatePlayerPalette(seed: CoverPalette.CoverSeed?) {
        val binding = binding ?: return
        val palette = CoverPalette.playerPalette(seed, requireContext())
        playerPalette = palette
        applyPalette(binding, palette)
        updateReactionIcons(playbackModel.song.value)
    }

    private fun applyPalette(
        binding: FragmentPlaybackPanelBinding,
        palette: CoverPalette.PlayerPalette,
    ) {
        binding.playbackToolbar.setContentColors(palette.text, palette.soft)
        binding.playbackSong.setTextColor(palette.text)
        binding.playbackArtist.setTextColor(palette.soft)
        binding.playbackAlbum?.setTextColor(palette.soft)
        binding.playbackSeekBar?.applyPalette(palette.main, palette.line, palette.soft)

        val sideTint = ColorStateList.valueOf(palette.side)
        val iconTint =
            ColorStateList(
                arrayOf(
                    intArrayOf(android.R.attr.state_checked),
                    intArrayOf(),
                ),
                intArrayOf(palette.main, palette.text),
            )
        listOf(
                binding.playbackDislike,
                binding.playbackSkipPrev,
                binding.playbackSkipNext,
                binding.playbackLike,
                binding.playbackRepeat,
                binding.playbackLyrics,
                binding.playbackShuffle,
            )
            .forEach {
                it.setBackgroundTintList(sideTint)
                it.setIconTint(iconTint)
            }
        binding.playbackPlayPause.apply {
            setBackgroundTintList(ColorStateList.valueOf(palette.main))
            setIconTint(ColorStateList.valueOf(palette.onMain))
        }
        binding.playbackMore?.setIconTint(ColorStateList.valueOf(palette.soft))
    }

    /**
     * Keep the lyrics button in sync with availability. The first lookup runs in the background;
     * once it resolves, the button dims and stops accepting taps if no lyrics were found.
     */
    private fun updateLyricsAvailability(song: Song?) {
        lyricsJob?.cancel()
        val binding = binding ?: return
        if (song == null) {
            setLyricsAvailable(binding, false)
            return
        }
        val context = requireContext()
        val title = song.name.resolve(context)
        val artist = song.artists.resolveNames(context)
        val duration = song.durationMs
        if (LyricsRepository.isCached(title, artist, duration)) {
            val lyrics = LyricsRepository.cached(title, artist, duration)
            setLyricsAvailable(binding, lyrics != null && lyrics.lines.isNotEmpty())
            return
        }
        // Stay tappable while the first lookup runs; the dialog reuses the cached result.
        setLyricsAvailable(binding, true)
        lyricsJob =
            viewLifecycleOwner.lifecycleScope.launch {
                val lyrics = LyricsRepository.fetch(title, artist, duration)
                if (playbackModel.song.value?.uid != song.uid) {
                    return@launch
                }
                setLyricsAvailable(binding, lyrics != null && lyrics.lines.isNotEmpty())
            }
    }

    private fun setLyricsAvailable(
        binding: FragmentPlaybackPanelBinding,
        available: Boolean,
    ) {
        binding.playbackLyrics.apply {
            isEnabled = available
            alpha = if (available) 1f else 0.4f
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
        requireBinding().playbackRepeat.apply {
            isChecked = repeatMode != RepeatMode.NONE
            setIconResourceAnimated(repeatMode.icon)
        }
    }

    private fun updatePlaying(isPlaying: Boolean) {
        requireBinding().playbackPlayPause.setPlaybackPlaying(isPlaying)
        requireBinding().playbackSeekBar?.setWaveEnabled(isPlaying)
    }

    private fun updateShuffled(isShuffled: Boolean) {
        requireBinding().playbackShuffle.apply {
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

}
