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
import org.rivalafk.musikr.Music
import org.rivalafk.musikr.Song

/**
 * Small persistent map of "last played at" timestamps, keyed by [Music.UID]. Kept outside the
 * music index so sorting does not depend on a re-index.
 */
object LastPlayed {
    private const val PREFS_NAME = "klyd_last_played"

    @Volatile private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun mark(uid: Music.UID) {
        prefs?.edit()?.putLong(uid.toString(), System.currentTimeMillis())?.apply()
    }

    fun time(uid: Music.UID): Long = prefs?.getLong(uid.toString(), 0L) ?: 0L

    fun maxTime(songs: Collection<Song>): Long =
        songs.maxOfOrNull { time(it.uid) } ?: 0L
}
