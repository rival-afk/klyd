/*
 * Copyright (c) 2026 Klyd Project
 * PlayPauseDrawable.kt is part of Klyd.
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

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.drawable.Drawable

/**
 * The two-path play/pause icon from player.html. [progress] 0 is the play triangle and 1 is
 * the pair of pause bars; intermediate values morph point-by-point.
 */
class PlayPauseDrawable(context: Context) : Drawable() {
    private val density = context.resources.displayMetrics.density
    private val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL_AND_STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            color = Color.WHITE
        }
    private val left = Path()
    private val right = Path()

    var progress: Float = 0f
        set(value) {
            val clamped = value.coerceIn(0f, 1f)
            if (field != clamped) {
                field = clamped
                invalidateSelf()
            }
        }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val scale = minOf(b.width(), b.height()) / 24f
        val leftOffset = b.left + (b.width() - 24f * scale) / 2f
        val topOffset = b.top + (b.height() - 24f * scale) / 2f
        paint.strokeWidth = 4.6f * scale

        fun mix(a: Float, c: Float) = a + (c - a) * progress
        // Play triangle: rounded apex at the left, split at the vertical seam x = 13.3.
        // Pause state: two vertical bar centre lines at x = 8.05 and x = 15.95.
        val l0x = mix(9.4f, 8.05f) * scale + leftOffset
        val l0y = mix(6.8f, 7.3f) * scale + topOffset
        val l1x = mix(13.3f, 8.05f) * scale + leftOffset
        val l1y = mix(9.4f, 7.3f) * scale + topOffset
        val l2x = mix(13.3f, 8.05f) * scale + leftOffset
        val l2y = mix(14.6f, 16.7f) * scale + topOffset
        val l3x = mix(9.4f, 8.05f) * scale + leftOffset
        val l3y = mix(17.2f, 16.7f) * scale + topOffset

        val r0x = mix(13.3f, 15.95f) * scale + leftOffset
        val r0y = mix(9.4f, 7.3f) * scale + topOffset
        val r1x = mix(17.2f, 15.95f) * scale + leftOffset
        val r1y = mix(12f, 7.3f) * scale + topOffset
        val r2x = mix(17.2f, 15.95f) * scale + leftOffset
        val r2y = mix(12f, 16.7f) * scale + topOffset
        val r3x = mix(13.3f, 15.95f) * scale + leftOffset
        val r3y = mix(14.6f, 16.7f) * scale + topOffset

        left.reset()
        left.moveTo(l0x, l0y)
        left.lineTo(l1x, l1y)
        left.lineTo(l2x, l2y)
        left.lineTo(l3x, l3y)
        left.close()
        right.reset()
        right.moveTo(r0x, r0y)
        right.lineTo(r1x, r1y)
        right.lineTo(r2x, r2y)
        right.lineTo(r3x, r3y)
        right.close()
        canvas.drawPath(left, paint)
        canvas.drawPath(right, paint)
    }

    override fun setTint(tintColor: Int) {
        paint.color = tintColor
        invalidateSelf()
    }

    override fun setTintList(tint: ColorStateList?) {
        paint.color = tint?.defaultColor ?: Color.WHITE
        invalidateSelf()
    }

    override fun setTintMode(tintMode: PorterDuff.Mode?) {
        invalidateSelf()
    }

    override fun setColorFilter(cf: ColorFilter?) {
        paint.colorFilter = cf
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getIntrinsicWidth(): Int = (24f * density + 0.5f).toInt()

    override fun getIntrinsicHeight(): Int = (24f * density + 0.5f).toInt()

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setBounds(left: Int, top: Int, right: Int, bottom: Int) {
        super.setBounds(left, top, right, bottom)
        invalidateSelf()
    }

}
