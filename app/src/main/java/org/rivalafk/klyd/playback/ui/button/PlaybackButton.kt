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
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.util.AttributeSet
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import androidx.annotation.ColorInt
import com.google.android.material.button.MaterialButton
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.RelativeCornerSize
import com.google.android.material.shape.ShapeAppearanceModel

/**
 * A simple icon button for the playback panel.
 *
 * It keeps the stock [MaterialButton] touch feedback, but adds two restrained Material animations:
 * - the container shape smoothly morphs between a circle and a squircle while pressed/checked;
 * - the icon tint can be animated, which is used to paint the heart with the cover's color.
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
    private val circleShape =
        ShapeAppearanceModel.builder()
            .setAllCornerSizes(RelativeCornerSize(CIRCLE_CORNER))
            .build()

    private val squircleShape =
        ShapeAppearanceModel.builder()
            .setAllCornerSizes(RelativeCornerSize(SQUIRCLE_CORNER))
            .build()

    private val emphasized = PathInterpolator(0.2f, 0f, 0f, 1f)

    private var shapeDrawable: MaterialShapeDrawable? = null
    private var shapeAnimator: ValueAnimator? = null
    private var shapeFraction = 0f

    private var tintAnimator: ValueAnimator? = null
    private var currentTint: Int? = null

    /**
     * [drawableStateChanged] can be invoked from the [MaterialButton] constructor, before Kotlin
     * has initialized the fields above. Ignore those calls and only animate once fully built.
     */
    private var initialized = false

    init {
        initialized = true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!initialized) return
        bindShape()
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        if (!initialized) return
        bindShape()
        val drawable = shapeDrawable ?: return
        animateShapeTo(if (isPressed || isChecked) 1f else 0f, drawable)
    }

    private fun bindShape() {
        val drawable = resolveShapeDrawable(background) ?: return
        if (drawable === shapeDrawable) {
            return
        }
        shapeDrawable = drawable
        drawable.setInterpolationStartShapeAppearanceModel(circleShape)
        drawable.setInterpolationEndShapeAppearanceModel(squircleShape)
        drawable.setInterpolation(shapeFraction)
    }

    private fun resolveShapeDrawable(drawable: Drawable?): MaterialShapeDrawable? =
        when (drawable) {
            null -> null
            is MaterialShapeDrawable -> drawable
            is LayerDrawable ->
                (0 until drawable.numberOfLayers).firstNotNullOfOrNull {
                    resolveShapeDrawable(drawable.getDrawable(it))
                }
            else -> null
        }

    private fun animateShapeTo(target: Float, drawable: MaterialShapeDrawable) {
        if (shapeFraction == target) {
            return
        }
        shapeAnimator?.cancel()
        shapeAnimator =
            ValueAnimator.ofFloat(shapeFraction, target).apply {
                duration = if (target > shapeFraction) PRESS_MS else RELEASE_MS
                interpolator = emphasized
                addUpdateListener {
                    shapeFraction = it.animatedValue as Float
                    drawable.setInterpolation(shapeFraction)
                }
                start()
            }
    }

    /**
     * Animate the icon tint to [color]. Used by the heart button so that it fades into the color
     * sampled from the current cover instead of snapping.
     */
    fun animateIconTint(@ColorInt color: Int) {
        if (currentTint == color) {
            if (tintAnimator?.isRunning != true) {
                setIconTintImmediate(color)
            }
            return
        }
        val from = currentTint
        if (from == null) {
            setIconTintImmediate(color)
            return
        }
        currentTint = color
        tintAnimator?.cancel()
        tintAnimator =
            ValueAnimator.ofObject(ArgbEvaluator(), from, color).apply {
                duration = TINT_MS
                interpolator = emphasized
                addUpdateListener {
                    setIconTint(ColorStateList.valueOf(it.animatedValue as Int))
                }
                start()
            }
    }

    /** Set the icon tint without animating. */
    fun setIconTintImmediate(@ColorInt color: Int) {
        tintAnimator?.cancel()
        currentTint = color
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
        const val CIRCLE_CORNER = 0.5f
        const val SQUIRCLE_CORNER = 0.3f
        const val PRESS_MS = 120L
        const val RELEASE_MS = 220L
        const val TINT_MS = 260L
        const val POP_MS = 200L
        const val POP_SCALE = 0.82f
    }
}
