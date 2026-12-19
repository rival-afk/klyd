/*
 * Copyright (c) 2026 Klyd Project
 * CoverPagerAdapter.kt is part of Klyd.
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
 
package org.rivalafk.klyd.playback.ui.swiper

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.view.animation.DecelerateInterpolator
import kotlin.random.Random
import androidx.recyclerview.widget.RecyclerView
import org.rivalafk.klyd.R
import org.rivalafk.klyd.databinding.ItemCoverBinding
import org.rivalafk.klyd.list.adapter.FlexibleListAdapter
import org.rivalafk.klyd.list.adapter.SimpleDiffCallback
import org.rivalafk.klyd.util.inflater
import org.rivalafk.musikr.Song

/**
 * A [FlexibleListAdapter] that hosts [CoverViewHolder]s containing a [Song]'s cover and like
 * gesture surface.
 *
 * @author rival-afk (rival-afk)
 */
class CoverPagerAdapter(
    private val onLike: (Song, Boolean) -> Boolean,
) : FlexibleListAdapter<Song, CoverViewHolder>(CoverViewHolder.DIFF_CALLBACK) {

    override fun onCreateViewHolder(parent: ViewGroup, pos: Int) = CoverViewHolder.from(parent)

    override fun onBindViewHolder(viewHolder: CoverViewHolder, pos: Int) {
        viewHolder.bind(currentList[pos], onLike)
    }
}

/**
 * A [RecyclerView.ViewHolder] that displays a [Song]'s cover and step gesture overlays.
 *
 * @author rival-afk (rival-afk)
 */
class CoverViewHolder private constructor(private val binding: ItemCoverBinding) :
    RecyclerView.ViewHolder(binding.root) {
    /**
     * Bind new data to this instance.
     *
     * @param song The new [Song] to bind.
     * @param onLike Called when the cover is double-tapped.
     */
    fun bind(song: Song, onLike: (Song, Boolean) -> Boolean) {
        binding.cover.bind(song)
        binding.coverHeartLayer.removeAllViews()
        binding.coverFastSeekOverlay.resetTapSeries()
        binding.coverFastSeekOverlay.likeListener = { startsSeries ->
            if (onLike(song, startsSeries)) spawnHeart()
        }
    }

    private fun spawnHeart() {
        val context = binding.root.context
        val density = context.resources.displayMetrics.density
        val size = (96f * density).toInt()
        val heart =
            ImageView(context).apply {
                setImageResource(R.drawable.ic_heart_24)
                imageTintList =
                    android.content.res.ColorStateList.valueOf(Color.WHITE)
                contentDescription = null
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                scaleType = ImageView.ScaleType.FIT_CENTER
                elevation = 12f * density
                alpha = 0f
                scaleX = 0.42f
                scaleY = 0.42f
                translationX = Random.nextInt(-3, 4) * 8f * density
                translationY = Random.nextInt(-2, 3) * 6f * density
                rotation = Random.nextInt(-12, 13).toFloat()
            }
        val params = FrameLayout.LayoutParams(size, size, Gravity.CENTER)
        binding.coverHeartLayer.addView(heart, params)
        heart
            .animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(140L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                heart
                    .animate()
                    .alpha(0f)
                    .translationY(heart.translationY - 28f * density)
                    .scaleX(1.18f)
                    .scaleY(1.18f)
                    .setStartDelay(420L)
                    .setDuration(260L)
                    .setInterpolator(DecelerateInterpolator())
                    .withEndAction {
                        binding.coverHeartLayer.removeView(heart)
                    }
                    .start()
            }
            .start()
    }

    companion object {
        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            CoverViewHolder(ItemCoverBinding.inflate(parent.context.inflater, parent, false))

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<Song>() {
                override fun areContentsTheSame(oldItem: Song, newItem: Song) =
                    oldItem.cover == newItem.cover
            }
    }
}
