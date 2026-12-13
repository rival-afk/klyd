/*
 * Copyright (c) 2026 Klyd Project
 * CoverPalette.kt is part of Klyd.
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

package org.rivalafk.klyd.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.ColorUtils
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.size.Size
import coil3.toBitmap
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.rivalafk.musikr.covers.Cover

/**
 * Extracts a single representative color from album art.
 *
 * The color is used to tint the like heart, so it prefers saturated, readable mid-tones over the
 * exact most common pixel (which is often a black or white border). No external palette library is
 * required.
 */
object CoverPalette {
    private const val SAMPLE_SIZE = 96
    private const val HUE_BINS = 12
    private const val MAX_SAMPLES = 48

    /** Load [cover] at a small size and return a color sampled from it, or null on failure. */
    suspend fun dominantColor(
        context: Context,
        imageLoader: ImageLoader,
        cover: Cover?,
    ): Int? {
        if (cover == null) return null
        return withContext(Dispatchers.IO) {
            val request =
                ImageRequest.Builder(context)
                    .data(cover)
                    .size(Size(SAMPLE_SIZE, SAMPLE_SIZE))
                    .allowHardware(false)
                    .build()
            val bitmap =
                try {
                    imageLoader.execute(request).image?.toBitmap()
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    null
                } ?: return@withContext null
            dominantColor(bitmap)
        }
    }

    /** Pick a vivid, mid-tone color from [bitmap]. Returns null for fully transparent images. */
    fun dominantColor(bitmap: Bitmap): Int? {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return null

        val weights = FloatArray(HUE_BINS)
        val reds = FloatArray(HUE_BINS)
        val greens = FloatArray(HUE_BINS)
        val blues = FloatArray(HUE_BINS)
        var gray: Int? = null

        val stepX = max(1, width / MAX_SAMPLES)
        val stepY = max(1, height / MAX_SAMPLES)
        val hsv = FloatArray(3)

        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                val pixel = bitmap.getPixel(x, y)
                if (Color.alpha(pixel) >= ALPHA_THRESHOLD) {
                    Color.colorToHSV(pixel, hsv)
                    val saturation = hsv[1]
                    val value = hsv[2]
                    if (value >= MIN_VALUE) {
                        if (saturation < MIN_SATURATION) {
                            if (gray == null) gray = pixel
                        } else {
                            val bin =
                                (hsv[0] / (360f / HUE_BINS))
                                    .toInt()
                                    .coerceIn(0, HUE_BINS - 1)
                            val weight = saturation * value
                            weights[bin] += weight
                            reds[bin] += Color.red(pixel) * weight
                            greens[bin] += Color.green(pixel) * weight
                            blues[bin] += Color.blue(pixel) * weight
                        }
                    }
                }
                x += stepX
            }
            y += stepY
        }

        var best = -1
        for (i in 0 until HUE_BINS) {
            if (weights[i] > 0f && (best < 0 || weights[i] > weights[best])) {
                best = i
            }
        }

        val base =
            if (best < 0) {
                gray
            } else {
                val weight = weights[best]
                Color.rgb(
                    (reds[best] / weight).toInt().coerceIn(0, 255),
                    (greens[best] / weight).toInt().coerceIn(0, 255),
                    (blues[best] / weight).toInt().coerceIn(0, 255),
                )
            } ?: return null

        return normalize(base)
    }

    /**
     * Nudge a sampled color into a comfortable range: enough chroma to read as accent,
     * but not so bright that it disappears on a light surface.
     */
    fun normalize(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[1] = (hsv[1] * 1.12f).coerceIn(0.35f, 0.9f)
        hsv[2] = hsv[2].coerceIn(0.55f, 0.9f)
        return Color.HSVToColor(hsv)
    }

    /** Adjust [color] until it has at least [minContrast] against [background]. */
    fun ensureContrast(
        color: Int,
        background: Int,
        minContrast: Float = 3f,
    ): Int {
        if (ColorUtils.calculateContrast(color, background) >= minContrast) {
            return color
        }
        val lighten = ColorUtils.calculateLuminance(background) < 0.5
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        var candidate = color
        var attempts = 0
        while (ColorUtils.calculateContrast(candidate, background) < minContrast &&
            attempts < MAX_CONTRAST_STEPS) {
            hsv[2] =
                (hsv[2] + if (lighten) LUMINANCE_STEP else -LUMINANCE_STEP)
                    .coerceIn(0.15f, 0.95f)
            candidate = Color.HSVToColor(hsv)
            attempts++
        }
        return candidate
    }

    private const val ALPHA_THRESHOLD = 200
    private const val MIN_VALUE = 0.12f
    private const val MIN_SATURATION = 0.12f
    private const val MAX_CONTRAST_STEPS = 20
    private const val LUMINANCE_STEP = 0.04f
}
