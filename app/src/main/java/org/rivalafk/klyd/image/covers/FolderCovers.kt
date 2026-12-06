/*
 * Copyright (c) 2026 Klyd Project
 * FolderCovers.kt is part of Klyd.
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

package org.rivalafk.klyd.image.covers

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.rivalafk.musikr.covers.CoverResult
import org.rivalafk.musikr.covers.Covers
import org.rivalafk.musikr.covers.FDCover
import org.rivalafk.musikr.fs.Components

/** A cover backed by a `cover.png` file inside a playlist folder. */
class FolderCover(private val context: Context, private val uri: Uri) : FDCover {
    override val id: String
        get() = "$PREFIX$uri"

    override suspend fun open(): InputStream? =
        withContext(Dispatchers.IO) {
            try {
                context.contentResolver.openInputStream(uri)
            } catch (e: Exception) {
                null
            }
        }

    override suspend fun fd(): ParcelFileDescriptor? =
        withContext(Dispatchers.IO) {
            try {
                context.contentResolver.openFileDescriptor(uri, "r")
            } catch (e: Exception) {
                null
            }
        }

    override fun equals(other: Any?) = other is FolderCover && id == other.id

    override fun hashCode() = id.hashCode()

    companion object {
        const val PREFIX = "kfc:"
    }
}

/** Looks up folder covers by ID and resolves `cover.png` of a playlist directory. */
class FolderCovers(private val context: Context) : Covers<FDCover> {
    override suspend fun obtain(id: String): CoverResult<FDCover> =
        if (id.startsWith(FolderCover.PREFIX)) {
            CoverResult.Hit(FolderCover(context, Uri.parse(id.removePrefix(FolderCover.PREFIX))))
        } else {
            CoverResult.Miss()
        }

    companion object {
        /**
         * Find the `cover.png` in the given directory (relative to the volume root). Requires
         * image read permission on Android 13+.
         */
        fun find(context: Context, directory: Components): FolderCover? {
            val path = directory.unixString
            val projection = arrayOf(MediaStore.Images.Media._ID)
            val selection: String
            val args: Array<String>
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                selection =
                    "${MediaStore.Images.Media.DISPLAY_NAME}=? AND ${MediaStore.Images.Media.RELATIVE_PATH}=?"
                args = arrayOf(COVER_NAME, "$path/")
            } else {
                selection = "${MediaStore.Images.Media.DATA} LIKE ?"
                args = arrayOf("%/$path/$COVER_NAME")
            }
            try {
                context.contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    args,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val id =
                            cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID))
                        return FolderCover(
                            context,
                            ContentUris.withAppendedId(
                                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                                id,
                            ),
                        )
                    }
                }
            } catch (e: Exception) {
                // Missing image permission or an unavailable MediaStore: fall back to track art.
                return null
            }
            return null
        }

        private const val COVER_NAME = "cover.png"
    }
}
