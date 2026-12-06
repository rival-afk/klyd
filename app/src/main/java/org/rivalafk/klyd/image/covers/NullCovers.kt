/*
 * Copyright (c) 2024 Klyd Project
 * NullCovers.kt is part of Klyd.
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

import org.rivalafk.musikr.covers.Cover
import org.rivalafk.musikr.covers.CoverResult
import org.rivalafk.musikr.covers.MutableCovers
import org.rivalafk.musikr.covers.stored.CoverStorage
import org.rivalafk.musikr.fs.File
import org.rivalafk.musikr.metadata.Metadata

class NullCovers(private val storage: CoverStorage) : MutableCovers<NullCover> {
    override suspend fun obtain(id: String) = CoverResult.Hit(NullCover)

    override suspend fun create(file: File, metadata: Metadata) = CoverResult.Hit(NullCover)

    override suspend fun cleanup(excluding: Collection<Cover>) {
        storage.ls(setOf()).forEach { storage.rm(it) }
    }
}

data object NullCover : Cover {
    override val id = "null"

    override suspend fun open() = null
}
