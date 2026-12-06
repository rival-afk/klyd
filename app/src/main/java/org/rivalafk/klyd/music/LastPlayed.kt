/*
 * Copyright (c) 2026 Klyd Project
 * LastPlayed.kt is part of Klyd.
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

import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.ConcurrentHashMap
import org.rivalafk.musikr.Music
import org.rivalafk.musikr.Song

/**
 * Small persistent map of "last played at" timestamps, keyed by [Music.UID].
 *
 * The full map is kept in memory so list sorting does not hit SharedPreferences thousands of times
 * on the main thread.
 */
object LastPlayed {
    private const val PREFS_NAME = "klyd_last_played"

    @Volatile private var prefs: SharedPreferences? = null
    private val times = ConcurrentHashMap<String, Long>()

    fun init(context: Context) {
        val loaded = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = loaded
        times.clear()
        loaded.all.forEach { (key, value) ->
            if (value is Long) {
                times[key] = value
            }
        }
    }

    fun mark(uid: Music.UID) {
        val key = uid.toString()
        val now = System.currentTimeMillis()
        times[key] = now
        prefs?.edit()?.putLong(key, now)?.apply()
    }

    fun time(uid: Music.UID): Long = times[uid.toString()] ?: 0L

    fun maxTime(songs: Collection<Song>): Long =
        songs.maxOfOrNull { time(it.uid) } ?: 0L
}
