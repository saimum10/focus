package com.focus.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.focus.app.domain.AccentColor
import com.focus.app.domain.Appearance
import com.focus.app.domain.AppearanceRepository
import com.focus.app.domain.ThemeMode
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

private val Context.appearanceStore: DataStore<Preferences> by preferencesDataStore(name = "appearance")

/** Theme, accent and layout. Unknown stored names fall back to the defaults. */
class DataStoreAppearanceRepository(private val store: DataStore<Preferences>) : AppearanceRepository {

    constructor(context: Context) : this(context.applicationContext.appearanceStore)

    override val appearance: Flow<Appearance> = store.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { prefs ->
            Appearance(
                theme = ThemeMode.entries.firstOrNull { it.name == prefs[THEME] } ?: ThemeMode.System,
                accent = AccentColor.entries.firstOrNull { it.name == prefs[ACCENT] } ?: AccentColor.Amber,
                compact = prefs[COMPACT] ?: false,
            )
        }

    override suspend fun save(value: Appearance) {
        store.edit {
            it[THEME] = value.theme.name
            it[ACCENT] = value.accent.name
            it[COMPACT] = value.compact
        }
    }

    private companion object {
        val THEME = stringPreferencesKey("theme")
        val ACCENT = stringPreferencesKey("accent")
        val COMPACT = booleanPreferencesKey("compact")
    }
}
