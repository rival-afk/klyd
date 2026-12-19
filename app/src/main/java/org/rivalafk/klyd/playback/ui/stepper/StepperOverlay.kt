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
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs

/**
 * The cover's like surface. The first like of a series is a double tap; after that, while
 * the series of taps continues (each gap below [seriesTimeout]), a single tap records another
 * like. When the series ends, the next like again requires two taps.
 */
class StepperOverlay(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    /** Called with true when a double tap starts a new series, false for a continuing single tap. */
    var likeListener: ((Boolean) -> Unit)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val doubleTapTimeout = ViewConfiguration.get(context).doubleTapTimeout.toLong()
    private val seriesTimeout = (doubleTapTimeout * 2).coerceAtLeast(600L)

    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var moved = false
    private var pendingFirstTapAt = 0L
    private var seriesActive = false
    private var seriesLastTapAt = 0L

    init {
        isClickable = true
        isFocusable = false
        contentDescription = null
    }

    /** Forget any in-flight double tap / tap series (used when a holder is rebound). */
    fun resetTapSeries() {
        pendingFirstTapAt = 0L
        seriesActive = false
        seriesLastTapAt = 0L
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                downTime = event.eventTime
                moved = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(event.x - downX) > touchSlop || abs(event.y - downY) > touchSlop) {
                    moved = true
                    pendingFirstTapAt = 0L
                    seriesActive = false
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val now = SystemClock.uptimeMillis()
                val isTap =
                    !moved &&
                        now - downTime <= ViewConfiguration.getLongPressTimeout().toLong() &&
                        abs(event.x - downX) <= touchSlop &&
                        abs(event.y - downY) <= touchSlop
                if (isTap) {
                    handleTap(now)
                    performClick()
                } else {
                    pendingFirstTapAt = 0L
                    seriesActive = false
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                pendingFirstTapAt = 0L
                seriesActive = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun handleTap(now: Long) {
        if (seriesActive && now - seriesLastTapAt <= seriesTimeout) {
            seriesLastTapAt = now
            pendingFirstTapAt = 0L
            likeListener?.invoke(false)
            return
        }
        if (pendingFirstTapAt != 0L && now - pendingFirstTapAt <= doubleTapTimeout) {
            pendingFirstTapAt = 0L
            seriesActive = true
            seriesLastTapAt = now
            likeListener?.invoke(true)
            return
        }
        seriesActive = false
        pendingFirstTapAt = now
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

enum class Direction {
    FORWARDS,
    BACKWARDS,
}
