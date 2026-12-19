/*
 * Copyright (c) 2026 Klyd Project
 * PlaybackButtonRow.kt is part of Klyd.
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
import android.os.SystemClock
import android.util.AttributeSet
import android.view.Choreographer
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.View.MeasureSpec
import android.widget.LinearLayout
import org.rivalafk.klyd.R
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * A horizontal row of transport buttons with player.html's spring behaviour:
 * the pressed button grows by 15%, its neighbours shrink by the same amount, its corners
 * spring to 10dp, the play button's corners spring to 16dp while playing, and the
 * play/pause icon morphs between triangle and bars.
 */
class PlaybackButtonRow
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null) : ViewGroup(context, attrs) {
    private class Spring(var value: Float) {
        var target = value
        var velocity = 0f

        fun step(target: Float, stiffness: Float, damping: Float, dt: Float) {
            this.target = target
            val steps = ceil(dt / 0.008f).toInt().coerceIn(1, 4)
            val h = dt / steps
            repeat(steps) {
                val accel =
                    -stiffness * (value - target) -
                        2f * damping * sqrt(stiffness) * velocity
                velocity += accel * h
                value += velocity * h
            }
        }

        fun settled(): Boolean =
            abs(value - target) < 0.002f && abs(velocity) < 0.02f
    }

    private val density = resources.displayMetrics.density
    private val gapPx = resources.getDimensionPixelSize(R.dimen.spacing_small)
    private val minButtonPx = resources.getDimensionPixelSize(R.dimen.size_touchable_small).toFloat()
    private val defaultRadiusPx = 26f * density
    private val pressedRadiusPx = 10f * density
    private val playingRadiusPx = 16f * density
    private val pressStiffness = 800f
    private val pressDamping = 0.6f
    private val cornerStiffness = 800f
    private val cornerDamping = 0.6f
    private val iconStiffness = 800f
    private val iconDamping = 0.8f

    private var baseWidths = FloatArray(0)
    private var baseReady = false
    private var layoutStartPx = 0f
    private var layoutGapPx = 0f
    private var press = emptyArray<Spring>()
    private var corners = emptyArray<Spring>()
    private var icons = emptyArray<Spring>()

    private var downChild: PlaybackButton? = null
    private var freeAt = 0L
    private var pendingRelease = false
    private var releaseAt = 0L
    private var lastFrameNanos = 0L
    private var frameScheduled = false

    private val frameCallback =
        Choreographer.FrameCallback { frameTimeNanos ->
            frameScheduled = false
            doFrame(frameTimeNanos)
        }

    override fun generateDefaultLayoutParams(): LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )

    override fun generateLayoutParams(attrs: AttributeSet?): LayoutParams =
        LinearLayout.LayoutParams(context, attrs)

    override fun checkLayoutParams(p: LayoutParams?): Boolean = p is LinearLayout.LayoutParams

    override fun onViewAdded(child: android.view.View) {
        super.onViewAdded(child)
        if (child is PlaybackButton) {
            child.setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        val button = v as PlaybackButton
                        downChild = button
                        freeAt = SystemClock.uptimeMillis() + MIN_PRESS_MS
                        pendingRelease = false
                        lastFrameNanos = 0L
                        startFrames()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        val button = v as PlaybackButton
                        if (button === downChild) {
                            pendingRelease = true
                            releaseAt = max(freeAt, SystemClock.uptimeMillis())
                            startFrames()
                        }
                    }
                }
                false
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startFrames()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        frameScheduled = false
        downChild = null
        pendingRelease = false
    }

    private fun buttons(): List<PlaybackButton> =
        (0 until childCount).mapNotNull { getChildAt(it) as? PlaybackButton }

    private fun ensureSprings() {
        val n = childCount
        if (baseWidths.size == n && press.size == n) return
        baseWidths = FloatArray(n)
        baseReady = false
        press = Array(n) { Spring(0f) }
        corners =
            Array(n) {
                val b = getChildAt(it) as? PlaybackButton
                val playingPause =
                    b?.takeIf { it.isPlayPauseButton }?.isPlayingState == true
                Spring(if (playingPause) playingRadiusPx else defaultRadiusPx)
            }
        icons =
            Array(n) {
                val b = getChildAt(it) as? PlaybackButton
                val playingPause =
                    b?.takeIf { it.isPlayPauseButton }?.isPlayingState == true
                Spring(if (playingPause) 1f else 0f)
            }
    }

    /**
     * Preserve the original row's natural button widths and weighted spaces: the leftover width
     * is shared equally by the n+1 spaces around/between the n buttons. If the row is too narrow
     * for that, buttons share the usable width equally. During a press only button widths change
     * (pressed +15%, neighbours shrink by the same total), so total row width stays constant.
     */
    private fun computeBaseWidths(available: Int, natural: FloatArray) {
        val n = childCount
        baseReady = true
        if (n == 0) {
            baseWidths = FloatArray(0)
            layoutStartPx = paddingLeft.toFloat()
            layoutGapPx = gapPx.toFloat()
            return
        }
        baseWidths = natural.copyOf()
        val naturalSum = natural.sum()
        val minGaps = gapPx.toFloat() * (n - 1)
        if (available.toFloat() >= naturalSum + minGaps) {
            val leftover = available - naturalSum
            val perSpace = leftover / (n + 1)
            if (perSpace >= gapPx) {
                layoutStartPx = paddingLeft + perSpace
                layoutGapPx = perSpace
            } else {
                layoutStartPx = paddingLeft + (available - naturalSum - minGaps) / 2f
                layoutGapPx = gapPx.toFloat()
            }
            return
        }
        val content = (available - minGaps).coerceAtLeast(1f)
        val each = content / n
        for (i in 0 until n) baseWidths[i] = each
        layoutStartPx = paddingLeft.toFloat()
        layoutGapPx = gapPx.toFloat()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        ensureSprings()
        val n = childCount
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val rawAvailable = (widthSize - paddingLeft - paddingRight).coerceAtLeast(0)
        val naturalWidthSpec =
            if (widthMode == MeasureSpec.UNSPECIFIED) {
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            } else {
                MeasureSpec.makeMeasureSpec(rawAvailable, MeasureSpec.AT_MOST)
            }
        val natural = FloatArray(n)
        var naturalHeight = 0
        for (i in 0 until n) {
            val child = getChildAt(i)
            child.measure(
                naturalWidthSpec,
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            )
            natural[i] = child.measuredWidth.toFloat().coerceAtLeast(minButtonPx)
            naturalHeight = max(naturalHeight, child.measuredHeight)
        }
        if (naturalHeight == 0) {
            naturalHeight = resources.getDimensionPixelSize(R.dimen.size_touchable_medium)
        }
        val available =
            if (widthMode == MeasureSpec.UNSPECIFIED) {
                natural.sum().toInt() + gapPx * (n + 1)
            } else {
                rawAvailable
            }
        computeBaseWidths(available, natural)
        var maxHeight = naturalHeight
        for (i in 0 until n) {
            val child = getChildAt(i)
            val w = baseWidths.getOrElse(i) { minButtonPx }.roundToInt().coerceAtLeast(1)
            child.measure(
                MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            )
            maxHeight = max(maxHeight, child.measuredHeight)
        }
        val measuredWidth =
            if (widthMode == MeasureSpec.UNSPECIFIED) {
                (
                    baseWidths.sum() +
                        layoutGapPx * (n + 1) +
                        paddingLeft +
                        paddingRight
                    )
                    .roundToInt()
            } else {
                widthSize
            }
        val measuredHeight =
            resolveSize(maxHeight + paddingTop + paddingBottom, heightMeasureSpec)
        setMeasuredDimension(measuredWidth, measuredHeight)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        ensureSprings()
        applyFrameValues()
        layoutButtons()
    }

    private fun layoutButtons() {
        val n = childCount
        if (n == 0 || !baseReady || baseWidths.size != n) return
        val widths = FloatArray(n) { baseWidths[it] }
        for (i in 0 until n) {
            val extra = baseWidths[i] * 0.15f * press[i].value
            widths[i] += extra
            val neighbors = ArrayList<Int>(2)
            if (i > 0) neighbors.add(i - 1)
            if (i + 1 < n) neighbors.add(i + 1)
            if (neighbors.isNotEmpty()) {
                val each = extra / neighbors.size
                neighbors.forEach { widths[it] -= each }
            }
        }
        val heightPx = (height - paddingTop - paddingBottom).coerceAtLeast(0)
        var x = layoutStartPx
        for (i in 0 until n) {
            val child = getChildAt(i)
            val left = x.roundToInt()
            x += widths[i].coerceAtLeast(1f)
            val right = x.roundToInt()
            val w = (right - left).coerceAtLeast(1)
            child.measure(
                MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(heightPx, MeasureSpec.EXACTLY),
            )
            child.layout(left, paddingTop, left + w, paddingTop + heightPx)
            x += layoutGapPx
        }
    }

    private fun applyFrameValues() {
        val buttons = buttons()
        for (i in buttons.indices) {
            val button = buttons[i]
            button.applyCornerRadius(corners[i].value)
            if (button.isPlayPauseButton) {
                button.setPlayPauseProgress(icons[i].value)
            }
        }
    }

    private fun doFrame(frameTimeNanos: Long) {
        if (!isAttachedToWindow) return
        val now = SystemClock.uptimeMillis()
        val dt =
            if (lastFrameNanos == 0L) 1f / 60f
            else ((frameTimeNanos - lastFrameNanos) / 1_000_000_000.0)
                .toFloat()
                .coerceIn(1f / 240f, 0.032f)
        lastFrameNanos = frameTimeNanos

        if (pendingRelease && now >= releaseAt) {
            downChild = null
            pendingRelease = false
        }

        val children = buttons()
        ensureSprings()
        var moving = false
        for (i in 0 until childCount) {
            val button = children.getOrNull(i)
            val pressed = button != null && button === downChild
            val pressTarget = if (pressed) 1f else 0f
            val playingPause =
                button?.takeIf { it.isPlayPauseButton }?.isPlayingState == true
            val cornerTarget =
                when {
                    pressed -> pressedRadiusPx
                    playingPause -> playingRadiusPx
                    else -> defaultRadiusPx
                }
            val iconTarget = if (playingPause) 1f else 0f
            press[i].step(pressTarget, pressStiffness, pressDamping, dt)
            corners[i].step(cornerTarget, cornerStiffness, cornerDamping, dt)
            icons[i].step(iconTarget, iconStiffness, iconDamping, dt)
            if (!press[i].settled() || !corners[i].settled() || !icons[i].settled()) {
                moving = true
            }
        }
        applyFrameValues()
        layoutButtons()

        if (moving || pendingRelease) {
            Choreographer.getInstance().postFrameCallback(frameCallback)
            frameScheduled = true
        } else {
            lastFrameNanos = 0L
        }
    }

    fun onButtonMotionChanged(button: PlaybackButton) {
        if (isAttachedToWindow) {
            startFrames()
        } else {
            requestLayout()
        }
    }

    private fun startFrames() {
        if (!frameScheduled && isAttachedToWindow) {
            frameScheduled = true
            Choreographer.getInstance().postFrameCallback(frameCallback)
        }
    }

    private companion object {
        const val MIN_PRESS_MS = 110L
    }
}
