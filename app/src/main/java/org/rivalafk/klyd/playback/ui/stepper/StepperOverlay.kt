/*
 * Copyright (c) 2025 Klyd Project
 * StepperOverlay.kt is part of Klyd.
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

package org.rivalafk.klyd.playback.ui.stepper

import android.content.Context
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View

/**
 * The cover's double-tap surface. Klyd no longer uses cover double taps for seeking: the same
 * gesture now means only "like this track". Every double tap spawns an independent heart in
 * [org.rivalafk.klyd.playback.ui.swiper.CoverViewHolder], so repeated taps stack visually instead
 * of replacing one another.
 */
class StepperOverlay(context: Context, attrs: AttributeSet?) :
    View(context, attrs), GestureDetector.OnDoubleTapListener {
    var likeListener: (() -> Unit)? = null

    private val gestureDetector =
        GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent) = true
            },
        )

    init {
        isClickable = true
        isFocusable = false
        contentDescription = null
        gestureDetector.setOnDoubleTapListener(this)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean =
        gestureDetector.onTouchEvent(event)

    override fun onDoubleTap(e: MotionEvent): Boolean {
        likeListener?.invoke()
        return true
    }

    override fun onDoubleTapEvent(e: MotionEvent) = false

    override fun onSingleTapConfirmed(e: MotionEvent) = false
}


enum class Direction {
    FORWARDS,
    BACKWARDS,
}
