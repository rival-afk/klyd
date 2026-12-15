/*
 * Copyright (c) 2021 Klyd Project
 * HomeFragment.kt is part of Klyd.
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
 
package org.rivalafk.klyd.home

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.MenuCompat
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.LifecycleOwner
import androidx.navigation.fragment.findNavController
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.tabs.TabLayoutMediator
import com.google.android.material.transition.MaterialSharedAxis
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.rivalafk.klyd.R
import org.rivalafk.klyd.account.AccountManager
import org.rivalafk.klyd.databinding.DialogAccountBinding
import org.rivalafk.klyd.databinding.FragmentHomeBinding
import org.rivalafk.klyd.detail.DetailViewModel
import org.rivalafk.klyd.detail.Show
import org.rivalafk.klyd.download.DownloadsFragment
import org.rivalafk.klyd.equalizer.EqualizerFragment
import org.rivalafk.klyd.home.list.AlbumListFragment
import org.rivalafk.klyd.home.list.ArtistListFragment
import org.rivalafk.klyd.home.list.GenreListFragment
import org.rivalafk.klyd.home.list.PlaylistListFragment
import org.rivalafk.klyd.home.list.SongListFragment
import org.rivalafk.klyd.home.tabs.NamedTabStrategy
import org.rivalafk.klyd.home.tabs.Tab
import org.rivalafk.klyd.music.MusicRepository
import org.rivalafk.klyd.sync.SyncManager
import org.rivalafk.klyd.list.ListViewModel
import org.rivalafk.klyd.list.SelectionFragment
import org.rivalafk.klyd.list.menu.Menu
import org.rivalafk.klyd.music.IndexingState
import org.rivalafk.klyd.music.MusicType
import org.rivalafk.klyd.music.MusicViewModel
import org.rivalafk.klyd.music.PlaylistDecision
import org.rivalafk.klyd.music.PlaylistMessage
import org.rivalafk.klyd.playback.PlaybackDecision
import org.rivalafk.klyd.playback.PlaybackViewModel
import org.rivalafk.klyd.ui.FadingToolbarOffsetListener
import org.rivalafk.klyd.ui.KlydPopup
import org.rivalafk.klyd.util.collect
import org.rivalafk.klyd.util.collectImmediately
import org.json.JSONArray
import org.json.JSONObject
import org.rivalafk.klyd.util.dampen
import org.rivalafk.klyd.util.navigateSafe
import org.rivalafk.klyd.util.safeLaunch
import org.rivalafk.klyd.util.showToast
import org.rivalafk.musikr.IndexingProgress
import org.rivalafk.musikr.Music
import org.rivalafk.musikr.Playlist
import org.rivalafk.musikr.playlist.m3u.M3U
import timber.log.Timber as L

/**
 * The starting [SelectionFragment] of Klyd. Shows the user's music library and enables navigation
 * to other views.
 *
 * @author rival-afk (rival-afk)
 */
@AndroidEntryPoint
class HomeFragment : SelectionFragment<FragmentHomeBinding>() {
    @Inject lateinit var musicRepository: MusicRepository

    override val listModel: ListViewModel by activityViewModels()
    override val musicModel: MusicViewModel by activityViewModels()
    override val playbackModel: PlaybackViewModel by activityViewModels()
    private val homeModel: HomeViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    private var storagePermissionLauncher: ActivityResultLauncher<String>? = null
    private var getContentLauncher: ActivityResultLauncher<String>? = null
    private var pendingImportTarget: Playlist? = null
    private var syncPopupJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enterTransition = MaterialSharedAxis(MaterialSharedAxis.Z, true)
        returnTransition = MaterialSharedAxis(MaterialSharedAxis.Z, false)
        exitTransition = MaterialSharedAxis(MaterialSharedAxis.Z, true)
        reenterTransition = MaterialSharedAxis(MaterialSharedAxis.Z, false)
    }

    override fun onCreateBinding(inflater: LayoutInflater) = FragmentHomeBinding.inflate(inflater)

    override fun getSelectionToolbar(binding: FragmentHomeBinding) = binding.homeSelectionToolbar

    @SuppressLint("ClickableViewAccessibility")
    override fun onBindingCreated(binding: FragmentHomeBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)
        setupBottomNav(binding, savedInstanceState)

        // Have to set up the permission launcher before the view is shown
        storagePermissionLauncher =
            registerForActivityResult(ActivityResultContracts.RequestPermission()) {
                musicModel.refresh()
            }

        getContentLauncher =
            registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                if (uri == null) {
                    L.w("No URI returned from file picker")
                    return@registerForActivityResult
                }

                L.d("Received playlist URI $uri")
                musicModel.importPlaylist(uri, pendingImportTarget)
            }

        // --- UI SETUP ---

        binding.homeAppbar.addOnOffsetChangedListener(
            FadingToolbarOffsetListener(binding.homeToolbar, binding.homeContent),
        )
        binding.homeNormalToolbar.apply {
            setOnMenuItemClickListener(this@HomeFragment)
        collectImmediately(AccountManager.user, ::updateAccountAvatar)
            MenuCompat.setGroupDividerEnabled(menu, true)
        }

        binding.homePager.apply {
            // Update HomeViewModel whenever the user swipes through the ViewPager.
            // This would be implemented in HomeFragment itself, but OnPageChangeCallback
            // is an object for some reason.
            registerOnPageChangeCallback(
                object : ViewPager2.OnPageChangeCallback() {
                    override fun onPageSelected(position: Int) {
                        homeModel.synchronizeTabPosition(position)
                    }
                },
            )

            // ViewPager2 will nominally consume window insets, which will then break the window
            // insets applied to the indexing view before API 30. Fix this by overriding the
            // listener with a non-consuming listener.
            setOnApplyWindowInsetsListener { _, insets -> insets }

            // We know that there will only be a fixed amount of tabs, so we manually set this
            // limit to the maximum amount possible. This will prevent the tab ripple from
            // bugging out due to dynamically inflating each fragment, at the cost of slower
            // debug UI performance.
            offscreenPageLimit = Tab.MAX_SEQUENCE_IDX + 1

            dampen()
        }

        // Further initialization must be done in the function that also handles
        // re-creating the ViewPager.
        setupPager(binding)

        // --- VIEWMODEL SETUP ---
        collect(homeModel.recreateTabs.flow, ::handleRecreate)
        collectImmediately(homeModel.currentTabType, ::updateCurrentTab)
        collect(detailModel.toShow.flow, ::handleShow)
        collect(listModel.menu.flow, ::handleMenu)
        collectImmediately(listModel.selected, ::updateSelection)
        collectImmediately(musicModel.indexingState, ::updateIndexerState)
        collect(musicModel.playlistDecision.flow, ::handlePlaylistDecision)
        collectImmediately(musicModel.playlistMessage.flow, ::handlePlaylistMessage)
        collect(playbackModel.playbackDecision.flow, ::handlePlaybackDecision)
    }

    override fun onDestroyBinding(binding: FragmentHomeBinding) {
        super.onDestroyBinding(binding)
        storagePermissionLauncher = null
        binding.homeNormalToolbar.setOnMenuItemClickListener(null)
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        if (super.onMenuItemClick(item)) {
            return true
        }

        return when (item.itemId) {
            // Handle main actions (Search, Settings, About)
            R.id.action_account -> {
                showAccountDialog()
                true
            }

            R.id.action_search -> {
                L.d("Navigating to search")
                findNavController().navigateSafe(HomeFragmentDirections.search())
                true
            }

            // Handle sort menu
            R.id.action_sort -> {
                // Junk click event when opening the menu
                val directions =
                    when (homeModel.currentTabType.value) {
                        MusicType.SONGS -> HomeFragmentDirections.sortSongs()
                        MusicType.ALBUMS -> HomeFragmentDirections.sortAlbums()
                        MusicType.ARTISTS -> HomeFragmentDirections.sortArtists()
                        MusicType.GENRES -> HomeFragmentDirections.sortGenres()
                        MusicType.PLAYLISTS -> HomeFragmentDirections.sortPlaylists()
                        // The equalizer has no sortable list.
                        MusicType.EQUALIZER -> return true
                    }
                findNavController().navigateSafe(directions)
                true
            }
            else -> {
                L.w("Unexpected menu item selected")
                false
            }
        }
    }

    /** Music / YTD downloads / settings are now top-level destinations in the bottom bar. */
    private fun setupBottomNav(
        binding: FragmentHomeBinding,
        savedInstanceState: Bundle?,
    ) {
        if (savedInstanceState == null) {
            childFragmentManager
                .beginTransaction()
                .add(R.id.home_downloads_container, DownloadsFragment(), "downloads")
                .add(R.id.home_settings_container, SettingsTabFragment(), "settings")
                .commitNow()
        }
        val bottomNav =
            requireActivity().findViewById<BottomNavigationView>(R.id.main_bottom_nav) ?: return
        // The sheet already accounts for system insets. Material's default listener would add
        // the gesture nav bar again as bottom padding, leaving a large empty area under the tabs.
        bottomNav.minimumHeight = 0
        bottomNav.layoutParams.height = resources.getDimensionPixelSize(R.dimen.bottom_nav_height)
        bottomNav.setOnApplyWindowInsetsListener { _, insets -> insets }
        bottomNav.setOnItemSelectedListener { item ->
            homeModel.bottomTabId = item.itemId
            val tab =
                when (item.itemId) {
                    R.id.nav_downloads -> BottomTab.DOWNLOADS
                    R.id.nav_settings -> BottomTab.SETTINGS
                    else -> BottomTab.MUSIC
                }
            // The nav bar belongs to the activity, so it stays clickable while a detail screen
            // has replaced this fragment's view. Return home first; onBindingCreated then
            // applies the saved tab to the fresh view.
            if (
                view == null ||
                !isAdded ||
                findNavController().currentDestination?.id != R.id.home_fragment
            ) {
                findNavController().popBackStack(R.id.home_fragment, false)
                return@setOnItemSelectedListener true
            }
            showBottomTab(binding, tab)
            true
        }
        bottomNav.selectedItemId = homeModel.bottomTabId
        showBottomTab(
            binding,
            when (homeModel.bottomTabId) {
                R.id.nav_downloads -> BottomTab.DOWNLOADS
                R.id.nav_settings -> BottomTab.SETTINGS
                else -> BottomTab.MUSIC
            },
        )
    }

    private fun showBottomTab(binding: FragmentHomeBinding, tab: BottomTab) {
        binding.homePager.isVisible = tab == BottomTab.MUSIC
        binding.homeDownloadsContainer.isVisible = tab == BottomTab.DOWNLOADS
        binding.homeSettingsContainer.isVisible = tab == BottomTab.SETTINGS
        binding.homeTabs.isVisible = tab == BottomTab.MUSIC && homeModel.currentTabTypes.size > 1
        if (tab == BottomTab.MUSIC) {
            updateIndexerState(musicModel.indexingState.value)
        } else {
            binding.homeIndexingContainer.isVisible = false
        }
    }

    private fun updateAccountAvatar(user: AccountManager.User?) {
        val button = binding?.homeNormalToolbar?.getMenuButton(R.id.action_account) ?: return
        if (user == null) {
            button.icon = ContextCompat.getDrawable(requireContext(), R.drawable.ic_account_24)
            return
        }
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint().apply {
            color = 0xFF2A2A2A.toInt()
            isAntiAlias = true
        }
        canvas.drawCircle(48f, 48f, 48f, paint)
        paint.color = 0xFFFFFFFF.toInt()
        paint.textSize = 52f
        paint.textAlign = Paint.Align.CENTER
        canvas.drawText(user.name.take(1).uppercase(), 48f, 66f, paint)
        button.icon = android.graphics.drawable.BitmapDrawable(resources, bitmap)
    }

    private fun showAccountDialog() {
        val user = AccountManager.user.value
        if (user == null) {
            val dialogBinding = DialogAccountBinding.inflate(layoutInflater)
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.lbl_account_login)
                .setView(dialogBinding.root)
                .setPositiveButton(R.string.lbl_account_login) { _, _ ->
                    val name = dialogBinding.accountUsername.text?.toString().orEmpty()
                    val password = dialogBinding.accountPassword.text?.toString().orEmpty()
                    lifecycleScope.launch {
                        val result = AccountManager.login(name, password)
                        if (result.isFailure) {
                            KlydPopup.show(
                                requireContext(),
                                result.exceptionOrNull()?.message ?: "Ошибка входа",
                            )
                        } else {
                            startSync()
                        }
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        } else {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(user.name)
                .setItems(
                    arrayOf(getString(R.string.lbl_account_sync), getString(R.string.lbl_account_logout)),
                ) { _, which ->
                    if (which == 0) startSync() else AccountManager.logout()
                }
                .show()
        }
    }

    private fun startSync() {
        val user = AccountManager.user.value ?: return
        val state = JSONObject().put("updatedAt", System.currentTimeMillis())
        val files = JSONArray()
        musicRepository.library?.playlists?.forEach { playlist ->
            val folder = (playlist.name as? org.rivalafk.musikr.tag.Name.Known)?.raw ?: "Music"
            playlist.songs.forEach { song ->
                files.put(JSONObject().put("playlist", folder).put("name", song.name.raw))
            }
        }
        state.put("files", files)
        SyncManager.start(user.cookie, state)
        val appContext = requireContext().applicationContext
        KlydPopup.showPersistent(appContext, R.string.lng_syncing, showProgress = true)
        syncPopupJob?.cancel()
        syncPopupJob =
            requireActivity().lifecycleScope.launch {
                val finalState = SyncManager.state.first { !it.active }
                KlydPopup.dismiss()
                val message = finalState.message
                if (message.isNotBlank() && message != "Не подключено") {
                    KlydPopup.show(
                        appContext,
                        message,
                        icon = if (message == "Готово") R.drawable.ic_check_24 else null,
                    )
                }
            }
    }

    private enum class BottomTab { MUSIC, DOWNLOADS, SETTINGS }

    private fun setupPager(binding: FragmentHomeBinding) {
        binding.homePager.adapter =
            HomePagerAdapter(homeModel.currentTabTypes, childFragmentManager, viewLifecycleOwner)

        val toolbarParams = binding.homeToolbar.layoutParams as AppBarLayout.LayoutParams
        if (homeModel.currentTabTypes.size == 1) {
            // A single tab makes the tab layout redundant, hide it and disable the collapsing
            // behavior.
            L.d("Single tab shown, disabling TabLayout")
            binding.homeTabs.isVisible = false
            binding.homeAppbar.setExpanded(true, false)
            toolbarParams.scrollFlags = 0
        } else {
            binding.homeTabs.isVisible = true
            toolbarParams.scrollFlags =
                AppBarLayout.LayoutParams.SCROLL_FLAG_SCROLL or
                    AppBarLayout.LayoutParams.SCROLL_FLAG_ENTER_ALWAYS
        }

        // Set up the mapping between the ViewPager and TabLayout.
        TabLayoutMediator(
                binding.homeTabs,
                binding.homePager,
                NamedTabStrategy(homeModel.currentTabTypes),
            )
            .attach()
        showBottomTab(
            binding,
            when (homeModel.bottomTabId) {
                R.id.nav_downloads -> BottomTab.DOWNLOADS
                R.id.nav_settings -> BottomTab.SETTINGS
                else -> BottomTab.MUSIC
            },
        )
    }

    private fun updateCurrentTab(tabType: MusicType) {
        val binding = requireBinding()

        // The equalizer tab has no sortable list.
        binding.homeNormalToolbar.menu.findItem(R.id.action_sort)?.isVisible =
            tabType != MusicType.EQUALIZER

        // Update the scrolling view in AppBarLayout to align with the current tab's
        // scrolling state. This prevents the lift state from being confused as one
        // goes between different tabs.
        binding.homeAppbar.liftOnScrollTargetViewId =
            when (tabType) {
                MusicType.SONGS -> R.id.home_song_recycler
                MusicType.ALBUMS -> R.id.home_album_recycler
                MusicType.ARTISTS -> R.id.home_artist_recycler
                MusicType.GENRES -> R.id.home_genre_recycler
                MusicType.PLAYLISTS -> R.id.home_playlist_recycler
                // The equalizer screen does not scroll a music list.
                MusicType.EQUALIZER -> R.id.equalizer_appbar
            }
    }

    private fun handleRecreate(recreate: Unit?) {
        if (recreate == null) return
        val binding = requireBinding()
        L.d("Recreating ViewPager")
        // Move back to position zero, as there must be a tab there.
        binding.homePager.currentItem = 0
        // Make sure tabs are set up to also follow the new ViewPager configuration.
        setupPager(binding)
        homeModel.recreateTabs.consume()
    }


    private fun updateIndexerState(state: IndexingState?) {
        // Navigation callbacks can arrive while the fragment is only CREATED.
        val binding = binding ?: return
        when (state) {
            is IndexingState.Completed -> {
                binding.homeIndexingContainer.isInvisible = state.error == null
                binding.homeIndexingProgress.isInvisible = state.error != null
                binding.homeIndexingError.isInvisible = state.error == null
                if (state.error != null) {
                    binding.homeIndexingContainer.setOnClickListener {
                        findNavController()
                            .navigateSafe(HomeFragmentDirections.reportError(state.error))
                    }
                } else {
                    binding.homeIndexingContainer.setOnClickListener(null)
                }
            }
            is IndexingState.Indexing -> {
                binding.homeIndexingContainer.isInvisible = false
                binding.homeIndexingProgress.apply {
                    isInvisible = false
                    when (state.progress) {
                        is IndexingProgress.Songs -> {
                            isIndeterminate = false
                            progress = state.progress.loaded
                            max = state.progress.explored
                        }
                        is IndexingProgress.Indeterminate -> {
                            isIndeterminate = true
                        }
                    }
                }
                binding.homeIndexingError.isInvisible = true
            }
            null -> {
                binding.homeIndexingContainer.isInvisible = true
            }
        }
    }

    private fun handlePlaylistDecision(decision: PlaylistDecision?) {
        if (decision == null) return
        val directions =
            when (decision) {
                is PlaylistDecision.New -> {
                    L.d("Creating new playlist")
                    HomeFragmentDirections.newPlaylist(
                        decision.songs.map { it.uid }.toTypedArray(),
                        decision.template,
                        decision.reason,
                    )
                }
                is PlaylistDecision.Import -> {
                    L.d("Importing playlist")
                    pendingImportTarget = decision.target
                    requireNotNull(getContentLauncher) {
                            "Content picker launcher was not available"
                        }
                        .safeLaunch(requireContext(), M3U.MIME_TYPE)
                    musicModel.playlistDecision.consume()
                    return
                }
                is PlaylistDecision.Rename -> {
                    L.d("Renaming ${decision.playlist}")
                    HomeFragmentDirections.renamePlaylist(
                        decision.playlist.uid,
                        decision.template,
                        decision.applySongs.map { it.uid }.toTypedArray(),
                        decision.reason,
                    )
                }
                is PlaylistDecision.Export -> {
                    L.d("Exporting ${decision.playlist}")
                    HomeFragmentDirections.exportPlaylist(decision.playlist.uid)
                }
                is PlaylistDecision.Delete -> {
                    L.d("Deleting ${decision.playlist}")
                    HomeFragmentDirections.deletePlaylist(decision.playlist.uid)
                }
                is PlaylistDecision.Add -> {
                    L.d("Adding ${decision.songs.size} to a playlist")
                    HomeFragmentDirections.addToPlaylist(
                        decision.songs.map { it.uid }.toTypedArray(),
                    )
                }
            }
        findNavController().navigateSafe(directions)
    }

    private fun handlePlaylistMessage(message: PlaylistMessage?) {
        if (message == null) return
        requireContext().showToast(message.stringRes)
        musicModel.playlistMessage.consume()
    }

    private fun handlePlaybackDecision(decision: PlaybackDecision?) {
        when (decision) {
            is PlaybackDecision.PlayFromArtist -> {
                findNavController()
                    .navigateSafe(HomeFragmentDirections.playFromArtist(decision.song.uid))
            }
            is PlaybackDecision.PlayFromGenre -> {
                findNavController()
                    .navigateSafe(HomeFragmentDirections.playFromGenre(decision.song.uid))
            }
            null -> {}
        }
    }

    private fun handleShow(show: Show?) {
        when (show) {
            is Show.SongDetails -> {
                L.d("Navigating to ${show.song}")
                findNavController().navigateSafe(HomeFragmentDirections.showSong(show.song.uid))
            }
            is Show.SongAlbumDetails -> {
                L.d("Navigating to the album of ${show.song}")
                findNavController()
                    .navigateSafe(HomeFragmentDirections.showAlbum(show.song.album.uid))
            }
            is Show.AlbumDetails -> {
                L.d("Navigating to ${show.album}")
                findNavController().navigateSafe(HomeFragmentDirections.showAlbum(show.album.uid))
            }
            is Show.ArtistDetails -> {
                L.d("Navigating to ${show.artist}")
                findNavController().navigateSafe(HomeFragmentDirections.showArtist(show.artist.uid))
            }
            is Show.SongArtistDecision -> {
                L.d("Navigating to artist choices for ${show.song}")
                findNavController()
                    .navigateSafe(HomeFragmentDirections.showArtistChoices(show.song.uid))
            }
            is Show.AlbumArtistDecision -> {
                L.d("Navigating to artist choices for ${show.album}")
                findNavController()
                    .navigateSafe(HomeFragmentDirections.showArtistChoices(show.album.uid))
            }
            is Show.GenreDetails -> {
                L.d("Navigating to ${show.genre}")
                findNavController().navigateSafe(HomeFragmentDirections.showGenre(show.genre.uid))
            }
            is Show.PlaylistDetails -> {
                L.d("Navigating to ${show.playlist}")
                findNavController()
                    .navigateSafe(HomeFragmentDirections.showPlaylist(show.playlist.uid))
            }
            null -> {}
        }
    }

    private fun handleMenu(menu: Menu?) {
        if (menu == null) return
        val directions =
            when (menu) {
                is Menu.ForSong -> HomeFragmentDirections.openSongMenu(menu.parcel)
                is Menu.ForAlbum -> HomeFragmentDirections.openAlbumMenu(menu.parcel)
                is Menu.ForArtist -> HomeFragmentDirections.openArtistMenu(menu.parcel)
                is Menu.ForGenre -> HomeFragmentDirections.openGenreMenu(menu.parcel)
                is Menu.ForPlaylist -> HomeFragmentDirections.openPlaylistMenu(menu.parcel)
                is Menu.ForSelection -> HomeFragmentDirections.openSelectionMenu(menu.parcel)
            }
        findNavController().navigateSafe(directions)
    }

    private fun updateSelection(selected: List<Music>) {
        val binding = requireBinding()
        if (selected.isNotEmpty()) {
            binding.homeSelectionToolbar.title = getString(R.string.fmt_selected, selected.size)
            if (binding.homeToolbar.setVisible(R.id.home_selection_toolbar)) {
                // New selection started, show the AppBarLayout to indicate the new state.
                L.d("Significant selection occurred, expanding AppBar")
                binding.homeAppbar.expandWithScrollingRecycler()
            }
        } else {
            binding.homeToolbar.setVisible(R.id.home_normal_toolbar)
        }
    }

    /**
     * [FragmentStateAdapter] implementation for the [HomeFragment]'s [ViewPager2] instance.
     *
     * @param tabs The current tab configuration. This will define the [Fragment]s created.
     * @param fragmentManager The [FragmentManager] required by [FragmentStateAdapter].
     * @param lifecycleOwner The [LifecycleOwner], whose Lifecycle is required by
     *   [FragmentStateAdapter].
     */
    private class HomePagerAdapter(
        private val tabs: List<MusicType>,
        fragmentManager: FragmentManager,
        lifecycleOwner: LifecycleOwner,
    ) : FragmentStateAdapter(fragmentManager, lifecycleOwner.lifecycle) {
        override fun getItemCount() = tabs.size

        override fun createFragment(position: Int): Fragment =
            when (tabs[position]) {
                MusicType.SONGS -> SongListFragment()
                MusicType.ALBUMS -> AlbumListFragment()
                MusicType.ARTISTS -> ArtistListFragment()
                MusicType.GENRES -> GenreListFragment()
                MusicType.PLAYLISTS -> PlaylistListFragment()
                MusicType.EQUALIZER -> EqualizerFragment()
            }
    }
}
