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
import android.view.View
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import com.google.android.material.button.MaterialButton
import com.google.android.material.shape.ShapeAppearanceModel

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

    init {
        // The row animates the button's width. With the default start gravity, MaterialButton
        // pins an icon-only compound drawable to the padding edge, so the icon appears to slide
        // with the left border as the button widens. Text-start gravity plus centered alignment
        // makes MaterialButton recompute the icon offset from the live button width, keeping the
        // icon equidistant from both edges while the width springs.
        textAlignment = View.TEXT_ALIGNMENT_CENTER
        setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START)
    }

    private var tintAnimator: ValueAnimator? = null
    private var targetTint: Int? = null
    private var displayedTint: Int? = null
    private var playPauseDrawable: PlayPauseDrawable? = null
    private var playingState: Boolean = false
    private var iconSwapDrawable: AnimatedIconDrawable? = null
    private var iconRes: Int = 0

    /** True when this button hosts the morphing play/pause icon. */
    val isPlayPauseButton: Boolean
        get() = playPauseDrawable != null

    /** Current playing state used by [PlaybackButtonRow] for corner/icon springs. */
    val isPlayingState: Boolean
        get() = playingState

    /** Replace the selector icon with the continuous play/pause morph drawable. */
    fun configurePlayPauseMorph() {
        if (playPauseDrawable != null) return
        val drawable = PlayPauseDrawable(context)
        playPauseDrawable = drawable
        setIcon(drawable)
        (parent as? PlaybackButtonRow)?.onButtonMotionChanged(this)
    }

    /** Update playing state without going through a styles-driven icon swap. */
    fun setPlaybackPlaying(playing: Boolean) {
        playingState = playing
        if (isChecked != playing) {
            isChecked = playing
        } else {
            (parent as? PlaybackButtonRow)?.onButtonMotionChanged(this)
        }
    }

    override fun setChecked(checked: Boolean) {
        super.setChecked(checked)
        // Material's state shape can run after a click or model update; let the row reapply
        // its spring radius and keep the play state in sync.
        (parent as? PlaybackButtonRow)?.onButtonMotionChanged(this)
    }

    /** Set the drawable's 0..1 morph progress (0 = play triangle, 1 = pause bars). */
    fun setPlayPauseProgress(progress: Float) {
        playPauseDrawable?.progress = progress
    }

    /** Apply an absolute corner radius in pixels while preserving the button background. */
    fun applyCornerRadius(radiusPx: Float) {
        setShapeAppearanceModel(
            ShapeAppearanceModel.builder().setAllCornerSizes(radiusPx.coerceAtLeast(0f)).build()
        )
    }

    /**
     * Swap the icon resource through [AnimatedIconDrawable]. The first call installs the wrapper
     * without animating; later calls cross-fade and gently scale between the two icons.
     */
    fun setIconResourceAnimated(@DrawableRes res: Int, animate: Boolean = true) {
        val swap = iconSwapDrawable
        if (swap == null) {
            val drawable = AnimatedIconDrawable(context)
            drawable.show(res, animate = false)
            iconSwapDrawable = drawable
            iconRes = res
            setIcon(drawable)
            return
        }
        if (res == iconRes) return
        iconRes = res
        swap.show(res, animate && isLaidOut && isAttachedToWindow)
    }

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
