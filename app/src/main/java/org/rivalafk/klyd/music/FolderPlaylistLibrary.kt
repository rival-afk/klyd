/*
 * Copyright (c) 2026 Klyd Project
 * FolderPlaylistLibrary.kt is part of Klyd.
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
import java.text.Normalizer
import java.util.UUID
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.rivalafk.klyd.image.covers.FolderCover
import org.rivalafk.klyd.image.covers.FolderCovers
import org.rivalafk.musikr.Album
import org.rivalafk.musikr.Artist
import org.rivalafk.musikr.Genre
import org.rivalafk.musikr.covers.CoverCollection
import org.rivalafk.musikr.Library
import org.rivalafk.musikr.Music
import org.rivalafk.musikr.MutableLibrary
import org.rivalafk.musikr.Playlist
import org.rivalafk.musikr.Song
import org.rivalafk.musikr.fs.Components
import org.rivalafk.musikr.fs.Format
import org.rivalafk.musikr.fs.Path
import org.rivalafk.musikr.fs.Volume
import org.rivalafk.musikr.tag.Name
import org.rivalafk.musikr.tag.interpret.Naming

/** The fixed root of the library: /storage/emulated/0/Music. */
val MusicRoot: Components = Components.parseUnix("Music")

/**
 * A [Library] decorator that treats direct subdirectories of [MusicRoot] as playlists.
 *
 * Covers are resolved as `cover.png` in the directory if present; otherwise a composition of the
 * covers of the four most recently added tracks in that directory.
 */
class FolderPlaylistLibrary private constructor(
    private val delegate: MutableLibrary,
    private val root: Components,
    private val scopedSongs: List<Song>,
    private val folderCovers: Map<Path, FolderCover?>,
) : MutableLibrary by delegate {
    private val naming = Naming.simple()
    private val songUids = scopedSongs.map { it.uid }.toSet()

    override val songs: Collection<Song>
        get() = scopedSongs

    override val albums: Collection<Album>
        get() =
            delegate.albums.mapNotNull { album ->
                val songs = album.songs.filter { it.uid in songUids }
                if (songs.isEmpty()) null else DedupedAlbum(album, songs)
            }

    override val artists: Collection<Artist>
        get() =
            delegate.artists.mapNotNull { artist ->
                val songs = artist.songs.filter { it.uid in songUids }
                if (songs.isEmpty()) null else DedupedArtist(artist, songs)
            }

    override val genres: Collection<Genre>
        get() =
            delegate.genres.mapNotNull { genre ->
                val songs = genre.songs.filter { it.uid in songUids }
                if (songs.isEmpty()) null else DedupedGenre(genre, songs)
            }

    override val playlists: Collection<Playlist> by lazy { buildPlaylists() }

    override fun empty() = scopedSongs.isEmpty()

    override fun findPlaylist(uid: Music.UID) = playlists.find { it.uid == uid }

    override fun findPlaylistByName(name: String) =
        playlists.find { it.name.raw.equals(name, ignoreCase = true) }

    // Folder playlists are read-only: edits would have no sensible on-disk representation here.
    override suspend fun createPlaylist(name: String, songs: List<Song>): MutableLibrary = this

    override suspend fun renamePlaylist(playlist: Playlist, name: String): MutableLibrary = this

    override suspend fun addToPlaylist(playlist: Playlist, songs: List<Song>): MutableLibrary = this

    override suspend fun rewritePlaylist(playlist: Playlist, songs: List<Song>): MutableLibrary = this

    override suspend fun deletePlaylist(playlist: Playlist): MutableLibrary = this

    private fun buildPlaylists(): List<Playlist> =
        scopedSongs
            .groupBy { it.path.directory }
            .map { (directory, songs) ->
                FolderPlaylist(
                    directory = directory,
                    name = naming.name(directory.name ?: "Unknown", null),
                    songs = songs.sortedByDescending { it.modifiedMs },
                    folderCover = folderCovers[directory],
                )
            }
            .sortedBy { it.name.raw }

    private class DedupedAlbum(base: Album, override val songs: List<Song>) : Album by base

    private class DedupedArtist(base: Artist, override val songs: List<Song>) : Artist by base

    private class DedupedGenre(base: Genre, override val songs: List<Song>) : Genre by base

    private class FolderPlaylist(
        directory: Path,
        override val name: Name.Known,
        override val songs: List<Song>,
        folderCover: FolderCover?,
    ) : Playlist {
        override val uid: Music.UID
            get() = uidValue

        override val durationMs = songs.sumOf { it.durationMs }

        override val covers: CoverCollection =
            folderCover?.let { CoverCollection.from(listOf(it)) }
                ?: CoverCollection.fromOrdered(
                    songs.sortedByDescending { it.modifiedMs }.take(4).mapNotNull { it.cover },
                )

        private val uidValue: Music.UID =
            requireNotNull(
                Music.UID.fromString(
                    "uap" +
                        UUID.nameUUIDFromBytes(
                            ("klyd-folder:" + directory.volume.mediaStoreName + ":" + directory.components.unixString)
                                .toByteArray(),
                        ),
                )
            ) { "Folder UID could not be constructed" }
    }

    companion object {
        /**
         * Scan the delegate library for mp3 files under the fixed root and resolve folder covers.
         */
        suspend fun create(context: Context, delegate: MutableLibrary, root: Components = MusicRoot) =
            withContext(Dispatchers.IO) {
                val isUnderRoot = { path: Path ->
                    path.volume is Volume.Internal &&
                        root.contains(path.components) &&
                        path.components.components.size > root.components.size + 1
                }
                val songs =
                    deduplicate(
                        delegate.songs.filter { isPlayable(it.format) && isUnderRoot(it.path) }
                    )
                val covers =
                    songs
                        .map { it.path.directory }
                        .distinct()
                        .associateWith { directory ->
                            FolderCovers.find(context, directory.components)
                        }
                FolderPlaylistLibrary(delegate, root, songs, covers)
            }

        /** MP3, M4A/AAC and Ogg (including Opus/Vorbis) are all playable folder tracks. */
        private fun isPlayable(format: Format): Boolean =
            when (format) {
                is Format.MPEG3,
                is Format.MPEG4,
                is Format.AAC,
                is Format.Ogg,
                is Format.Opus,
                is Format.Vorbis,
                -> true
                else -> false
            }

        private val marksRegex = Regex("\\p{M}+")
        private val punctuationRegex = Regex("[^\\p{L}\\p{N}]+")

        private fun normalize(value: String): String =
            Normalizer.normalize(value.lowercase(), Normalizer.Form.NFD)
                .replace(marksRegex, "")
                .replace('ё', 'е')
                .replace(punctuationRegex, "")

        private data class TrackKey(val title: String, val artists: String)

        private fun keyOf(song: Song) =
            TrackKey(
                title = normalize(song.name.raw),
                artists =
                    song.artists
                        .map { normalize((it.name as? Name.Known)?.raw.orEmpty()) }
                        .sorted()
                        .joinToString("|"),
            )

        private fun similar(a: String, b: String): Boolean {
            if (a == b) {
                return true
            }
            if (a.isEmpty() || b.isEmpty()) {
                return false
            }
            val maxLength = max(a.length, b.length)
            return levenshtein(a, b) <= max(1, maxLength / 10)
        }

        private fun levenshtein(a: String, b: String): Int {
            var previous = IntArray(b.length + 1) { it }
            var current = IntArray(b.length + 1)
            for (i in 1..a.length) {
                current[0] = i
                for (j in 1..b.length) {
                    val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                    current[j] =
                        minOf(
                            current[j - 1] + 1,
                            previous[j] + 1,
                            previous[j - 1] + cost,
                        )
                }
                val swap = previous
                previous = current
                current = swap
            }
            return previous[b.length]
        }

        /**
         * Keep one track per fuzzy (title, artists) pair. Higher bitrate/sample-rate/size wins.
         */
        private fun deduplicate(songs: List<Song>): List<Song> {
            val sorted =
                songs.sortedWith(
                    compareByDescending<Song> { it.bitrateKbps }
                        .thenByDescending { it.sampleRateHz }
                        .thenByDescending { it.size }
                        .thenByDescending { it.addedMs }
                )
            val kept = mutableListOf<Pair<Song, TrackKey>>()
            // Bucket by first normalized characters to avoid a full O(n^2) scan on large libraries.
            val buckets = mutableMapOf<String, MutableList<Pair<Song, TrackKey>>>()
            for (song in sorted) {
                val key = keyOf(song)
                val bucketKey = key.title.take(1) + "|" + key.artists.take(1)
                val bucket = buckets.getOrPut(bucketKey) { mutableListOf() }
                val duplicate =
                    bucket.any { (_, existing) ->
                        similar(existing.title, key.title) &&
                            similar(existing.artists, key.artists)
                    }
                if (!duplicate) {
                    val entry = song to key
                    bucket += entry
                    kept += entry
                }
            }
            return kept.map { it.first }
        }
    }
}
