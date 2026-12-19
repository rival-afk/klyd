/*
 * Copyright (c) 2026 Klyd Project
 * Reactions.kt is part of Klyd.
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

package org.rivalafk.klyd.music

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.edit
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.LinkedHashSet
import java.util.Locale
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.rivalafk.klyd.R
import org.rivalafk.musikr.Music
import org.rivalafk.musikr.Song

/** Where a like/dislike came from. Cover taps contribute to the streak counter. */
enum class ReactionSource {
    DOUBLE_TAP,
    COVER_TAP,
    MENU,
    PLAYBACK,
}

enum class ReactionType {
    LIKE,
    UNLIKE,
    DISLIKE,
    UNDISLIKE,
}

/**
 * Liked/disliked tracks, exposed as two read-only virtual playlists.
 *
 * Nothing is copied on disk: the playlists are built from this UID set every time the library is
 * asked for its playlists. The set is persisted as an ordered JSON array so the newest reactions
 * stay at the top.
 */
object ReactionState {
    private const val PREFS_NAME = "klyd_reactions"
    private const val KEY_LIKED = "liked"
    private const val KEY_DISLIKED = "disliked"

    data class Snapshot(
        val liked: Set<String>,
        val disliked: Set<String>,
    )

    @Volatile private var prefs: SharedPreferences? = null
    private val liked = LinkedHashSet<String>()
    private val disliked = LinkedHashSet<String>()

    private val _state = MutableStateFlow(Snapshot(emptySet(), emptySet()))
    val state: StateFlow<Snapshot> = _state.asStateFlow()

    private var lastDoubleTapUid: String? = null
    private var doubleTapLikeStreak = 0

    @Volatile var likesName: String = "Лайки"
        private set
    @Volatile var dislikesName: String = "Дизлайки"
        private set

    fun init(context: Context) {
        val loaded =
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = loaded
        appContext = context.applicationContext
        likesName = context.getString(R.string.lbl_likes_playlist)
        dislikesName = context.getString(R.string.lbl_dislikes_playlist)
        liked.clear()
        disliked.clear()
        readArray(loaded.getString(KEY_LIKED, null))?.let(liked::addAll)
        readArray(loaded.getString(KEY_DISLIKED, null))?.let(disliked::addAll)
        publish()
    }

    fun isLiked(uid: Music.UID): Boolean = uid.toString() in liked

    fun isDisliked(uid: Music.UID): Boolean = uid.toString() in disliked

    /**
     * Likes [song]. A double tap is deliberately idempotent: tapping the cover again on an
     * already liked track records another like (and grows the streak) instead of unliking it,
     * so returning to a previous track and liking it again works as expected. The song menu keeps
     * a toggle so the reaction can still be removed.
     */
    fun toggleLike(song: Song, playlist: String?, source: ReactionSource): Boolean {
        val uid = song.uid.toString()
        val wasLiked = uid in liked
        if (
            wasLiked &&
                source != ReactionSource.DOUBLE_TAP &&
                source != ReactionSource.COVER_TAP
        ) {
            liked.remove(uid)
            lastDoubleTapUid = null
            doubleTapLikeStreak = 0
            ReactionLog.record(event(song, playlist, ReactionType.UNLIKE, 0))
            persist()
            publish()
            return false
        }
        if (!wasLiked) {
            disliked.remove(uid)
            liked.add(uid)
        }
        val streak =
            when (source) {
                ReactionSource.DOUBLE_TAP -> 1
                ReactionSource.COVER_TAP -> {
                    if (lastDoubleTapUid == uid) doubleTapLikeStreak + 1 else 1
                }
                else -> 0
            }
        if (source == ReactionSource.DOUBLE_TAP || source == ReactionSource.COVER_TAP) {
            lastDoubleTapUid = uid
            doubleTapLikeStreak = streak
        } else {
            lastDoubleTapUid = null
            doubleTapLikeStreak = 0
        }
        ReactionLog.record(event(song, playlist, ReactionType.LIKE, streak))
        persist()
        publish()
        return true
    }

    /** Toggles a dislike. Returns true when the track ended up disliked, false when undisliked. */
    fun toggleDislike(song: Song, playlist: String?, source: ReactionSource): Boolean {
        val uid = song.uid.toString()
        val wasDisliked = uid in disliked
        if (wasDisliked) {
            disliked.remove(uid)
            ReactionLog.record(event(song, playlist, ReactionType.UNDISLIKE, 0))
        } else {
            liked.remove(uid)
            disliked.add(uid)
            lastDoubleTapUid = null
            doubleTapLikeStreak = 0
            ReactionLog.record(event(song, playlist, ReactionType.DISLIKE, 0))
        }
        persist()
        publish()
        return !wasDisliked
    }

    fun clear() {
        liked.clear()
        disliked.clear()
        lastDoubleTapUid = null
        doubleTapLikeStreak = 0
        prefs?.edit {
            remove(KEY_LIKED)
            remove(KEY_DISLIKED)
        }
        publish()
    }

    private fun event(
        song: Song,
        playlist: String?,
        type: ReactionType,
        streak: Int,
    ): ReactionLog.Event {
        val context = appContext ?: throw IllegalStateException("ReactionState is not initialized")
        return ReactionLog.Event(
            timeMs = System.currentTimeMillis(),
            uid = song.uid.toString(),
            title = song.name.resolve(context),
            artists = song.artists.resolveNames(context),
            playlist = playlist.orEmpty(),
            type = type,
            streak = streak,
        )
    }

    private fun publish() {
        _state.value = Snapshot(liked.toSet(), disliked.toSet())
    }

    private fun persist() {
        val shared = prefs ?: return
        shared.edit {
            putString(KEY_LIKED, JSONArray(liked.toList()).toString())
            putString(KEY_DISLIKED, JSONArray(disliked.toList()).toString())
        }
    }

    private fun readArray(raw: String?): List<String>? {
        if (raw.isNullOrBlank()) return null
        return try {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    array.optString(i).takeIf { it.isNotBlank() }?.let(::add)
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private var appContext: Context? = null
}

/** Append-only, capped reaction log used by the statistics screen and CSV export. */
object ReactionLog {
    private const val PREFS_NAME = "klyd_reaction_log"
    private const val KEY_EVENTS = "events"
    private const val MAX_EVENTS = 5000

    data class Event(
        val timeMs: Long,
        val uid: String,
        val title: String,
        val artists: String,
        val playlist: String,
        val type: ReactionType,
        val streak: Int,
    )

    private val io =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "klyd-reactions-io").apply { isDaemon = true }
        }
    private val events = ArrayList<Event>()
    @Volatile private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        val loaded =
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = loaded
        events.clear()
        val raw = loaded.getString(KEY_EVENTS, null) ?: return
        try {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                events.add(fromJson(array.getJSONObject(i)))
            }
        } catch (_: Exception) {
            // Corrupt log: start clean rather than blocking the player.
        }
    }

    fun record(event: Event) {
        synchronized(events) {
            events.add(event)
            while (events.size > MAX_EVENTS) events.removeAt(0)
        }
        persist()
    }

    fun snapshot(): List<Event> = synchronized(events) { events.toList() }

    fun clear() {
        synchronized(events) { events.clear() }
        prefs?.edit { remove(KEY_EVENTS) }
    }

    fun export(context: Context, name: String = "klyd-reactions.csv"): String? {
        val header = "time;type;track;artist;playlist;streak;uid"
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        val rows =
            snapshot().map { event ->
                listOf(
                    format.format(Date(event.timeMs)),
                    event.type.name,
                    event.title,
                    event.artists,
                    event.playlist,
                    event.streak.toString(),
                    event.uid,
                ).joinToString(";") { field -> "\"${field.replace("\"", "\"\"")}\"" }
            }
        val csv = (listOf(header) + rows).joinToString("\n")
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values =
                ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
            val uri =
                context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return null
            context.contentResolver.openOutputStream(uri)?.use { it.write(csv.toByteArray()) }
                ?: return null
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
            name
        } else {
            val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return null
            val file = File(dir, name)
            file.writeText(csv)
            file.absolutePath
        }
    }

    private fun persist() {
        val shared = prefs ?: return
        val payload =
            synchronized(events) {
                JSONArray().apply {
                    events.forEach { event -> put(event.toJson()) }
                }.toString()
            }
        io.execute { shared.edit { putString(KEY_EVENTS, payload).apply() } }
    }

    private fun Event.toJson() =
        JSONObject()
            .put("time", timeMs)
            .put("uid", uid)
            .put("title", title)
            .put("artists", artists)
            .put("playlist", playlist)
            .put("type", type.name)
            .put("streak", streak)

    private fun fromJson(json: JSONObject) =
        Event(
            timeMs = json.optLong("time", 0L),
            uid = json.optString("uid"),
            title = json.optString("title"),
            artists = json.optString("artists"),
            playlist = json.optString("playlist"),
            type =
                try {
                    ReactionType.valueOf(json.optString("type", ReactionType.LIKE.name))
                } catch (_: Exception) {
                    ReactionType.LIKE
                },
            streak = json.optInt("streak", 0),
        )
}
