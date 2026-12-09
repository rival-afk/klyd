/*
 * Copyright (c) 2026 Klyd Project
 * SettingsTabFragment.kt is part of Klyd.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.rivalafk.klyd.home

import android.os.Bundle
import android.view.LayoutInflater
import androidx.fragment.app.activityViewModels
import dagger.hilt.android.AndroidEntryPoint
import org.rivalafk.klyd.databinding.FragmentSettingsTabBinding
import org.rivalafk.klyd.ui.ViewBindingFragment

/** The bottom navigation settings tab, holding what used to be the home overflow menu. */
@AndroidEntryPoint
class SettingsTabFragment : ViewBindingFragment<FragmentSettingsTabBinding>() {
    private val homeModel: HomeViewModel by activityViewModels()

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentSettingsTabBinding.inflate(inflater)

    override fun onBindingCreated(
        binding: FragmentSettingsTabBinding,
        savedInstanceState: Bundle?,
    ) {
        binding.settingsTabOpen.setOnClickListener { homeModel.showSettings() }
        binding.settingsTabStats.setOnClickListener { homeModel.showListeningStats() }
        binding.settingsTabAbout.setOnClickListener { homeModel.showAbout() }
    }
}
