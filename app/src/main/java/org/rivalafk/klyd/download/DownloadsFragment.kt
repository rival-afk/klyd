/*
 * Copyright (c) 2026 Klyd Project
 * DownloadsFragment.kt is part of Klyd.
 */

package org.rivalafk.klyd.download

import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import dagger.hilt.android.AndroidEntryPoint
import org.rivalafk.klyd.R
import org.rivalafk.klyd.databinding.FragmentDownloadsBinding
import org.rivalafk.klyd.ui.ViewBindingFragment

/**
 * The download tab. URLs are persisted locally; the YTD backend that performs the actual
 * extraction is hooked up through [enqueue], so this screen stays usable while it is wired.
 */
@AndroidEntryPoint
class DownloadsFragment : ViewBindingFragment<FragmentDownloadsBinding>() {
    private val prefs by lazy {
        requireContext().getSharedPreferences("klyd_downloads", android.content.Context.MODE_PRIVATE)
    }

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentDownloadsBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentDownloadsBinding, savedInstanceState: Bundle?) {
        binding.downloadStart.setOnClickListener {
            val url = binding.downloadUrlInput.text?.toString()?.trim().orEmpty()
            if (url.isEmpty()) {
                binding.downloadUrlInput.error = getString(R.string.lbl_ytd_hint)
                return@setOnClickListener
            }
            enqueue(url)
            binding.downloadUrlInput.text?.clear()
            render(binding)
            Toast.makeText(requireContext(), getString(R.string.lbl_ytd_coming), Toast.LENGTH_SHORT).show()
        }
        render(binding)
    }

    private fun enqueue(url: String) {
        val current = prefs.getStringSet(KEY_URLS, emptySet()).orEmpty().toMutableSet()
        current.add(url)
        prefs.edit().putStringSet(KEY_URLS, current).apply()
    }

    private fun render(binding: FragmentDownloadsBinding) {
        val list = binding.downloadList
        list.removeAllViews()
        val urls = prefs.getStringSet(KEY_URLS, emptySet()).orEmpty().sorted()
        binding.downloadStatus.text =
            if (urls.isEmpty()) {
                getString(R.string.lbl_ytd_coming)
            } else {
                getString(R.string.lbl_ytd_queued, urls.size)
            }
        for (url in urls) {
            val row = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams =
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
            }
            val label =
                TextView(requireContext()).apply {
                    text = url
                    layoutParams =
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
            val remove =
                Button(requireContext()).apply {
                    text = getString(R.string.lbl_remove)
                    setOnClickListener {
                        val current = prefs.getStringSet(KEY_URLS, emptySet()).orEmpty().toMutableSet()
                        current.remove(url)
                        prefs.edit().putStringSet(KEY_URLS, current).apply()
                        render(binding)
                    }
                }
            row.addView(label)
            row.addView(remove)
            list.addView(row)
        }
    }

    private companion object {
        const val KEY_URLS = "urls"
    }
}
