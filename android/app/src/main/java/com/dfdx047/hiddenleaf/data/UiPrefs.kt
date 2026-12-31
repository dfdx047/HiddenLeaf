// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 DFD (dfdx047)
// Additional terms under GPLv3 Section 7(b) apply to DFD (dfdx047) contributions; see NOTICE.

package com.dfdx047.hiddenleaf.data

import android.content.Context
import com.dfdx047.hiddenleaf.ui.theme.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class UiState(val theme: ThemeMode = ThemeMode.DARK, val dynamicColor: Boolean = false)

/** The launcher's own look, kept apart from the engine's settings. */
class UiPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(
        UiState(
            theme = runCatching { ThemeMode.valueOf(prefs.getString("theme", ThemeMode.DARK.name)!!) }.getOrDefault(ThemeMode.DARK),
            dynamicColor = prefs.getBoolean("dynamic", false),
        ),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    fun setTheme(mode: ThemeMode) {
        prefs.edit().putString("theme", mode.name).apply()
        _state.value = _state.value.copy(theme = mode)
    }

    fun setDynamic(on: Boolean) {
        prefs.edit().putBoolean("dynamic", on).apply()
        _state.value = _state.value.copy(dynamicColor = on)
    }
}
