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
import dagger.hilt.android.AndroidEntryPoint
import org.rivalafk.klyd.R
import org.rivalafk.klyd.databinding.FragmentDownloadsBinding
import org.rivalafk.klyd.databinding.ItemYtdDownloadBinding
import org.rivalafk.klyd.ui.ViewBindingFragment
import org.rivalafk.klyd.util.collectImmediately

/** The download tab, powered by yt-dlp with automatic in-app binary updates. */
@AndroidEntryPoint
class DownloadsFragment : ViewBindingFragment<FragmentDownloadsBinding>() {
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
        binding.downloadUpdate.setOnClickListener { YtdManager.autoUpdate(force = true) }

        collectImmediately(YtdManager.state) { state ->
            binding.downloadYtdInfo.text =
                if (state.updating) state.message else "${state.version} · ${state.message}"
            binding.downloadUpdate.isEnabled = !state.updating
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
        YtdManager.download(url)
        binding.downloadUrlInput.text?.clear()
        Toast.makeText(requireContext(), getString(R.string.lbl_ytd_started), Toast.LENGTH_SHORT)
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
