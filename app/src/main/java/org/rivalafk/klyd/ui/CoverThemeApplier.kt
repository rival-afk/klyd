/*
 * Copyright (c) 2026 Klyd Project
 * CoverThemeApplier.kt is part of Klyd.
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

package org.rivalafk.klyd.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.ShapeDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.R as AppCompatR
import androidx.appcompat.widget.SwitchCompat
import androidx.cardview.widget.CardView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.R as MR
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.BaseProgressIndicator
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.slider.Slider
import com.google.android.material.tabs.TabLayout
import org.rivalafk.klyd.R
import org.rivalafk.klyd.image.CoverPalette
import org.rivalafk.klyd.util.getAttrColorCompat

/**
 * Applies [CoverPalette.AppPalette] to the live view tree by remapping the monochrome theme's
 * resolved colors to their cover-derived counterparts.
 *
 * The activity theme itself stays untouched, so track changes can recolor already inflated views
 * without recreating the activity. New fragments and recycled list rows are processed through
 * fragment lifecycle callbacks and RecyclerView child listeners.
 */
class CoverThemeApplier(private val context: Context) {
    private var palette: CoverPalette.AppPalette? = null
    private var previousPalette: CoverPalette.AppPalette? = null
    private var backgroundMap: Map<Int, Int> = emptyMap()
    private var textMap: Map<Int, Int> = emptyMap()
    private var iconMap: Map<Int, Int> = emptyMap()

    fun update(palette: CoverPalette.AppPalette) {
        val previous = previousPalette
        this.palette = palette
        backgroundMap = buildBackgroundMap(previous, palette)
        textMap = buildTextMap(previous, palette)
        iconMap = buildIconMap(previous, palette)
        previousPalette = palette
    }

    fun applyToTree(root: View) {
        if (palette == null) return
        applyView(root)
    }

    private fun applyView(view: View) {
        if (view.id == R.id.playback_bar_fragment || view.id == R.id.playback_panel_fragment) {
            // These fragments apply the player palette themselves with their own animations.
            return
        }
        val palette = palette ?: return

        applyBackground(view)
        applyTextColors(view)
        applyTints(view)
        applyComponentColors(view, palette)

        if (view is RecyclerView) {
            ensureRecyclerListener(view)
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                applyView(view.getChildAt(i))
            }
        }
    }

    private fun applyBackground(view: View) {
        if (view.id != R.id.playback_sheet) {
            // The playback sheet's background is animated by PlaybackBottomSheetBehavior.
            view.background?.let { recolorDrawable(it, backgroundMap) }
        }
        view.backgroundTintList?.let { tint ->
            mapColorStateList(tint, backgroundMap)?.let { view.backgroundTintList = it }
        }
        if (view is CardView) {
            mapColorStateList(view.cardBackgroundColor, backgroundMap)?.let {
                view.setCardBackgroundColor(it)
            }
        }
    }

    private fun applyTextColors(view: View) {
        if (view !is TextView) return
        view.textColors?.let { colors ->
            mapColorStateList(colors, textMap)?.let { view.setTextColor(it) }
        }
    }

    private fun applyTints(view: View) {
        if (view is ImageView) {
            view.imageTintList?.let { tint ->
                mapColorStateList(tint, iconMap)?.let { view.imageTintList = it }
            }
        }
        if (view is MaterialButton) {
            view.iconTint?.let { tint ->
                mapColorStateList(tint, iconMap)?.let { view.iconTint = it }
            }
        }
        if (view is CompoundButton) {
            view.buttonTintList?.let { tint ->
                mapColorStateList(tint, iconMap)?.let { view.buttonTintList = it }
            }
        }
        if (view is SwitchCompat) {
            view.thumbTintList?.let { tint ->
                mapColorStateList(tint, iconMap)?.let { view.thumbTintList = it }
            }
            view.trackTintList?.let { tint ->
                mapColorStateList(tint, iconMap)?.let { view.trackTintList = it }
            }
        }
    }

    private fun applyComponentColors(view: View, palette: CoverPalette.AppPalette) {
        if (view is ProgressBar) {
            view.progressTintList?.let { tint ->
                mapColorStateList(tint, backgroundMap)?.let { view.progressTintList = it }
            }
            view.indeterminateTintList?.let { tint ->
                mapColorStateList(tint, backgroundMap)?.let { view.indeterminateTintList = it }
            }
        }
        if (view is SeekBar) {
            view.thumbTintList?.let { tint ->
                mapColorStateList(tint, backgroundMap)?.let { view.thumbTintList = it }
            }
        }
        if (view is BaseProgressIndicator<*>) {
            val colors = view.getIndicatorColor()
            if (colors != null && colors.isNotEmpty()) {
                val mapped = IntArray(colors.size) { i -> backgroundMap[colors[i]] ?: colors[i] }
                if (!mapped.contentEquals(colors)) {
                    view.setIndicatorColor(*mapped)
                }
            }
            val track = view.getTrackColor()
            backgroundMap[track]?.let { if (it != track) view.setTrackColor(it) }
        }
        if (view is Slider) {
            view.trackActiveTintList?.let { tint ->
                mapColorStateList(tint, backgroundMap)?.let { view.trackActiveTintList = it }
            }
            view.trackInactiveTintList?.let { tint ->
                mapColorStateList(tint, backgroundMap)?.let { view.trackInactiveTintList = it }
            }
            view.thumbTintList?.let { tint ->
                mapColorStateList(tint, backgroundMap)?.let { view.thumbTintList = it }
            }
        }
        if (view is BottomNavigationView) {
            view.itemIconTintList?.let { tint ->
                mapColorStateList(tint, iconMap)?.let { view.itemIconTintList = it }
            }
            view.itemTextColor?.let { tint ->
                mapColorStateList(tint, textMap)?.let { view.itemTextColor = it }
            }
        }
        if (view is TabLayout) {
            view.tabTextColors?.let { tint ->
                mapColorStateList(tint, textMap)?.let { view.setTabTextColors(it) }
            }
            view.setSelectedTabIndicatorColor(palette.primary)
        }
    }

    private fun ensureRecyclerListener(recyclerView: RecyclerView) {
        if (recyclerView.getTag(R.id.cover_theme_listener) != null) return
        val listener =
            object : RecyclerView.OnChildAttachStateChangeListener {
                override fun onChildViewAttachedToWindow(view: View) {
                    applyToTree(view)
                }

                override fun onChildViewDetachedFromWindow(view: View) {}
            }
        recyclerView.setTag(R.id.cover_theme_listener, listener)
        recyclerView.addOnChildAttachStateChangeListener(listener)
    }

    private fun recolorDrawable(drawable: Drawable, map: Map<Int, Int>) {
        when (drawable) {
            is ColorDrawable -> {
                val current = drawable.color
                map[current]?.let { if (it != current) drawable.color = it }
            }
            is MaterialShapeDrawable -> {
                drawable.fillColor?.let { colors ->
                    mapColorStateList(colors, map)?.let { drawable.fillColor = it }
                }
                drawable.strokeColor?.let { colors ->
                    mapColorStateList(colors, map)?.let { drawable.strokeColor = it }
                }
            }
            is GradientDrawable -> {
                drawable.color?.let { colors ->
                    mapColorStateList(colors, map)?.let { drawable.color = it }
                }
            }
            is ShapeDrawable -> {
                val paint = drawable.paint
                map[paint.color]?.let { if (it != paint.color) paint.color = it }
            }
            is DrawableWrapper -> drawable.drawable?.let { recolorDrawable(it, map) }
            is LayerDrawable -> {
                for (i in 0 until drawable.numberOfLayers) {
                    drawable.getDrawable(i)?.let { recolorDrawable(it, map) }
                }
            }
        }
    }

    private fun mapColorStateList(colors: ColorStateList, map: Map<Int, Int>): ColorStateList? {
        // Keep multi-state selectors (checked/disabled colours) intact; only remap single-colour
        // tint lists whose value we can identify reliably.
        if (colors.isStateful) return null
        val current = colors.defaultColor
        val next = map[current] ?: return null
        if (next == current) return null
        return ColorStateList.valueOf(next)
    }

    private fun buildBackgroundMap(
        previous: CoverPalette.AppPalette?,
        next: CoverPalette.AppPalette,
    ): Map<Int, Int> {
        val map = LinkedHashMap<Int, Int>()
        fun put(from: Int, to: Int) {
            map.putIfAbsent(from, to)
        }
        fun theme(attrRes: Int, to: Int) = put(attr(attrRes), to)

        // Surfaces and containers first: those are the most common backgrounds in the app.
        theme(MR.attr.colorSurface, next.surface)
        theme(android.R.attr.colorBackground, next.surface)
        theme(MR.attr.colorSurfaceDim, next.surfaceDim)
        theme(MR.attr.colorSurfaceContainerLowest, next.containerLowest)
        theme(MR.attr.colorSurfaceContainerLow, next.containerLow)
        theme(MR.attr.colorSurfaceContainer, next.container)
        theme(MR.attr.colorSurfaceContainerHigh, next.containerHigh)
        theme(MR.attr.colorSurfaceContainerHighest, next.containerHighest)
        theme(MR.attr.colorSurfaceVariant, next.surfaceVariant)

        // Accent containers/backgrounds.
        theme(AppCompatR.attr.colorPrimary, next.primary)
        theme(MR.attr.colorPrimaryContainer, next.primaryContainer)
        theme(MR.attr.colorSecondary, next.secondary)
        theme(MR.attr.colorSecondaryContainer, next.secondaryContainer)
        theme(MR.attr.colorTertiary, next.tertiary)
        theme(MR.attr.colorTertiaryContainer, next.tertiaryContainer)

        if (previous != null) {
            put(previous.surface, next.surface)
            put(previous.surfaceDim, next.surfaceDim)
            put(previous.containerLowest, next.containerLowest)
            put(previous.containerLow, next.containerLow)
            put(previous.container, next.container)
            put(previous.containerHigh, next.containerHigh)
            put(previous.containerHighest, next.containerHighest)
            put(previous.surfaceVariant, next.surfaceVariant)
            put(previous.primary, next.primary)
            put(previous.primaryContainer, next.primaryContainer)
            put(previous.secondary, next.secondary)
            put(previous.secondaryContainer, next.secondaryContainer)
            put(previous.tertiary, next.tertiary)
            put(previous.tertiaryContainer, next.tertiaryContainer)
        }
        return map
    }

    private fun buildTextMap(
        previous: CoverPalette.AppPalette?,
        next: CoverPalette.AppPalette,
    ): Map<Int, Int> {
        val map = LinkedHashMap<Int, Int>()
        fun put(from: Int, to: Int) {
            map.putIfAbsent(from, to)
        }
        fun theme(attrRes: Int, to: Int) = put(attr(attrRes), to)

        theme(MR.attr.colorOnSurface, next.text)
        theme(MR.attr.colorOnBackground, next.text)
        theme(android.R.attr.textColorPrimary, next.text)
        theme(MR.attr.colorOnPrimary, next.onPrimary)
        theme(MR.attr.colorOnPrimaryContainer, next.onPrimaryContainer)
        theme(MR.attr.colorOnSecondary, next.onSecondary)
        theme(MR.attr.colorOnSecondaryContainer, next.onSecondaryContainer)
        theme(MR.attr.colorOnTertiary, next.onTertiary)
        theme(MR.attr.colorOnTertiaryContainer, next.onTertiaryContainer)
        theme(MR.attr.colorOnSurfaceVariant, next.textSoft)
        theme(android.R.attr.textColorSecondary, next.textSoft)
        theme(AppCompatR.attr.colorPrimary, next.primary)
        theme(MR.attr.colorOutline, next.outline)

        if (previous != null) {
            put(previous.text, next.text)
            put(previous.textSoft, next.textSoft)
            put(previous.onPrimary, next.onPrimary)
            put(previous.primaryContainer, next.primaryContainer)
            put(previous.onPrimaryContainer, next.onPrimaryContainer)
            put(previous.secondary, next.secondary)
            put(previous.onSecondary, next.onSecondary)
            put(previous.secondaryContainer, next.secondaryContainer)
            put(previous.onSecondaryContainer, next.onSecondaryContainer)
            put(previous.tertiary, next.tertiary)
            put(previous.onTertiary, next.onTertiary)
            put(previous.tertiaryContainer, next.tertiaryContainer)
            put(previous.onTertiaryContainer, next.onTertiaryContainer)
            put(previous.primary, next.primary)
            put(previous.outline, next.outline)
        }
        return map
    }

    private fun buildIconMap(
        previous: CoverPalette.AppPalette?,
        next: CoverPalette.AppPalette,
    ): Map<Int, Int> {
        val map = LinkedHashMap<Int, Int>()
        fun put(from: Int, to: Int) {
            map.putIfAbsent(from, to)
        }
        fun theme(attrRes: Int, to: Int) = put(attr(attrRes), to)

        theme(AppCompatR.attr.colorControlNormal, next.textSoft)
        theme(MR.attr.colorOnSurfaceVariant, next.textSoft)
        theme(MR.attr.colorOnSurface, next.text)
        theme(android.R.attr.textColorPrimary, next.text)
        theme(android.R.attr.textColorSecondary, next.textSoft)
        theme(AppCompatR.attr.colorControlActivated, next.primary)
        theme(MR.attr.colorOnPrimary, next.onPrimary)
        theme(MR.attr.colorOnPrimaryContainer, next.onPrimaryContainer)
        theme(MR.attr.colorOnSecondary, next.onSecondary)
        theme(MR.attr.colorOnSecondaryContainer, next.onSecondaryContainer)
        theme(MR.attr.colorOnTertiary, next.onTertiary)
        theme(MR.attr.colorOnTertiaryContainer, next.onTertiaryContainer)
        theme(MR.attr.colorOutline, next.outline)
        theme(MR.attr.colorOutlineVariant, next.outlineVariant)
        theme(AppCompatR.attr.colorPrimary, next.primary)
        theme(MR.attr.colorSecondary, next.secondary)
        theme(MR.attr.colorTertiary, next.tertiary)

        if (previous != null) {
            put(previous.textSoft, next.textSoft)
            put(previous.text, next.text)
            put(previous.onPrimary, next.onPrimary)
            put(previous.onPrimaryContainer, next.onPrimaryContainer)
            put(previous.primary, next.primary)
            put(previous.onSecondary, next.onSecondary)
            put(previous.onSecondaryContainer, next.onSecondaryContainer)
            put(previous.secondary, next.secondary)
            put(previous.onTertiary, next.onTertiary)
            put(previous.onTertiaryContainer, next.onTertiaryContainer)
            put(previous.tertiary, next.tertiary)
            put(previous.outline, next.outline)
            put(previous.outlineVariant, next.outlineVariant)
        }
        return map
    }

    private fun attr(attrRes: Int): Int = context.getAttrColorCompat(attrRes).defaultColor
}
