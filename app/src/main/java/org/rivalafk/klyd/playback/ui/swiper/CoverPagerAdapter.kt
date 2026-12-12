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

import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.rivalafk.klyd.databinding.ItemCoverBinding
import org.rivalafk.klyd.list.adapter.FlexibleListAdapter
import org.rivalafk.klyd.list.adapter.SimpleDiffCallback
import org.rivalafk.klyd.playback.ui.stepper.StepperOverlay
import org.rivalafk.klyd.util.inflater
import org.rivalafk.musikr.Song

/**
 * A [FlexibleListAdapter] that hosts [CoverViewHolder]s containing a [Song]'s cover and step
 * gesture overlays.
 *
 * @param listener The [StepperOverlay.Listener] that step gesture events will be forwarded to
 * @author rival-afk (rival-afk)
 */
class CoverPagerAdapter(
    private val listener: StepperOverlay.Listener,
    private val onLike: (Song) -> Boolean,
) : FlexibleListAdapter<Song, CoverViewHolder>(CoverViewHolder.DIFF_CALLBACK) {

    override fun onCreateViewHolder(parent: ViewGroup, pos: Int) = CoverViewHolder.from(parent)

    override fun onBindViewHolder(viewHolder: CoverViewHolder, pos: Int) {
        viewHolder.bind(currentList[pos], listener, onLike)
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
     * @param listener An [StepperOverlay.Listener] to bind fast seek interactions to.
     */
    fun bind(song: Song, listener: StepperOverlay.Listener, onLike: (Song) -> Boolean) {
        binding.cover.bind(song)
        binding.coverFastSeekOverlay.listener = listener
        binding.coverFastSeekOverlay.likeListener = {
            if (onLike(song)) animateHeart()
        }
        binding.coverLikeHeart.visibility = View.GONE
        binding.coverLikeHeart.alpha = 0f
    }

    private fun animateHeart() {
        val heart = binding.coverLikeHeart
        heart.animate().cancel()
        heart.visibility = View.VISIBLE
        heart.alpha = 0f
        heart.scaleX = 0.4f
        heart.scaleY = 0.4f
        heart
            .animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(140L)
            .withEndAction {
                heart
                    .animate()
                    .alpha(0f)
                    .setStartDelay(420L)
                    .setDuration(260L)
                    .withEndAction { heart.visibility = View.GONE }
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
