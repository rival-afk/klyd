/*
 * Copyright (c) 2026 Klyd Project
 * PlaybackButton.kt is part of Klyd.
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

package org.rivalafk.klyd.playback.ui.button

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.util.AttributeSet
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import androidx.annotation.ColorInt
import com.google.android.material.button.MaterialButton

/**
 * A playback icon button.
 *
 * The smooth shape change (round container, squircle while pressed, selected shape while
 * checked) comes from the Material 3 Expressive button styles through the size overlay, so this
 * view only adds the two small helpers the player needs:
 * - [animateIconTint], which fades the like heart into the color sampled from the cover;
 * - [pop], a short overshoot when the heart becomes filled.
 *
 * @author rival-afk (rival-afk)
 */
open class PlaybackButton
@JvmOverloads
constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = com.google.android.material.R.attr.materialButtonStyle,
) : MaterialButton(context, attrs, defStyleAttr) {
    private val emphasized = PathInterpolator(0.2f, 0f, 0f, 1f)

    private var tintAnimator: ValueAnimator? = null
    private var targetTint: Int? = null
    private var displayedTint: Int? = null

    /**
     * Animate the icon tint to [color]. Used by the heart button so that it fades into the color
     * sampled from the current cover instead of snapping.
     */
    fun animateIconTint(@ColorInt color: Int) {
        if (targetTint == color) {
            if (tintAnimator?.isRunning != true) {
                setIconTintImmediate(color)
            }
            return
        }
        val from = displayedTint
        targetTint = color
        if (from == null) {
            setIconTintImmediate(color)
            return
        }
        tintAnimator?.cancel()
        tintAnimator =
            ValueAnimator.ofObject(ArgbEvaluator(), from, color).apply {
                duration = TINT_MS
                interpolator = emphasized
                addUpdateListener {
                    val value = it.animatedValue as Int
                    displayedTint = value
                    setIconTint(ColorStateList.valueOf(value))
                }
                start()
            }
    }

    /** Set the icon tint without animating. */
    fun setIconTintImmediate(@ColorInt color: Int) {
        tintAnimator?.cancel()
        targetTint = color
        displayedTint = color
        setIconTint(ColorStateList.valueOf(color))
    }

    /** A short overshoot that makes the heart feel pressed in. */
    fun pop() {
        animate().cancel()
        scaleX = POP_SCALE
        scaleY = POP_SCALE
        animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(POP_MS)
            .setInterpolator(OvershootInterpolator(1.4f))
            .start()
    }

    private companion object {
        const val TINT_MS = 260L
        const val POP_MS = 200L
        const val POP_SCALE = 0.82f
    }
}
