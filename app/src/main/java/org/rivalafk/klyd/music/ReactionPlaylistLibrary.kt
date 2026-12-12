/*
 * Copyright (c) 2026 Klyd Project
 * ReactionPlaylistLibrary.kt is part of Klyd.
 */

package org.rivalafk.klyd.music

import java.util.UUID
import org.rivalafk.musikr.Music
import org.rivalafk.musikr.MutableLibrary
import org.rivalafk.musikr.Playlist
import org.rivalafk.musikr.Song
import org.rivalafk.musikr.covers.CoverCollection
import org.rivalafk.musikr.tag.Name
import org.rivalafk.musikr.tag.interpret.Naming

/**
 * Adds the "Liked" and "Disliked" virtual playlists on top of the folder-playlist library.
 *
 * The two playlists are read-only views over [ReactionState]; tracks are never copied.
 */
class ReactionPlaylistLibrary private constructor(
    private val delegate: MutableLibrary,
) : MutableLibrary by delegate {
    private val naming = Naming.simple()
    private val songByUid = delegate.songs.associateBy { it.uid }

    override val playlists: Collection<Playlist> by lazy {
        delegate.playlists + listOf(likesPlaylist(), dislikesPlaylist())
    }

    override fun findPlaylist(uid: Music.UID) = playlists.find { it.uid == uid }

    override fun findPlaylistByName(name: String) =
        playlists.find { it.name.raw.equals(name, ignoreCase = true) }

    // Virtual playlists cannot be edited: they are a projection of the reaction store.
    override suspend fun createPlaylist(name: String, songs: List<Song>): MutableLibrary = this

    override suspend fun renamePlaylist(playlist: Playlist, name: String): MutableLibrary = this

    override suspend fun addToPlaylist(playlist: Playlist, songs: List<Song>): MutableLibrary = this

    override suspend fun rewritePlaylist(playlist: Playlist, songs: List<Song>): MutableLibrary = this

    override suspend fun deletePlaylist(playlist: Playlist): MutableLibrary = this

    private fun likesPlaylist() =
        reactionPlaylist(
            uidSeed = "klyd-likes",
            name = ReactionState.likesName,
            uids = ReactionState.state.value.liked,
        )

    private fun dislikesPlaylist() =
        reactionPlaylist(
            uidSeed = "klyd-dislikes",
            name = ReactionState.dislikesName,
            uids = ReactionState.state.value.disliked,
        )

    private fun reactionPlaylist(
        uidSeed: String,
        name: String,
        uids: Set<String>,
    ): Playlist {
        val songs = uids.mapNotNull { songByUid[Music.UID.fromString(it) ?: return@mapNotNull null] }
        return ReactionPlaylist(
            uid = requireNotNull(
                Music.UID.fromString(
                    "uap" + UUID.nameUUIDFromBytes(uidSeed.toByteArray()),
                ),
            ),
            name = naming.name(name, null),
            songs = songs,
        )
    }

    private class ReactionPlaylist(
        override val uid: Music.UID,
        override val name: Name.Known,
        override val songs: List<Song>,
    ) : Playlist {
        override val durationMs = songs.sumOf { it.durationMs }

        override val covers: CoverCollection =
            CoverCollection.fromOrdered(songs.take(4).mapNotNull { it.cover })
    }

    companion object {
        fun wrap(base: MutableLibrary): MutableLibrary =
            if (base is ReactionPlaylistLibrary) base else ReactionPlaylistLibrary(base)

        /** Rebuild the virtual playlists from the current reaction state. */
        fun refresh(base: MutableLibrary): MutableLibrary =
            ReactionPlaylistLibrary(
                if (base is ReactionPlaylistLibrary) base.delegate else base,
            )
    }
}
