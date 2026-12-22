/*
 * Copyright (c) 2026 Klyd Project
 * AnimatedIconDrawable.kt is part of Klyd.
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

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.animation.PathInterpolator
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import kotlin.math.max

/**
 * A single icon slot that cross-fades and softly scales between drawable resources.
 *
 * MaterialButton keeps a stable icon drawable while the resource changes, so the button's width,
 * tint list, checked state and press handling do not need to be rebuilt on every swap. Both the
 * outgoing and incoming icons receive the same tint/state applied to this wrapper.
 */
class AnimatedIconDrawable(private val context: Context) : Drawable(), Drawable.Callback {
    private var current: Drawable? = null
    private var incoming: Drawable? = null
    private var currentRes: Int = 0
    private var animator: ValueAnimator? = null
    private var progress: Float = 1f
    private var tintList: ColorStateList? = null
    private var alphaValue: Int = 255
    private var colorFilterValue: ColorFilter? = null

    /** Show [res], animating from the previous icon when [animate] is true. */
    fun show(@DrawableRes res: Int, animate: Boolean) {
        if (res == currentRes && current != null && incoming == null) return
        val next = ContextCompat.getDrawable(context, res)?.mutate() ?: return
        currentRes = res
        next.callback = this
        applyTintAndFilter(next)

        val previous = current
        if (!animate || previous == null || callback == null) {
            animator?.cancel()
            animator = null
            previous?.callback = null
            incoming?.callback = null
            incoming = null
            progress = 1f
            current = next
            next.state = state
            invalidateSelf()
            return
        }

        // If a swap is still in flight, settle on its destination rather than blending three
        // icons at once.
        if (incoming != null) {
            previous.callback = null
            current = incoming
            incoming = null
        }
        incoming = next
        progress = 0f
        animator?.cancel()
        animator =
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = SWAP_MS
                interpolator = SWAP_INTERPOLATOR
                addUpdateListener {
                    progress = it.animatedValue as Float
                    invalidateSelf()
                }
                addListener(
                    object : android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: android.animation.Animator) {
                            if (animator !== animation) return
                            current?.callback = null
                            current = incoming
                            incoming = null
                            progress = 1f
                            animator = null
                            invalidateSelf()
                        }
                    }
                )
                start()
            }
        next.state = state
        invalidateSelf()
    }

    private fun applyTintAndFilter(drawable: Drawable) {
        tintList?.let { drawable.setTintList(it) }
        colorFilterValue?.let { drawable.colorFilter = it }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val out = current
        val into = incoming
        if (into == null || progress >= 1f) {
            drawLayer(canvas, out, 1f, 1f)
            return
        }
        val p = progress.coerceIn(0f, 1f)
        // The old icon recedes while the new one settles in, giving the change a direction
        // without moving the button's bounds.
        drawLayer(canvas, out, 1f - p, 1f - OUTGOING_SCALE * p)
        drawLayer(canvas, into, p, INCOMING_SCALE + (1f - INCOMING_SCALE) * p)
    }

    private fun drawLayer(canvas: Canvas, drawable: Drawable?, layerAlpha: Float, scale: Float) {
        if (drawable == null || layerAlpha <= 0f) return
        val b = bounds
        drawable.setBounds(b.left, b.top, b.right, b.bottom)
        val alpha = (alphaValue * layerAlpha).toInt().coerceIn(0, 255)
        val save =
            canvas.saveLayerAlpha(
                b.left.toFloat(),
                b.top.toFloat(),
                b.right.toFloat(),
                b.bottom.toFloat(),
                alpha,
            )
        if (scale != 1f) {
            canvas.scale(scale, scale, b.exactCenterX(), b.exactCenterY())
        }
        drawable.draw(canvas)
        canvas.restoreToCount(save)
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        current?.setBounds(bounds)
        incoming?.setBounds(bounds)
    }

    override fun isStateful(): Boolean =
        current?.isStateful == true || incoming?.isStateful == true || tintList?.isStateful == true

    override fun onStateChange(state: IntArray): Boolean {
        current?.state = state
        incoming?.state = state
        return true
    }

    override fun setTint(tintColor: Int) {
        setTintList(ColorStateList.valueOf(tintColor))
    }

    override fun setTintList(tint: ColorStateList?) {
        tintList = tint
        current?.setTintList(tint)
        incoming?.setTintList(tint)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        colorFilterValue = colorFilter
        current?.colorFilter = colorFilter
        incoming?.colorFilter = colorFilter
        invalidateSelf()
    }

    override fun setAlpha(alpha: Int) {
        alphaValue = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getIntrinsicWidth(): Int {
        val icon = maxOf(current?.intrinsicWidth ?: -1, incoming?.intrinsicWidth ?: -1)
        return if (icon > 0) icon else (24f * density + 0.5f).toInt()
    }

    override fun getIntrinsicHeight(): Int {
        val icon = maxOf(current?.intrinsicHeight ?: -1, incoming?.intrinsicHeight ?: -1)
        return if (icon > 0) icon else (24f * density + 0.5f).toInt()
    }

    override fun onLevelChange(level: Int): Boolean {
        val changed = current?.setLevel(level) == true or (incoming?.setLevel(level) == true)
        if (changed) invalidateSelf()
        return changed
    }

    override fun invalidateDrawable(who: Drawable) {
        invalidateSelf()
    }

    override fun scheduleDrawable(who: Drawable, what: Runnable, whenMs: Long) {
        scheduleSelf(what, whenMs)
    }

    override fun unscheduleDrawable(who: Drawable, what: Runnable) {
        unscheduleSelf(what)
    }

    private val density: Float
        get() = context.resources.displayMetrics.density

    private companion object {
        const val SWAP_MS = 220L
        const val INCOMING_SCALE = 0.78f
        const val OUTGOING_SCALE = 0.1f
        val SWAP_INTERPOLATOR = PathInterpolator(0.2f, 0f, 0f, 1f)
    }
}
