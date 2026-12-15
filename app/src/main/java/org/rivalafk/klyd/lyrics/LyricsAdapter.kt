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

import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import org.rivalafk.klyd.databinding.ItemLyricLineBinding

/**
 * Large, line-by-line lyric text. The active line is bright and fully opaque; the rest fade back
 * instead of disappearing, so the eye keeps its place while the list scrolls.
 */
class LyricsAdapter : RecyclerView.Adapter<LyricsAdapter.Holder>() {
    private val lines = mutableListOf<LyricLine>()
    private var currentIndex = -1
    private var synchronized = true

    var onLineClick: ((LyricLine) -> Unit)? = null

    fun submit(newLines: List<LyricLine>, isSynchronized: Boolean) {
        lines.clear()
        lines.addAll(newLines)
        currentIndex = -1
        synchronized = isSynchronized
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
        val text = holder.binding.lyricLineText
        text.text = line.text

        val activeColor =
            MaterialColors.getColor(text, com.google.android.material.R.attr.colorOnSurface)
        val inactiveColor =
            MaterialColors.getColor(text, com.google.android.material.R.attr.colorOnSurfaceVariant)
        text.setTextColor(if (active) activeColor else inactiveColor)

        text.animate().cancel()
        if (text.isLaidOut) {
            text.animate()
                .alpha(if (active) 1f else INACTIVE_ALPHA)
                .setDuration(FADE_MS)
                .setInterpolator(DecelerateInterpolator())
                .start()
        } else {
            text.alpha = if (active) 1f else INACTIVE_ALPHA
        }

        holder.binding.root.setOnClickListener { onLineClick?.invoke(line) }
    }

    class Holder(val binding: ItemLyricLineBinding) : RecyclerView.ViewHolder(binding.root)

    private companion object {
        private const val INACTIVE_ALPHA = 0.36f
        private const val FADE_MS = 240L
    }
}
