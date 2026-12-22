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
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.ColorUtils
import com.google.android.material.R as MR
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.rivalafk.klyd.util.getAttrColorCompat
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
                    .size(SAMPLE_SIZE)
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
                    if (value >= MIN_VALUE && saturation >= MIN_SATURATION) {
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
        if (best < 0) {
            // Grayscale art has no meaningful hue; let the caller fall back to the theme accent.
            return null
        }

        val weight = weights[best]
        val base =
            Color.rgb(
                (reds[best] / weight).toInt().coerceIn(0, 255),
                (greens[best] / weight).toInt().coerceIn(0, 255),
                (blues[best] / weight).toInt().coerceIn(0, 255),
            )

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


    /** The cover's dominant hue, used as the seed for the player's OKLCH palette. */
    data class CoverSeed(val hueDegrees: Float)

    /** All colors the playback UI derives from the cover. */
    data class PlayerPalette(
        val card: Int,
        val text: Int,
        val soft: Int,
        val main: Int,
        val onMain: Int,
        val side: Int,
        val line: Int,
    )

    /**
     * App-wide Material color roles derived from the same cover seed as [PlayerPalette].
     * Keeping the standard role names lets existing theme attributes be remapped onto these
     * values without recreating the activity when the track changes.
     */
    data class AppPalette(
        val surface: Int,
        val surfaceDim: Int,
        val containerLowest: Int,
        val containerLow: Int,
        val container: Int,
        val containerHigh: Int,
        val containerHighest: Int,
        val surfaceVariant: Int,
        val text: Int,
        val textSoft: Int,
        val primary: Int,
        val onPrimary: Int,
        val primaryContainer: Int,
        val onPrimaryContainer: Int,
        val secondary: Int,
        val onSecondary: Int,
        val secondaryContainer: Int,
        val onSecondaryContainer: Int,
        val tertiary: Int,
        val onTertiary: Int,
        val tertiaryContainer: Int,
        val onTertiaryContainer: Int,
        val outline: Int,
        val outlineVariant: Int,
    )

    /** Load [cover] and extract its dominant hue. */
    suspend fun seed(
        context: Context,
        imageLoader: ImageLoader,
        cover: Cover?,
    ): CoverSeed? {
        if (cover == null) return null
        return withContext(Dispatchers.IO) {
            val request =
                ImageRequest.Builder(context)
                    .data(cover)
                    .size(SAMPLE_SIZE)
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
            seed(bitmap)
        }
    }

    /**
     * Convert sampled pixels to OKLab, discard near-grayscale pixels, and vote into 36
     * ten-degree hue bins weighted by chroma. A minimum share of chromatic pixels is required so
     * a nearly white or greyscale cover with a tiny coloured detail/noise stays neutral instead of
     * painting the UI with that detail's hue.
     */
    fun seed(bitmap: Bitmap): CoverSeed? {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return null
        val bins = 36
        val weights = FloatArray(bins)
        val sumA = FloatArray(bins)
        val sumB = FloatArray(bins)
        val stepX = max(1, width / MAX_SAMPLES)
        val stepY = max(1, height / MAX_SAMPLES)
        var sampled = 0
        var chromatic = 0
        var chromaTotal = 0f
        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                val pixel = bitmap.getPixel(x, y)
                if (Color.alpha(pixel) >= ALPHA_THRESHOLD) {
                    sampled++
                    val r = linear(Color.red(pixel) / 255f)
                    val g = linear(Color.green(pixel) / 255f)
                    val b = linear(Color.blue(pixel) / 255f)
                    val l = 0.4122214708f * r + 0.5363325363f * g + 0.0514459929f * b
                    val m = 0.2119034982f * r + 0.6806995451f * g + 0.1073969566f * b
                    val s = 0.0883024619f * r + 0.2817188376f * g + 0.6299787005f * b
                    val l_ = cbrt(l.toDouble()).toFloat()
                    val m_ = cbrt(m.toDouble()).toFloat()
                    val s_ = cbrt(s.toDouble()).toFloat()
                    val a = 1.9779984951f * l_ - 2.4285922050f * m_ + 0.4505937099f * s_
                    val bb = 0.0259040371f * l_ + 0.7827717662f * m_ - 0.8086757660f * s_
                    val chroma = sqrt(a * a + bb * bb)
                    chromaTotal += chroma
                    if (chroma >= MIN_SEED_CHROMA) {
                        chromatic++
                        var hue = Math.toDegrees(atan2(bb, a).toDouble()).toFloat()
                        if (hue < 0f) hue += 360f
                        val bin = (hue / 10f).toInt().coerceIn(0, bins - 1)
                        // Favour vivid pixels so a small saturated detail cannot outvote a
                        // mostly neutral cover, while still keeping anti-aliased edges from
                        // steering the hue toward an arbitrary neighbour.
                        val weight = chroma * chroma
                        weights[bin] += weight
                        sumA[bin] += a * chroma
                        sumB[bin] += bb * chroma
                    }
                }
                x += stepX
            }
            y += stepY
        }
        if (sampled == 0) return null
        if (chromaTotal / sampled < MIN_MEAN_CHROMA) return null
        if (chromatic.toFloat() / sampled < MIN_CHROMATIC_SHARE) return null
        var best = -1
        var bestScore = 0f
        for (i in 0 until bins) {
            val score =
                weights[(i + bins - 1) % bins] +
                    weights[i] +
                    weights[(i + 1) % bins]
            if (score > bestScore) {
                bestScore = score
                best = i
            }
        }
        if (best < 0 || bestScore <= 0f) return null
        val prev = (best + bins - 1) % bins
        val next = (best + 1) % bins
        val hueX = sumA[prev] + sumA[best] + sumA[next]
        val hueY = sumB[prev] + sumB[best] + sumB[next]
        var hue = Math.toDegrees(atan2(hueY, hueX).toDouble()).toFloat()
        if (hue < 0f) hue += 360f
        return CoverSeed(hue)
    }

    /**
     * Derive the player palette from the cover's seed hue. In light mode the formulas mirror
     * player.html's relative OKLCH tokens; dark mode uses the same hue with inverted lightness.
     */
    fun playerPalette(seed: CoverSeed?, context: Context): PlayerPalette {
        if (seed == null) return fallbackPalette(context)
        val dark =
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        val h = seed.hueDegrees
        return if (!dark) {
            PlayerPalette(
                card = oklch(0.91f, 0.052f, h),
                text = oklch(0.25f, 0.052f, h),
                soft = oklch(0.43f, 0.0585f, h),
                main = oklch(0.45f, 0.1235f, h),
                onMain = oklch(0.97f, 0.0195f, h),
                side = oklch(0.81f, 0.0975f, h),
                line = oklch(0.77f, 0.078f, h),
            )
        } else {
            val baseCard = context.getAttrColorCompat(MR.attr.colorSurfaceContainerLow).defaultColor
            val black = ColorUtils.calculateLuminance(baseCard) < 0.015
            PlayerPalette(
                card = oklch(if (black) 0.08f else 0.17f, 0.025f, h),
                text = oklch(0.94f, 0.018f, h),
                soft = oklch(0.78f, 0.036f, h),
                main = oklch(0.80f, 0.115f, h),
                onMain = oklch(0.16f, 0.02f, h),
                side = oklch(0.25f, 0.045f, h),
                line = oklch(0.37f, 0.05f, h),
            )
        }
    }

    /**
     * Build the app-wide palette. When the cover has no reliable hue the exact monochrome theme
     * colors are returned, so near-white/greyscale artwork leaves the app neutral.
     */
    fun appPalette(seed: CoverSeed?, context: Context): AppPalette {
        if (seed == null) return fallbackAppPalette(context)
        val player = playerPalette(seed, context)
        val dark =
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        val surface = player.card
        val side = player.side
        return AppPalette(
            surface = surface,
            surfaceDim =
                if (dark) ColorUtils.blendARGB(surface, Color.BLACK, 0.14f)
                else ColorUtils.blendARGB(surface, side, 0.5f),
            containerLowest = surface,
            containerLow = ColorUtils.blendARGB(surface, side, 0.16f),
            container = ColorUtils.blendARGB(surface, side, 0.30f),
            containerHigh = ColorUtils.blendARGB(surface, side, 0.48f),
            containerHighest = ColorUtils.blendARGB(surface, side, 0.65f),
            surfaceVariant = ColorUtils.blendARGB(surface, side, 0.30f),
            text = player.text,
            textSoft = player.soft,
            primary = player.main,
            onPrimary = player.onMain,
            primaryContainer = player.side,
            onPrimaryContainer = player.text,
            secondary = player.main,
            onSecondary = player.onMain,
            secondaryContainer = player.side,
            onSecondaryContainer = player.text,
            tertiary = player.main,
            onTertiary = player.onMain,
            tertiaryContainer = player.side,
            onTertiaryContainer = player.text,
            outline = player.line,
            outlineVariant = ColorUtils.blendARGB(surface, player.line, 0.55f),
        )
    }

    private fun fallbackAppPalette(context: Context): AppPalette =
        AppPalette(
            surface = context.getAttrColorCompat(MR.attr.colorSurface).defaultColor,
            surfaceDim = context.getAttrColorCompat(MR.attr.colorSurfaceDim).defaultColor,
            containerLowest =
                context.getAttrColorCompat(MR.attr.colorSurfaceContainerLowest).defaultColor,
            containerLow =
                context.getAttrColorCompat(MR.attr.colorSurfaceContainerLow).defaultColor,
            container = context.getAttrColorCompat(MR.attr.colorSurfaceContainer).defaultColor,
            containerHigh =
                context.getAttrColorCompat(MR.attr.colorSurfaceContainerHigh).defaultColor,
            containerHighest =
                context.getAttrColorCompat(MR.attr.colorSurfaceContainerHighest).defaultColor,
            surfaceVariant =
                context.getAttrColorCompat(MR.attr.colorSurfaceVariant).defaultColor,
            text = context.getAttrColorCompat(MR.attr.colorOnSurface).defaultColor,
            textSoft = context.getAttrColorCompat(MR.attr.colorOnSurfaceVariant).defaultColor,
            primary =
                context
                    .getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary)
                    .defaultColor,
            onPrimary = context.getAttrColorCompat(MR.attr.colorOnPrimary).defaultColor,
            primaryContainer =
                context.getAttrColorCompat(MR.attr.colorPrimaryContainer).defaultColor,
            onPrimaryContainer =
                context.getAttrColorCompat(MR.attr.colorOnPrimaryContainer).defaultColor,
            secondary = context.getAttrColorCompat(MR.attr.colorSecondary).defaultColor,
            onSecondary = context.getAttrColorCompat(MR.attr.colorOnSecondary).defaultColor,
            secondaryContainer =
                context.getAttrColorCompat(MR.attr.colorSecondaryContainer).defaultColor,
            onSecondaryContainer =
                context.getAttrColorCompat(MR.attr.colorOnSecondaryContainer).defaultColor,
            tertiary = context.getAttrColorCompat(MR.attr.colorTertiary).defaultColor,
            onTertiary = context.getAttrColorCompat(MR.attr.colorOnTertiary).defaultColor,
            tertiaryContainer =
                context.getAttrColorCompat(MR.attr.colorTertiaryContainer).defaultColor,
            onTertiaryContainer =
                context.getAttrColorCompat(MR.attr.colorOnTertiaryContainer).defaultColor,
            outline = context.getAttrColorCompat(MR.attr.colorOutline).defaultColor,
            outlineVariant =
                context.getAttrColorCompat(MR.attr.colorOutlineVariant).defaultColor,
        )

    private fun fallbackPalette(context: Context): PlayerPalette =
        PlayerPalette(
            card = context.getAttrColorCompat(MR.attr.colorSurfaceContainerLow).defaultColor,
            text = context.getAttrColorCompat(MR.attr.colorOnSurface).defaultColor,
            soft = context.getAttrColorCompat(MR.attr.colorOnSurfaceVariant).defaultColor,
            main = context.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary).defaultColor,
            onMain = context.getAttrColorCompat(MR.attr.colorOnPrimary).defaultColor,
            side = context.getAttrColorCompat(MR.attr.colorSurfaceContainerHigh).defaultColor,
            line = context.getAttrColorCompat(MR.attr.colorOutlineVariant).defaultColor,
        )

    private fun linear(v: Float): Float =
        if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)

    private fun oklch(lightness: Float, chroma: Float, hueDegrees: Float): Int {
        val hr = Math.toRadians(hueDegrees.toDouble())
        val a = chroma * cos(hr).toFloat()
        val b = chroma * sin(hr).toFloat()
        val l_ = lightness + 0.3963377774f * a + 0.2158037573f * b
        val m_ = lightness - 0.1055613458f * a - 0.0638541728f * b
        val s_ = lightness - 0.0894841775f * a - 1.2914855480f * b
        val l = l_ * l_ * l_
        val m = m_ * m_ * m_
        val s = s_ * s_ * s_
        val r = 4.0767416621f * l - 3.3077115913f * m + 0.2309699292f * s
        val g = -1.2684380046f * l + 2.6097574011f * m - 0.3413193965f * s
        val bl = -0.0041960863f * l - 0.7034186147f * m + 1.7076147010f * s
        fun gamma(v: Float): Int {
            val c = v.coerceIn(0f, 1f)
            val out = if (c <= 0.0031308f) 12.92f * c else 1.055f * c.pow(1f / 2.4f) - 0.055f
            return (out * 255f + 0.5f).toInt().coerceIn(0, 255)
        }
        return Color.rgb(gamma(r), gamma(g), gamma(bl))
    }

    private const val ALPHA_THRESHOLD = 200
    private const val MIN_SEED_CHROMA = 0.055f
    private const val MIN_MEAN_CHROMA = 0.02f
    private const val MIN_CHROMATIC_SHARE = 0.22f
    private const val MIN_VALUE = 0.12f
    private const val MIN_SATURATION = 0.12f
    private const val MAX_CONTRAST_STEPS = 20
    private const val LUMINANCE_STEP = 0.04f
}
