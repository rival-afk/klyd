/*
 * Copyright (c) 2026 Klyd Project
 * TrackTextAnimator.kt is part of Klyd.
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

import android.view.View
import android.view.animation.PathInterpolator
import android.widget.TextView

/**
 * YouTube Music-style track text transition: a short upward drift with a fade-in, followed by a
 * clean marquee restart. Secondary lines can be staggered to match the two-line motion in the
 * mini player and full playback panel.
 */
class TrackTextAnimator(private val root: View) {
    private val density = root.resources.displayMetrics.density
    private val enterInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f)

    fun set(
        view: TextView,
        text: CharSequence,
        animate: Boolean,
        staggerMs: Long = 0L,
        offsetDp: Float = 4f,
    ) {
        val changed = view.text.toString() != text.toString()
        view.animate().cancel()
        view.text = text
        if (changed) {
            // Restart marquee from its initial offset for the new line.
            view.isSelected = false
        }
        view.isSelected = true
        if (animate && changed) {
            view.alpha = 0.25f
            view.translationY = offsetDp * density
            view.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(staggerMs)
                .setDuration(TEXT_ENTER_DURATION_MS)
                .setInterpolator(enterInterpolator)
                .start()
        } else {
            view.alpha = 1f
            view.translationY = 0f
        }
    }

    fun cancel(vararg views: TextView) {
        views.forEach { view ->
            view.animate().cancel()
            view.alpha = 1f
            view.translationY = 0f
        }
    }

    private companion object {
        const val TEXT_ENTER_DURATION_MS = 220L
    }
}
