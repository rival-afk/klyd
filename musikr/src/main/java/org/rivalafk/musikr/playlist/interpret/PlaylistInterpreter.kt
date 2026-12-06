/*
 * Copyright (c) 2024 Klyd Project
 * PlaylistInterpreter.kt is part of Klyd.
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
 
package org.rivalafk.musikr.playlist.interpret

import org.rivalafk.musikr.Interpretation
import org.rivalafk.musikr.playlist.PlaylistFile
import org.rivalafk.musikr.playlist.PlaylistHandle
import org.rivalafk.musikr.tag.interpret.Naming

internal interface PlaylistInterpreter {
    fun interpret(file: PlaylistFile): PrePlaylist

    fun interpret(name: String, handle: PlaylistHandle): PostPlaylist

    companion object {
        fun new(interpretation: Interpretation): PlaylistInterpreter =
            PlaylistInterpreterImpl(interpretation.naming)
    }
}

private class PlaylistInterpreterImpl(private val naming: Naming) : PlaylistInterpreter {
    override fun interpret(file: PlaylistFile) =
        PrePlaylist(
            name = naming.name(file.name, null),
            rawName = file.name,
            handle = file.handle,
            songPointers = file.songPointers,
        )

    override fun interpret(name: String, handle: PlaylistHandle): PostPlaylist =
        PostPlaylist(name = naming.name(name, null), rawName = name, handle = handle)
}
