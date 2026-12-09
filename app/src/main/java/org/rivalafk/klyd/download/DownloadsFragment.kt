/*
 * Copyright (c) 2026 Klyd Project
 * DownloadsFragment.kt is part of Klyd.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.rivalafk.klyd.download

import android.os.Bundle
import android.view.LayoutInflater
import android.widget.Toast
import dagger.hilt.android.AndroidEntryPoint
import org.rivalafk.klyd.R
import org.rivalafk.klyd.databinding.FragmentDownloadsBinding
import org.rivalafk.klyd.ui.ViewBindingFragment

/**
 * The download tab. The YTD (YouTube downloader) backend is not wired up yet; this screen is the
 * integration point where URLs will be entered and results will be listed.
 */
@AndroidEntryPoint
class DownloadsFragment : ViewBindingFragment<FragmentDownloadsBinding>() {
    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentDownloadsBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentDownloadsBinding, savedInstanceState: Bundle?) {
        binding.downloadStart.setOnClickListener {
            val url = binding.downloadUrlInput.text?.toString()?.trim().orEmpty()
            if (url.isEmpty()) {
                binding.downloadUrlInput.error = getString(R.string.lbl_ytd_hint)
                return@setOnClickListener
            }
            Toast.makeText(
                requireContext(),
                getString(R.string.lbl_ytd_coming),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }
}
