/*
 * Copyright (c) 2026 Klyd Project
 * DownloadsFragment.kt is part of Klyd.
 */

package org.rivalafk.klyd.download

import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.rivalafk.klyd.R
import org.rivalafk.klyd.databinding.FragmentDownloadsBinding
import org.rivalafk.klyd.databinding.ItemYtdDownloadBinding
import org.rivalafk.klyd.music.MusicRepository
import org.rivalafk.klyd.ui.ViewBindingFragment
import org.rivalafk.musikr.tag.Name
import org.rivalafk.klyd.util.collectImmediately

/** The download tab, powered by yt-dlp with automatic in-app binary updates. */
@AndroidEntryPoint
class DownloadsFragment : ViewBindingFragment<FragmentDownloadsBinding>() {
    @Inject lateinit var musicRepository: MusicRepository

    private var playlistNames = emptyList<String>()

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentDownloadsBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentDownloadsBinding, savedInstanceState: Bundle?) {
        binding.downloadStart.setOnClickListener { submit(binding) }
        binding.downloadUrlInput.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_GO || action == EditorInfo.IME_ACTION_DONE) {
                submit(binding)
                true
            } else {
                false
            }
        }
        collectImmediately(YtdManager.entries, ::renderEntries)
    }

    private fun submit(binding: FragmentDownloadsBinding) {
        val url = binding.downloadUrlInput.text?.toString()?.trim().orEmpty()
        if (url.isEmpty()) {
            binding.downloadUrlLayout.error = getString(R.string.lbl_ytd_hint)
            return
        }
        binding.downloadUrlLayout.error = null
        playlistNames =
            musicRepository.library?.playlists?.map { playlist ->
                (playlist.name as? Name.Known)?.raw ?: playlist.name.toString()
            }?.sorted().orEmpty()
        if (playlistNames.isEmpty()) {
            Toast.makeText(requireContext(), getString(R.string.lbl_ytd_no_playlist), Toast.LENGTH_SHORT)
                .show()
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.lbl_ytd_pick_playlist)
            .setItems(playlistNames.toTypedArray()) { _, which ->
                YtdManager.download(url, playlistNames[which])
                binding.downloadUrlInput.text?.clear()
                Toast.makeText(requireContext(), getString(R.string.lbl_ytd_started), Toast.LENGTH_SHORT)
                    .show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun renderEntries(entries: List<YtdManager.Entry>) {
        val binding = requireBinding()
        val list = binding.downloadList
        list.removeAllViews()
        for (entry in entries) {
            val item = ItemYtdDownloadBinding.inflate(layoutInflater, list, false)
            item.ytdTitle.text = entry.title
            item.ytdStatus.text =
                if (entry.error.isNullOrBlank()) {
                    entry.status
                } else {
                    "${entry.status}: ${entry.error}"
                }
            item.ytdProgress.progress = entry.progress
            item.ytdRemove.setOnClickListener { YtdManager.remove(entry.url) }
            list.addView(item.root)
        }
    }
}
