/*
 * Copyright (c) 2026 Klyd Project
 * ListeningStats.kt is part of Klyd.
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
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.edit
import java.io.File
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import org.rivalafk.musikr.Music

/**
 * Persistent, year/hour-bucketed listening statistics.
 *
 * Everything is mirrored in memory once at startup: the stats screen then reads an already-sorted
 * list instead of iterating the whole SharedPreferences map every second, and all disk writes run
 * on a dedicated background thread rather than on the main thread.
 */
object ListeningStats {
    private const val PREFS_NAME = "klyd_listening_stats"
    private const val KEEP_YEARS = 5
    private const val META_PREFIX = "meta|"
    private const val PLAY_PREFIX = "plays|"
    private const val SEP = '\u0001'
    private const val FLUSH_DELAY_MS = 3000L

    @Volatile private var prefs: SharedPreferences? = null

    private val io =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "klyd-stats-io").apply { isDaemon = true }
        }
    private val pending = ConcurrentHashMap<String, Long>()
    private val pendingPlays = ConcurrentHashMap<String, Long>()
    private val metaCache = ConcurrentHashMap<String, String>()
    private val playCache = ConcurrentHashMap<String, Long>()
    private val durationCache = ConcurrentHashMap<String, Long>()
    private val liveEntries = ConcurrentHashMap<String, Entry>()
    private val handler = Handler(Looper.getMainLooper())
    private val flushRunnable = Runnable { flush() }

    @Volatile private var cachedSnapshot: List<Entry> = emptyList()
    @Volatile private var snapshotDirty = true

    data class Entry(
        val year: Int,
        val hour: Int,
        val uid: String,
        val title: String,
        val artists: String,
        val playlist: String,
        val durationMs: Long,
        val listenedMs: Long,
        val plays: Long,
    ) {
        fun estimatedPlays(): Long =
            if (durationMs > 0L) listenedMs / durationMs else plays

        val dayPart: DayPart
            get() =
                when (hour) {
                    in 5..11 -> DayPart.MORNING
                    in 12..17 -> DayPart.DAY
                    in 18..22 -> DayPart.EVENING
                    else -> DayPart.NIGHT
                }
    }

    enum class DayPart {
        MORNING,
        DAY,
        EVENING,
        NIGHT,
    }

    fun init(context: Context) {
        val loaded =
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = loaded
        pruneOldYears(loaded)
        loadCaches(loaded)
    }

    /** One-time parse of persisted stats. Never called on the hot path. */
    private fun loadCaches(shared: SharedPreferences) {
        val all = shared.all
        metaCache.clear()
        playCache.clear()
        durationCache.clear()
        liveEntries.clear()
        for ((key, value) in all) {
            when {
                key.startsWith(META_PREFIX) -> {
                    val metaKey = key.removePrefix(META_PREFIX)
                    val meta = value as? String ?: ""
                    metaCache[metaKey] = meta
                    val duration = meta.split(SEP, limit = 4).getOrNull(3)?.toLongOrNull() ?: 0L
                    if (duration > 0L) {
                        metaKey.split('|').getOrNull(1)?.let { durationCache[it] = duration }
                    }
                }
                key.startsWith(PLAY_PREFIX) ->
                    playCache[key] = (value as? Number)?.toLong() ?: 0L
            }
        }
        // Metadata must be fully loaded before entries are parsed (SharedPreferences order is arbitrary).
        for ((key, value) in all) {
            if (key.startsWith(META_PREFIX) || key.startsWith(PLAY_PREFIX) || value !is Long) continue
            val parts = key.split('|')
            if (parts.size == 3) liveEntries[key] = parseMeta(key, value)
        }
        snapshotDirty = true
    }

    /** Adds wall-clock listening time for [uid]. Huge jumps (app suspended) are ignored. */
    fun record(
        uid: Music.UID,
        title: String,
        artists: String,
        playlist: String?,
        durationMs: Long,
        deltaMs: Long,
    ) {
        if (deltaMs <= 0L || deltaMs > 10_000L) return
        val now = Calendar.getInstance()
        val key = "${now.get(Calendar.YEAR)}|$uid|${now.get(Calendar.HOUR_OF_DAY)}"
        pending[key] = (pending[key] ?: 0L) + deltaMs

        if (durationMs > 0L) durationCache[uid.toString()] = durationMs
        val existingDuration =
            metaCache[key]?.split(SEP, limit = 4)?.getOrNull(3)?.toLongOrNull() ?: 0L
        if (existingDuration <= 0L) {
            val meta =
                listOf(title, artists, playlist.orEmpty(), durationMs.toString())
                    .joinToString(SEP.toString()) { value ->
                        value.replace(SEP, ' ').replace('\n', ' ').replace('\r', ' ')
                    }
            metaCache[key] = meta
            val shared = prefs
            if (shared != null) {
                io.execute { shared.edit { putString(META_PREFIX + key, meta).apply() } }
            }
        }

        liveEntries[key] =
            liveEntries[key]?.let { it.copy(listenedMs = it.listenedMs + deltaMs) }
                ?: parseMeta(key, deltaMs)
        snapshotDirty = true
        scheduleFlush()
    }

    /** Counts one play of [uid] in the current year. */
    fun markPlay(uid: Music.UID) {
        val year = Calendar.getInstance().get(Calendar.YEAR)
        val playKey = PLAY_PREFIX + year + "|" + uid
        val count = (playCache[playKey] ?: 0L) + 1L
        playCache[playKey] = count
        pendingPlays[playKey] = (pendingPlays[playKey] ?: 0L) + 1L
        liveEntries.replaceAll { _, entry ->
            if (entry.year == year && entry.uid == uid.toString()) entry.copy(plays = count) else entry
        }
        snapshotDirty = true
        scheduleFlush()
    }

    private fun scheduleFlush() {
        handler.removeCallbacks(flushRunnable)
        handler.postDelayed(flushRunnable, FLUSH_DELAY_MS)
    }

    fun flush() {
        val shared = prefs ?: return
        val deltas = HashMap(pending)
        pending.clear()
        val plays = HashMap(pendingPlays)
        pendingPlays.clear()
        if (deltas.isEmpty() && plays.isEmpty()) return
        io.execute {
            val editor = shared.edit()
            deltas.forEach { (key, value) ->
                editor.putLong(key, (shared.getLong(key, 0L)) + value)
            }
            plays.forEach { (key, value) ->
                editor.putLong(key, (shared.getLong(key, 0L)) + value)
            }
            editor.apply()
        }
    }

    /** Current data including deltas that have not been flushed yet. */
    fun snapshot(): List<Entry> {
        if (snapshotDirty) {
            cachedSnapshot =
                liveEntries.values.sortedWith(
                    compareByDescending<Entry> { it.year }
                        .thenByDescending { it.listenedMs },
                )
            snapshotDirty = false
        }
        return cachedSnapshot
    }

    fun entries(): List<Entry> {
        flush()
        return snapshot()
    }

    fun export(
        context: Context,
        name: String = "klyd-listening-stats.csv",
        durationResolver: ((String) -> Long)? = null,
    ): String? {
        flush()
        val header =
            "year;hour;day_part;track;artist;playlist;duration_ms;plays;estimated_plays;listened_ms;listened_time"
        val rows =
            entries().map { entry ->
                val duration =
                    entry.durationMs.takeIf { it > 0L }
                        ?: durationResolver?.invoke(entry.uid)?.takeIf { it > 0L }
                        ?: 0L
                val estimatedPlays =
                    if (duration > 0L) entry.listenedMs / duration else entry.plays
                listOf(
                    entry.year.toString(),
                    entry.hour.toString(),
                    entry.dayPart.name,
                    entry.title,
                    entry.artists,
                    entry.playlist,
                    duration.toString(),
                    entry.plays.toString(),
                    estimatedPlays.toString(),
                    entry.listenedMs.toString(),
                    formatDurationLong(entry.listenedMs),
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

    fun clear() {
        pending.clear()
        pendingPlays.clear()
        liveEntries.clear()
        metaCache.clear()
        playCache.clear()
        durationCache.clear()
        cachedSnapshot = emptyList()
        snapshotDirty = false
        handler.removeCallbacks(flushRunnable)
        val shared = prefs
        if (shared != null) io.execute { shared.edit { clear().apply() } }
    }

    private fun parseMeta(key: String, value: Long): Entry {
        val parts = key.split('|')
        val year = parts.getOrNull(0)?.toIntOrNull() ?: 0
        val uid = parts.getOrNull(1).orEmpty()
        val hour = parts.getOrNull(2)?.toIntOrNull() ?: 0
        val fields = (metaCache[key] ?: "").split(SEP, limit = 4)
        val duration =
            fields.getOrNull(3)?.toLongOrNull()?.takeIf { it > 0L }
                ?: durationCache[uid]
                ?: 0L
        return Entry(
            year = year,
            hour = hour,
            uid = uid,
            title = fields.getOrNull(0).takeUnless { it.isNullOrEmpty() } ?: uid,
            artists = fields.getOrNull(1).orEmpty(),
            playlist = fields.getOrNull(2).orEmpty(),
            durationMs = duration,
            listenedMs = value,
            plays = playCache[PLAY_PREFIX + year + "|" + uid] ?: 0L,
        )
    }

    private fun pruneOldYears(shared: SharedPreferences) {
        val oldest = Calendar.getInstance().get(Calendar.YEAR) - KEEP_YEARS + 1
        val editor = shared.edit()
        var changed = false
        for (key in shared.all.keys) {
            val year =
                when {
                    key.startsWith(META_PREFIX) ->
                        key.removePrefix(META_PREFIX).split('|').first().toIntOrNull()
                    key.startsWith(PLAY_PREFIX) ->
                        key.removePrefix(PLAY_PREFIX).split('|').first().toIntOrNull()
                    else -> key.split('|').first().toIntOrNull()
                } ?: continue
            if (year < oldest) {
                editor.remove(key)
                changed = true
            }
        }
        if (changed) editor.apply()
    }

    /** Always HH:MM:SS so CSV rows can never be mistaken for 24 hours when they are 24 minutes. */
    fun formatDurationLong(ms: Long): String {
        val totalSeconds = ms / 1000
        return "%d:%02d:%02d".format(totalSeconds / 3600, (totalSeconds % 3600) / 60, totalSeconds % 60)
    }

    fun formatDuration(ms: Long): String {
        val totalSeconds = ms / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%d:%02d".format(minutes, seconds)
        }
    }
}
