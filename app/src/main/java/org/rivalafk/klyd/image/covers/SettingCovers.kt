/*
 * Copyright (c) 2024 Klyd Project
 * SettingCovers.kt is part of Klyd.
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

import android.content.Context
import android.graphics.Bitmap
import java.util.UUID
import javax.inject.Inject
import org.rivalafk.klyd.image.CoverMode
import org.rivalafk.klyd.image.ImageSettings
import org.rivalafk.musikr.covers.Cover
import org.rivalafk.musikr.covers.Covers
import org.rivalafk.musikr.covers.FDCover
import org.rivalafk.musikr.covers.MutableCovers
import org.rivalafk.musikr.covers.chained.ChainedCovers
import org.rivalafk.musikr.covers.chained.MutableChainedCovers
import org.rivalafk.musikr.covers.embedded.CoverIdentifier
import org.rivalafk.musikr.covers.embedded.EmbeddedCovers
import org.rivalafk.musikr.covers.fs.FSCovers
import org.rivalafk.musikr.covers.fs.MutableFSCovers
import org.rivalafk.musikr.covers.stored.Compress
import org.rivalafk.musikr.covers.stored.CoverStorage
import org.rivalafk.musikr.covers.stored.MutableStoredCovers
import org.rivalafk.musikr.covers.stored.NoTranscoding
import org.rivalafk.musikr.covers.stored.StoredCovers

interface SettingCovers {
    suspend fun mutate(context: Context, revision: UUID): MutableCovers<out Cover>

    companion object {
        suspend fun immutable(context: Context): Covers<FDCover> =
            ChainedCovers<FDCover, FDCover>(
                StoredCovers(CoverStorage.at(context.coversDir())),
                FSCovers(context),
                FolderCovers(context),
            )
    }
}

class SettingCoversImpl @Inject constructor(private val imageSettings: ImageSettings) :
    SettingCovers {
    override suspend fun mutate(context: Context, revision: UUID): MutableCovers<out Cover> {
        val coverStorage = CoverStorage.at(context.coversDir())
        val transcoding =
            when (imageSettings.coverMode) {
                CoverMode.OFF -> return NullCovers(coverStorage)
                CoverMode.SAVE_SPACE -> Compress(Bitmap.CompressFormat.JPEG, 500, 70)
                CoverMode.BALANCED -> Compress(Bitmap.CompressFormat.JPEG, 750, 85)
                CoverMode.HIGH_QUALITY -> Compress(Bitmap.CompressFormat.JPEG, 1000, 100)
                CoverMode.AS_IS -> NoTranscoding
            }
        val revisionedTranscoding = RevisionedTranscoding(revision, transcoding)
        val storedCovers =
            MutableStoredCovers(
                EmbeddedCovers(CoverIdentifier.md5()),
                coverStorage,
                revisionedTranscoding,
            )
        val fsCovers = MutableFSCovers(context)
        return MutableChainedCovers(storedCovers, fsCovers)
    }
}

private fun Context.coversDir() = filesDir.resolve("covers").apply { mkdirs() }
