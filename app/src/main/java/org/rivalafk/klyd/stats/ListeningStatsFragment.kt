/*
 * Copyright (c) 2026 Klyd Project
 * ListeningStatsFragment.kt is part of Klyd.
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

package org.rivalafk.klyd.stats

import android.os.Bundle
import android.graphics.Color
import android.view.LayoutInflater
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.navigation.findNavController
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import org.rivalafk.klyd.R
import org.rivalafk.klyd.databinding.FragmentListeningStatsBinding
import org.rivalafk.klyd.music.ListeningStats
import org.rivalafk.klyd.music.MusicRepository
import org.rivalafk.klyd.music.ReactionLog
import org.rivalafk.klyd.music.ReactionState
import org.rivalafk.klyd.music.ReactionType
import org.rivalafk.klyd.ui.ViewBindingFragment
import org.rivalafk.musikr.Music

/** 1.1: live, year/hour-bucketed listening statistics. */
@AndroidEntryPoint
class ListeningStatsFragment : ViewBindingFragment<FragmentListeningStatsBinding>() {
    @Inject lateinit var musicRepository: MusicRepository

    private var ticker: Job? = null
    private var lastContentSignature: String? = null

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentListeningStatsBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentListeningStatsBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        binding.statsToolbar.setNavigationOnClickListener {
            requireActivity().findNavController(R.id.nav_host).navigateUp()
        }
        binding.statsExport.setOnClickListener {
            val name =
                ListeningStats.export(
                    requireContext(),
                    durationResolver = { uid ->
                        Music.UID.fromString(uid)?.let { parsed ->
                            musicRepository.library?.findSong(parsed)?.durationMs ?: 0L
                        } ?: 0L
                    },
                )
            val message =
                if (name != null) {
                    getString(R.string.fmt_stats_exported, name)
                } else {
                    getString(R.string.msg_stats_export_failed)
                }
            Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
        }
        binding.statsExportReactions.setOnClickListener {
            val name = ReactionLog.export(requireContext())
            val message =
                if (name != null) {
                    getString(R.string.fmt_stats_exported, name)
                } else {
                    getString(R.string.msg_stats_export_failed)
                }
            Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
        }
        binding.statsClear.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.lbl_clear)
                .setMessage(R.string.msg_listening_stats_empty)
                .setPositiveButton(R.string.lbl_clear) { _, _ ->
                    ListeningStats.clear()
                    lastContentSignature = null
                    update()
                }
                .setNegativeButton(R.string.lbl_cancel, null)
                .show()
        }

        ticker =
            viewLifecycleOwner.lifecycleScope.launch {
                while (isActive) {
                    update()
                    delay(1000L)
                }
            }
    }

    override fun onDestroyBinding(binding: FragmentListeningStatsBinding) {
        ticker?.cancel()
        ticker = null
        super.onDestroyBinding(binding)
    }

    private fun update() {
        if (binding == null) return
        val binding = requireBinding()
        val entries = ListeningStats.snapshot()
        val totalMs = entries.sumOf { it.listenedMs }
        val year = Calendar.getInstance().get(Calendar.YEAR)
        val yearMs = entries.filter { it.year == year }.sumOf { it.listenedMs }

        binding.statsTotal.text =
            getString(R.string.fmt_stats_total, ListeningStats.formatDuration(totalMs))
        binding.statsYearMinutes.text = getString(
            R.string.fmt_year_minutes,
            yearMs / 60_000L,
            year,
        )

        val reactions = ReactionLog.snapshot()
        val reactionState = ReactionState.state.value
        val reactionsSignature =
            "${reactions.size}|${reactionState.liked.size}|${reactionState.disliked.size}"
        binding.statsReactions.text =
            buildString {
                append(
                    getString(
                        R.string.fmt_reaction_summary,
                        reactionState.liked.size,
                        reactionState.disliked.size,
                        reactions.size,
                    ),
                )
                if (reactions.isEmpty()) {
                    append("\n").append(getString(R.string.msg_reactions_empty))
                } else {
                    reactions.takeLast(25).reversed().forEach { event ->
                        append("\n")
                            .append(
                                getString(
                                    R.string.fmt_reaction_event,
                                    reactionTime(event.timeMs),
                                    event.title,
                                    reactionTypeLabel(event.type),
                                    event.streak,
                                ),
                            )
                    }
                }
            }

        // Minute-level content rarely changes; avoid inflating/rebinding all rows every second.
        val signature =
            "${entries.size}|${entries.sumOf { it.listenedMs / 60_000L }}|" +
                "${entries.sumOf { it.plays }}|${yearMs / 60_000L}|$reactionsSignature"
        if (signature == lastContentSignature) return
        lastContentSignature = signature

        binding.statsTopTracks.removeAllViews()
        topRows(entries.groupBy { it.title })
            .forEach { binding.statsTopTracks.addView(row(it, R.drawable.ic_play_24)) }

        binding.statsTopPlaylists.removeAllViews()
        entries
            .filter { it.playlist.isNotEmpty() }
            .groupBy { it.playlist }
            .map { (name, values) ->
                val ms = values.sumOf { it.listenedMs }
                val duration = values.distinctBy { it.uid }.sumOf { it.durationMs }
                Triple(name, ms, if (duration > 0L) ms / duration else 0L)
            }
            .sortedByDescending { it.second }
            .take(5)
            .map { (name, ms, plays) ->
                getString(R.string.fmt_stat_plays, name, plays, ListeningStats.formatDuration(ms))
            }
            .forEach { binding.statsTopPlaylists.addView(row(it, R.drawable.ic_playlist_24)) }

        binding.statsTopArtists.removeAllViews()
        entries
            .groupBy { it.artists.ifEmpty { getString(R.string.lbl_unknown_artist) } }
            .map { (artist, values) -> artist to values.sumOf { it.listenedMs } }
            .sortedByDescending { it.second }
            .take(5)
            .map { (artist, ms) ->
                getString(R.string.fmt_stat_row, artist, ListeningStats.formatDuration(ms))
            }
            .forEach { binding.statsTopArtists.addView(row(it, R.drawable.ic_person_24)) }

        if (entries.isEmpty()) {
            binding.statsDetails.text = getString(R.string.msg_listening_stats_empty)
            return
        }

        val builder = StringBuilder()
        appendSection(builder, R.string.lbl_stats_time_of_day) {
            entries
                .groupBy { it.dayPart }
                .map { (part, values) -> dayPartLabel(part) to values.sumOf { it.listenedMs } }
                .sortedByDescending { it.second }
                .map { (label, ms) ->
                    getString(R.string.fmt_stats_daypart, label, ListeningStats.formatDuration(ms)) to ms
                }
        }
        appendSection(builder, R.string.lbl_stats_years) {
            entries
                .groupBy { it.year }
                .map { it.key.toString() to it.value.sumOf { entry -> entry.listenedMs } }
                .sortedByDescending { it.first }
        }
        builder.append("\n").append(getString(R.string.lbl_stats_hours))
        entries
            .groupBy { it.hour }
            .map { it.key to it.value.sumOf { entry -> entry.listenedMs } }
            .sortedByDescending { it.first }
            .forEach { (hour, ms) ->
                builder.append("\n").append(
                    getString(R.string.fmt_stats_hour, hour, ListeningStats.formatDuration(ms)),
                )
            }
        binding.statsDetails.text = builder.toString().trim()
    }

    private fun topRows(groups: Map<String, List<ListeningStats.Entry>>): List<String> =
        groups
            .map { (label, values) ->
                Triple(label, values.sumOf { it.listenedMs }, values.sumOf { it.estimatedPlays() })
            }
            .sortedByDescending { it.second }
            .take(5)
            .map { (label, ms, plays) ->
                getString(R.string.fmt_stat_plays, label, plays, ListeningStats.formatDuration(ms))
            }

    private fun row(text: String, icon: Int = R.drawable.ic_stats_24): TextView {
        val density = resources.displayMetrics.density
        return TextView(requireContext()).apply {
            this.text = text
            setTextColor(themeColor(android.R.attr.textColorPrimary))
            textSize = 14f
            setCompoundDrawablesWithIntrinsicBounds(icon, 0, 0, 0)
            compoundDrawablePadding = (10 * density).toInt()
            setPadding(0, (6 * density).toInt(), 0, (6 * density).toInt())
        }
    }

    private fun themeColor(attr: Int): Int {
        val array = requireContext().theme.obtainStyledAttributes(intArrayOf(attr))
        val color = array.getColor(0, Color.WHITE)
        array.recycle()
        return color
    }

    private fun appendSection(
        builder: StringBuilder,
        titleRes: Int,
        rows: () -> List<Pair<String, Long>>,
    ) {
        builder.append(getString(titleRes)).append("\n")
        rows().forEach { (label, ms) ->
            builder.append("  ")
                .append(label)
                .append(" — ")
                .append(ListeningStats.formatDuration(ms))
                .append("\n")
        }
        builder.append("\n")
    }

    private fun reactionTime(timeMs: Long): String =
        SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(timeMs))

    private fun reactionTypeLabel(type: ReactionType): String =
        getString(
            when (type) {
                ReactionType.LIKE -> R.string.lbl_reaction_like
                ReactionType.UNLIKE -> R.string.lbl_reaction_unlike
                ReactionType.DISLIKE -> R.string.lbl_reaction_dislike
                ReactionType.UNDISLIKE -> R.string.lbl_reaction_undislike
            },
        )

    private fun dayPartLabel(part: ListeningStats.DayPart) =
        getString(
            when (part) {
                ListeningStats.DayPart.MORNING -> R.string.lbl_morning
                ListeningStats.DayPart.DAY -> R.string.lbl_day
                ListeningStats.DayPart.EVENING -> R.string.lbl_evening
                ListeningStats.DayPart.NIGHT -> R.string.lbl_night
            },
        )
}
