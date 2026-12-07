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
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.edit
import java.io.File
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap
import org.rivalafk.musikr.Music

/**
 * Persistent, year-bucketed listening statistics.
 *
 * Only the last five years are kept. Writes are debounced so playback never touches disk on the
 * audio/position update path.
 */
object ListeningStats {
    private const val PREFS_NAME = "klyd_listening_stats"
    private const val KEEP_YEARS = 5
    private const val META_PREFIX = "meta|"
    private const val SEP = '\u0001'
    private const val FLUSH_DELAY_MS = 3000L

    @Volatile private var prefs: android.content.SharedPreferences? = null

    private val pending = ConcurrentHashMap<String, Long>()
    private val handler = Handler(Looper.getMainLooper())
    private val flushRunnable = Runnable { flush() }

    data class Entry(
        val year: Int,
        val uid: String,
        val title: String,
        val artists: String,
        val playlist: String,
        val listenedMs: Long,
    )

    fun init(context: Context) {
        val loaded =
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = loaded
        pruneOldYears(loaded)
    }

    /** Adds listened time for [uid]. Huge jumps are seeks, not listening, and are ignored. */
    fun record(
        uid: Music.UID,
        title: String,
        artists: String,
        playlist: String?,
        deltaMs: Long,
    ) {
        if (deltaMs <= 0L || deltaMs > 15_000L) return
        val year = currentYear()
        val key = "$year|$uid"
        pending[key] = (pending[key] ?: readMs(key)) + deltaMs

        val shared = prefs ?: return
        if (!shared.contains(META_PREFIX + key)) {
            val meta =
                listOf(title, artists, playlist.orEmpty())
                    .joinToString(SEP.toString()) { value ->
                        value.replace(SEP, ' ').replace('\n', ' ').replace('\r', ' ')
                    }
            shared.edit { putString(META_PREFIX + key, meta).apply() }
        }

        handler.removeCallbacks(flushRunnable)
        handler.postDelayed(flushRunnable, FLUSH_DELAY_MS)
    }

    /** Forces any pending deltas to disk. Safe to call from a settings screen before export. */
    fun flush() {
        val shared = prefs ?: return
        if (pending.isEmpty()) return
        val editor = shared.edit()
        pending.forEach { (key, value) -> editor.putLong(key, value) }
        pending.clear()
        editor.apply()
    }

    fun entries(): List<Entry> {
        flush()
        val shared = prefs ?: return emptyList()
        val result = mutableListOf<Entry>()
        for ((key, value) in shared.all) {
            if (value !is Long || key.startsWith(META_PREFIX)) continue
            val parts = key.split('|', limit = 2)
            if (parts.size != 2) continue
            val year = parts[0].toIntOrNull() ?: continue
            val meta = shared.getString(META_PREFIX + key, "") ?: ""
            val fields = meta.split(SEP, limit = 3)
            result += Entry(
                year = year,
                uid = parts[1],
                title = fields.getOrNull(0).takeUnless { it.isNullOrEmpty() } ?: parts[1],
                artists = fields.getOrNull(1).orEmpty(),
                playlist = fields.getOrNull(2).orEmpty(),
                listenedMs = value,
            )
        }
        return result.sortedWith(compareByDescending<Entry> { it.year }.thenByDescending { it.listenedMs })
    }

    /** Aggregates raw entries into a CSV and writes it to Downloads. Returns the display name. */
    fun export(context: Context, name: String = "klyd-listening-stats.csv"): String? {
        flush()
        val header = "year;track;artist;playlist;listened_ms;listened_time"
        val rows =
            entries().map { entry ->
                listOf(
                    entry.year.toString(),
                    entry.title,
                    entry.artists,
                    entry.playlist,
                    entry.listenedMs.toString(),
                    formatDuration(entry.listenedMs),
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
            val dir =
                context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return null
            val file = File(dir, name)
            file.writeText(csv)
            file.absolutePath
        }
    }

    fun clear() {
        pending.clear()
        handler.removeCallbacks(flushRunnable)
        prefs?.edit { clear().apply() }
    }

    private fun readMs(key: String): Long = prefs?.getLong(key, 0L) ?: 0L

    private fun currentYear(): Int = Calendar.getInstance().get(Calendar.YEAR)

    private fun pruneOldYears(shared: android.content.SharedPreferences) {
        val oldest = currentYear() - KEEP_YEARS + 1
        val editor = shared.edit()
        var changed = false
        for (key in shared.all.keys) {
            val yearKey = key.removePrefix(META_PREFIX).split('|', limit = 2).first()
            val year = yearKey.toIntOrNull() ?: continue
            if (year < oldest) {
                editor.remove(key)
                changed = true
            }
        }
        if (changed) editor.apply()
    }

    private fun formatDuration(ms: Long): String {
        val totalSeconds = ms / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return "%d:%02d:%02d".format(hours, minutes, seconds)
    }
}
