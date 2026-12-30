package com.focus.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.focus.app.domain.KillJournal
import com.focus.app.domain.KillMethod
import com.focus.app.domain.KillSettings
import com.focus.app.domain.KillSettingsRepository
import com.focus.app.domain.OwnerKillVerdict
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.killStore: DataStore<Preferences> by preferencesDataStore(name = "kill")

/** Kill settings, the Device Owner test verdict and the write-ahead record. */
class DataStoreKillRepository(private val store: DataStore<Preferences>) : KillSettingsRepository, KillJournal {

    constructor(context: Context) : this(context.applicationContext.killStore)

    private val readable: Flow<Preferences> = store.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }

    override val settings: Flow<KillSettings> = readable.map(::read)

    private fun read(prefs: Preferences) = KillSettings(
        method = KillMethod.entries.firstOrNull { it.name == prefs[METHOD] } ?: KillMethod.Auto,
        includeSystem = prefs[SYSTEM] ?: false,
        confirm = prefs[CONFIRM] ?: true,
        autoOnScreenOff = prefs[SCREEN_OFF] ?: false,
    )

    override suspend fun update(change: (KillSettings) -> KillSettings) {
        store.edit {
            val next = change(read(it))
            it[METHOD] = next.method.name
            it[SYSTEM] = next.includeSystem
            it[CONFIRM] = next.confirm
            it[SCREEN_OFF] = next.autoOnScreenOff
        }
    }

    override suspend fun ownerVerdict(build: String): OwnerKillVerdict {
        val prefs = readable.first()
        if (prefs[VERDICT_BUILD] != build) return OwnerKillVerdict.Untested
        return OwnerKillVerdict.entries.firstOrNull { it.name == prefs[VERDICT] } ?: OwnerKillVerdict.Untested
    }

    override suspend fun saveOwnerVerdict(build: String, verdict: OwnerKillVerdict) {
        store.edit {
            it[VERDICT_BUILD] = build
            it[VERDICT] = verdict.name
        }
    }

    /** Unlike the settings, an unreadable record must not look empty: the IOException goes up. */
    override suspend fun load(): Set<String> = store.data.first()[PENDING] ?: emptySet()

    override suspend fun save(packages: Set<String>) {
        store.edit { it[PENDING] = packages }
    }

    private companion object {
        val METHOD = stringPreferencesKey("method")
        val SYSTEM = booleanPreferencesKey("include_system")
        val CONFIRM = booleanPreferencesKey("confirm")
        val SCREEN_OFF = booleanPreferencesKey("auto_screen_off")
        val VERDICT = stringPreferencesKey("owner_verdict")
        val VERDICT_BUILD = stringPreferencesKey("owner_verdict_build")
        val PENDING = stringSetPreferencesKey("pending")
    }
}
