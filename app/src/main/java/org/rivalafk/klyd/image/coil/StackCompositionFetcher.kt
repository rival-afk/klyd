/*
 * Copyright (c) 2024 Klyd Project
 * StackCompositionFetcher.kt is part of Klyd.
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
 
package org.rivalafk.klyd.image.coil

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import androidx.annotation.ColorInt
import androidx.core.graphics.createBitmap
import coil3.ImageLoader
import coil3.fetch.Fetcher
import coil3.key.Keyer as CoilKeyer
import coil3.request.Options
import coil3.size.Size
import javax.inject.Inject
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random
import org.rivalafk.musikr.covers.CoverCollection

data class StackCoverComposition(
    override val covers: CoverCollection,
    val cornerRadiusRatio: Float,
    override val seed: Int,
    @ColorInt val backgroundColor: Int,
) : CoverComposition

/**
 * A fetcher that stacks covers towards the upper left corner, creating an orderly feeling. Used for
 * playlists.
 *
 * @author rival-afk (rival-afk)
 */
class StackCompositionFetcher
private constructor(context: Context, val data: StackCoverComposition, size: Size) :
    CoverCompositionFetcher(context, data, size) {
    private val gapPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = data.backgroundColor
            style = Paint.Style.FILL
        }

    private val coverPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            // Use the background color for the mask so anti-aliased edges blend
            // toward it, avoiding dark/light fringing artifacts
            color = data.backgroundColor
        }

    override fun compose(bitmaps: List<Bitmap>, size: Int, random: Random): Bitmap {
        val sizef = size.toFloat()
        val gap = max(sizef * 0.018f, 2f)
        val cell = (sizef - gap * 3f) / 2f
        val result = createBitmap(size, size)
        val canvas = Canvas(result)
        canvas.drawColor(data.backgroundColor)
        for (index in 0 until 4) {
            val bitmap = bitmaps[index % bitmaps.size]
            val column = index % 2
            val row = index / 2
            val left = gap + column * (cell + gap)
            val top = gap + row * (cell + gap)
            drawBitmapCover(
                canvas,
                bitmap,
                RectF(left, top, left + cell, top + cell),
                coverPaint,
            )
        }
        return result
    }

    class Factory @Inject constructor() : Fetcher.Factory<StackCoverComposition> {
        override fun create(
            data: StackCoverComposition,
            options: Options,
            imageLoader: ImageLoader,
        ) = StackCompositionFetcher(options.context, data, options.size)
    }

    class Keyer @Inject constructor() : CoilKeyer<StackCoverComposition> {
        override fun key(data: StackCoverComposition, options: Options): String {
            val config = "${data.cornerRadiusRatio}.${data.seed}.${data.backgroundColor}"
            return "s:${data.covers.hashCode()}.${options.size.width}.${options.size.height}.$config"
        }
    }
}
