package com.focus.app.domain

import kotlinx.coroutines.flow.Flow

enum class ThemeMode { System, Light, Dark }

enum class AccentColor { Sage, Blue, Teal, Violet, Amber, Rose }

data class Appearance(
    val theme: ThemeMode = ThemeMode.System,
    val accent: AccentColor = AccentColor.Amber,
    val compact: Boolean = false,
)

interface AppearanceRepository {
    val appearance: Flow<Appearance>

    suspend fun save(value: Appearance)
}
