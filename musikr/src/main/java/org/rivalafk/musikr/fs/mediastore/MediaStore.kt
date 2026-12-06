/*
 * Copyright (c) 2025 Klyd Project
 * MediaStore.kt is part of Klyd.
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
 
package org.rivalafk.musikr.fs.mediastore

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore as AOSPMediaStore
import androidx.core.database.getStringOrNull
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import org.rivalafk.musikr.fs.AddedMs
import org.rivalafk.musikr.fs.FS
import org.rivalafk.musikr.fs.FSUpdate
import org.rivalafk.musikr.fs.File
import org.rivalafk.musikr.fs.Location
import org.rivalafk.musikr.fs.Components
import org.rivalafk.musikr.fs.path.MediaStorePathInterpreter
import org.rivalafk.musikr.fs.path.VolumeManager
import org.rivalafk.musikr.fs.saf.contentResolverSafe
import org.rivalafk.musikr.fs.saf.useQuery
import org.rivalafk.musikr.fs.track.LocationObserver
import org.rivalafk.musikr.util.tryAsyncWith

/**
 * MediaStore implementation of [FS] that queries the Android MediaStore database for audio files
 * and yields them as [File] instances.
 */
class MediaStore
private constructor(
    private val context: Context,
    private val volumeManager: VolumeManager,
    private val query: Query,
) : FS {
    private val pathInterpreterFactory = MediaStorePathInterpreter.Factory.from(volumeManager)

    @OptIn(ExperimentalCoroutinesApi::class)
    override suspend fun explore(files: Channel<File>): Deferred<Result<Unit>> = coroutineScope {
        tryAsyncWith(files, Dispatchers.IO) { channel ->
            val projection = BASE_PROJECTION + pathInterpreterFactory.projection
            var selector = BASE_SELECTOR
            val args = mutableListOf<String>()

            // Filter out audio that is not music, if enabled
            if (query.excludeNonMusic) {
                selector += " AND ${AOSPMediaStore.Audio.AudioColumns.IS_MUSIC}=1"
            }

            // Handle include/exclude directories
            when (query.mode) {
                FilterMode.INCLUDE -> {
                    val pathSelector =
                        pathInterpreterFactory.createSelector(query.filtered.map { it.path })
                    if (pathSelector != null) {
                        selector += " AND (${pathSelector.template})"
                        args.addAll(pathSelector.args)
                    }
                }
                FilterMode.EXCLUDE -> {
                    val pathSelector =
                        pathInterpreterFactory.createSelector(query.filtered.map { it.path })
                    if (pathSelector != null) {
                        selector += " AND NOT (${pathSelector.template})"
                        args.addAll(pathSelector.args)
                    }
                }
            }

            // Restrict the scan to a fixed root (e.g. Music on internal storage).
            query.root?.let { root ->
                selector +=
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        " AND ${AOSPMediaStore.Audio.AudioColumns.RELATIVE_PATH} LIKE ?"
                    } else {
                        " AND ${AOSPMediaStore.Audio.Media.DATA} LIKE ?"
                    }
                args.add(
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        "${root.unixString}%"
                    } else {
                        "%/${root.unixString}/%"
                    }
                )
            }

            // Collect all files and track unique directories
            val allFiles = mutableListOf<File>()

            context.contentResolverSafe.useQuery(
                AOSPMediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selector,
                args.toTypedArray(),
            ) { cursor ->
                val pathInterpreter = pathInterpreterFactory.wrap(cursor)
                val idIndex = cursor.getColumnIndexOrThrow(AOSPMediaStore.Audio.AudioColumns._ID)
                val mimeTypeIndex =
                    cursor.getColumnIndexOrThrow(AOSPMediaStore.Audio.AudioColumns.MIME_TYPE)
                val sizeIndex = cursor.getColumnIndexOrThrow(AOSPMediaStore.Audio.AudioColumns.SIZE)
                val dateAddedIndex =
                    cursor.getColumnIndexOrThrow(AOSPMediaStore.Audio.AudioColumns.DATE_ADDED)
                val dateModifiedIndex =
                    cursor.getColumnIndexOrThrow(AOSPMediaStore.Audio.AudioColumns.DATE_MODIFIED)

                while (cursor.moveToNext()) {
                    val path = pathInterpreter.extract() ?: continue

                    val id = cursor.getLong(idIndex)
                    val uri =
                        Uri.withAppendedPath(
                            AOSPMediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                            id.toString(),
                        )
                    val mimeType = cursor.getStringOrNull(mimeTypeIndex) ?: "audio/*"
                    val size = cursor.getLong(sizeIndex)
                    val dateAdded = cursor.getLong(dateAddedIndex) * 1000 // Convert to milliseconds
                    val dateModified =
                        cursor.getLong(dateModifiedIndex) * 1000 // Convert to milliseconds

                    // Create file with empty deferred parent
                    val deviceFile =
                        File(
                            uri = uri,
                            path = path,
                            modifiedMs = dateModified,
                            mimeType = mimeType,
                            size = size,
                            addedMs = ForwardDateAdded(dateAdded),
                            parent = null,
                        )

                    allFiles.add(deviceFile)
                    channel.send(deviceFile)
                }
            }
        }
    }

    override fun track(): Flow<FSUpdate> = callbackFlow {
        val observer =
            LocationObserver(context, AOSPMediaStore.Audio.Media.EXTERNAL_CONTENT_URI) {
                trySend(FSUpdate.LocationChanged(null))
            }
        awaitClose { observer.release() }
    }

    data class Query(
        val mode: FilterMode,
        val filtered: List<Location.Unopened>,
        val excludeNonMusic: Boolean,
        /** If set, only files under this path relative to the volume root are returned. */
        val root: Components? = null,
    )

    enum class FilterMode {
        INCLUDE,
        EXCLUDE,
    }

    private class ForwardDateAdded(val dateAdded: Long) : AddedMs {
        override suspend fun resolve() = dateAdded
    }

    companion object {
        fun from(context: Context, query: Query) =
            MediaStore(
                context = context,
                volumeManager = VolumeManager.from(context),
                query = query,
            )

        /**
         * The base selector that works across all versions of android. Excludes files with zero
         * size.
         */
        private const val BASE_SELECTOR = "NOT ${AOSPMediaStore.Audio.Media.SIZE}=0"

        /** The base projection that works across all versions of android. */
        private val BASE_PROJECTION =
            arrayOf(
                AOSPMediaStore.Audio.AudioColumns._ID,
                AOSPMediaStore.Audio.AudioColumns.DATE_ADDED,
                AOSPMediaStore.Audio.AudioColumns.DATE_MODIFIED,
                AOSPMediaStore.Audio.AudioColumns.SIZE,
                AOSPMediaStore.Audio.AudioColumns.MIME_TYPE,
            )
    }
}
