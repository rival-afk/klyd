/*
 * Copyright (c) 2021 Klyd Project
 * Klyd.kt is part of Klyd.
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
 
package org.rivalafk.klyd

import android.app.Application
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.rivalafk.klyd.account.AccountManager
import org.rivalafk.klyd.download.YtdManager
import org.rivalafk.klyd.home.HomeSettings
import org.rivalafk.klyd.image.ImageSettings
import org.rivalafk.klyd.music.LastPlayed
import org.rivalafk.klyd.music.ListeningStats
import org.rivalafk.klyd.music.MusicRepository
import org.rivalafk.klyd.music.MusicSettings
import org.rivalafk.klyd.music.ReactionLog
import org.rivalafk.klyd.music.ReactionState
import org.rivalafk.klyd.playback.PlaybackSettings
import org.rivalafk.klyd.stats.StatsUploader
import org.rivalafk.klyd.sync.SyncManager
import org.rivalafk.klyd.ui.UISettings
import org.rivalafk.klyd.util.CopyleftNoticeTree
import org.rivalafk.klyd.util.CrashReporter
import org.rivalafk.klyd.util.RemoteErrorTree
import org.rivalafk.musikr.tag.Name
import timber.log.Timber

/**
 * A simple, rational music player for android.
 *
 * @author rival-afk (rival-afk)
 */
@HiltAndroidApp
class Klyd : Application() {
    @Inject lateinit var imageSettings: ImageSettings
    @Inject lateinit var playbackSettings: PlaybackSettings
    @Inject lateinit var uiSettings: UISettings
    @Inject lateinit var homeSettings: HomeSettings
    @Inject lateinit var musicSettings: MusicSettings
    @Inject lateinit var musicRepository: MusicRepository
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        // Install before any other initialization so startup crashes are reported too.
        CrashReporter.init(this)
        @Suppress("KotlinConstantConditions")
        if (
            BuildConfig.APPLICATION_ID != "org.rivalafk.klyd" &&
                BuildConfig.APPLICATION_ID != "org.rivalafk.klyd.debug"
        ) {
            Timber.plant(CopyleftNoticeTree())
        } else if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }
        // ERROR/ASSERT logs are uploaded in both debug and release builds.
        Timber.plant(RemoteErrorTree())

        // Optional rival account and device-to-device sync.
        AccountManager.init(this)
        SyncManager.init(this)
        SyncManager.setLibraryStateProvider(::buildSyncState)
        musicRepository.addUpdateListener(
            object : MusicRepository.UpdateListener {
                override fun onMusicChanges(changes: MusicRepository.Changes) {
                    SyncManager.onLibraryChanged()
                }
            },
        )
        appScope.launch {
            AccountManager.user.collect { user -> SyncManager.setSession(user?.cookie) }
        }

        // Bundle yt-dlp and check for a newer stable build in the background.
        YtdManager.init(this)

        LastPlayed.init(this)
        ListeningStats.init(this)
        ReactionState.init(this)
        ReactionLog.init(this)

        // Optional anonymous weekly snapshot; no-op until the user opts in.
        StatsUploader.maybeUpload(this)

        // Migrate any settings that may have changed in an app update.
        imageSettings.migrate()
        playbackSettings.migrate()
        uiSettings.migrate()
        homeSettings.migrate()
        // Adding static shortcuts in a dynamic manner is better than declaring them
        // manually, as it will properly handle the difference between debug and release
        // Klyd instances.
        // TODO: Switch to static shortcuts
        ShortcutManagerCompat.addDynamicShortcuts(
            this,
            listOf(
                ShortcutInfoCompat.Builder(this, SHORTCUT_SHUFFLE_ID)
                    .setShortLabel(getString(R.string.lbl_shuffle_shortcut_short))
                    .setLongLabel(getString(R.string.lbl_shuffle_shortcut_long))
                    .setIcon(IconCompat.createWithResource(this, R.drawable.ic_shortcut_shuffle_24))
                    .setIntent(
                        Intent(this, MainActivity::class.java)
                            .setAction(INTENT_KEY_SHORTCUT_SHUFFLE),
                    )
                    .build(),
            ),
        )
    }

    override fun onTerminate() {
        CrashReporter.onProcessTerminated()
        super.onTerminate()
    }

    /** Snapshot sent to a peer after it asks for the library manifest. */
    private fun buildSyncState(): JSONObject {
        val files = JSONArray()
        musicRepository.library?.playlists?.forEach { playlist ->
            val folder = (playlist.name as? Name.Known)?.raw ?: "Music"
            playlist.songs.forEach { song ->
                files.put(
                    JSONObject()
                        .put("playlist", folder)
                        .put("name", song.name.raw)
                        .put("uri", song.uri.toString()),
                )
            }
        }
        return JSONObject()
            .put("updatedAt", musicSettings.libraryUpdatedAt)
            .put("files", files)
    }

    companion object {
        /** The [Intent] name for the "Shuffle All" shortcut. */
        const val INTENT_KEY_SHORTCUT_SHUFFLE = BuildConfig.APPLICATION_ID + ".action.SHUFFLE_ALL"
        /** The ID of the "Shuffle All" shortcut. */
        private const val SHORTCUT_SHUFFLE_ID = "shortcut_shuffle"
    }
}
