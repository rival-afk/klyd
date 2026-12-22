/*
 * Copyright (c) 2026 Klyd Project
 * LyricsAdapter.kt is part of Klyd.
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

package org.rivalafk.klyd.lyrics

import android.animation.ValueAnimator
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import org.rivalafk.klyd.databinding.ItemLyricLineBinding

/**
 * Large, line-by-line lyric text. The active line is bright, fully opaque and slightly enlarged;
 * the rest recede instead of disappearing. Moving between lines blends the active fraction so
 * colour, alpha and scale transition together like a music player instead of snapping.
 */
class LyricsAdapter : RecyclerView.Adapter<LyricsAdapter.Holder>() {
    private val lines = mutableListOf<LyricLine>()
    private var currentIndex = -1
    private var synchronized = true
    private var generation = 0

    var onLineClick: ((LyricLine) -> Unit)? = null

    fun submit(newLines: List<LyricLine>, isSynchronized: Boolean) {
        lines.clear()
        lines.addAll(newLines)
        currentIndex = -1
        synchronized = isSynchronized
        generation++
        notifyDataSetChanged()
    }

    fun setCurrentIndex(index: Int) {
        if (index == currentIndex) return
        val old = currentIndex
        currentIndex = index
        if (old in lines.indices) notifyItemChanged(old)
        if (index in lines.indices) notifyItemChanged(index)
    }

    override fun getItemCount(): Int = lines.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemLyricLineBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val line = lines[position]
        val active = !synchronized || position == currentIndex
        val target = if (active) 1f else 0f
        val text = holder.binding.lyricLineText
        text.text = line.text

        val activeColor =
            MaterialColors.getColor(text, com.google.android.material.R.attr.colorOnSurface)
        val inactiveColor =
            MaterialColors.getColor(text, com.google.android.material.R.attr.colorOnSurfaceVariant)

        val sameBinding =
            holder.boundGeneration == generation &&
                holder.boundPosition == position &&
                holder.boundText == line.text
        holder.boundGeneration = generation
        holder.boundPosition = position
        holder.boundText = line.text

        if (sameBinding) {
            holder.animateTo(target, activeColor, inactiveColor)
        } else {
            holder.setImmediately(target, activeColor, inactiveColor)
        }

        holder.binding.root.setOnClickListener { onLineClick?.invoke(line) }
    }

    class Holder(val binding: ItemLyricLineBinding) : RecyclerView.ViewHolder(binding.root) {
        var boundGeneration = -1
        var boundPosition = -1
        var boundText: CharSequence? = null
        private var fraction = -1f
        private var animator: ValueAnimator? = null

        fun setImmediately(target: Float, activeColor: Int, inactiveColor: Int) {
            cancel()
            fraction = target
            apply(target, activeColor, inactiveColor)
        }

        fun animateTo(target: Float, activeColor: Int, inactiveColor: Int) {
            val start = if (fraction in 0f..1f) fraction else target
            if (partiallyEqual(start, target)) {
                cancel()
                fraction = target
                apply(target, activeColor, inactiveColor)
                return
            }
            animateToInternal(start, target, activeColor, inactiveColor)
        }

        private fun animateToInternal(
            start: Float,
            target: Float,
            activeColor: Int,
            inactiveColor: Int,
        ) {
            cancel()
            val duration = (TRANSITION_MS * kotlin.math.abs(target - start)).toLong()
                .coerceIn(MIN_TRANSITION_MS, TRANSITION_MS)
            animator =
                ValueAnimator.ofFloat(start, target).apply {
                    this.duration = duration
                    interpolator = EASE
                    addUpdateListener {
                        val value = it.animatedValue as Float
                        fraction = value
                        apply(value, activeColor, inactiveColor)
                    }
                    start()
                }
        }

        private fun partiallyEqual(a: Float, b: Float): Boolean =
            kotlin.math.abs(a - b) < 0.001f

        private fun apply(value: Float, activeColor: Int, inactiveColor: Int) {
            val f = value.coerceIn(0f, 1f)
            val text = binding.lyricLineText
            text.setTextColor(ColorUtils.blendARGB(inactiveColor, activeColor, f))
            text.alpha = INACTIVE_ALPHA + (1f - INACTIVE_ALPHA) * f
            val scale = INACTIVE_SCALE + (ACTIVE_SCALE - INACTIVE_SCALE) * f
            text.scaleX = scale
            text.scaleY = scale
        }

        fun cancel() {
            animator?.cancel()
            animator = null
        }
    }

    private companion object {
        const val INACTIVE_ALPHA = 0.36f
        const val ACTIVE_SCALE = 1f
        const val INACTIVE_SCALE = 0.955f
        const val TRANSITION_MS = 340L
        const val MIN_TRANSITION_MS = 180L
        val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)
    }
}
