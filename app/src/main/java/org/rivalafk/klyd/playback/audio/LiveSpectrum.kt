/*
 * Copyright (c) 2026 Klyd Project
 * LiveSpectrum.kt is part of Klyd.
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

package org.rivalafk.klyd.playback.audio

/** Latest 64 log-spaced spectrum bands, in 0..1 normalized dB. Read from the UI thread. */
object LiveSpectrum {
    const val BAND_COUNT = 64

    @Volatile private var current: FloatArray = FloatArray(BAND_COUNT)

    fun update(values: FloatArray) {
        current = values.copyOf()
    }

    fun read(): FloatArray = current
}
