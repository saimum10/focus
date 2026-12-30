package com.focus.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.datastore.preferences.preferencesDataStoreFile
import com.focus.app.domain.SessionState
import com.focus.app.domain.SessionStore
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.first

private const val STATE_KEY = "state"
private const val STORE_NAME = "session_state"

@Volatile
private var stateFile: File? = null

private val Context.sessionStateStore: DataStore<Preferences> by preferencesDataStore(
    name = STORE_NAME,
    corruptionHandler = ReplaceFileCorruptionHandler {
        stateFile?.let { file ->
            runCatching { file.copyTo(File(file.path + ".corrupt-" + System.currentTimeMillis())) }
        }
        // Undecodable on purpose: load() reports it instead of showing Idle.
        preferencesOf(stringPreferencesKey(STATE_KEY) to "damaged")
    },
)

/**
 * The current session state as one atomic DataStore value (so a crash can never leave a
 * half-written session). Local only. The constructor takes a [DataStore] so tests can use a temp file.
 */
class DataStoreSessionStore(private val store: DataStore<Preferences>) : SessionStore {

    constructor(context: Context) : this(
        context.applicationContext.let { app ->
            stateFile = app.preferencesDataStoreFile(STORE_NAME)
            app.sessionStateStore
        },
    )

    override suspend fun load(): SessionState? {
        // An unreadable file throws IOException; the engine reports that instead of guessing.
        val text = store.data.first()[KEY_STATE] ?: return null
        SessionStateCodec.decode(text)?.let { return it }
        // Keep a copy before anything can overwrite it, then say it is unreadable.
        store.edit { prefs -> prefs[KEY_QUARANTINE] = text }
        throw IOException("Stored session state cannot be decoded")
    }

    override suspend fun save(state: SessionState) {
        store.edit { prefs -> prefs[KEY_STATE] = SessionStateCodec.encode(state) }
    }

    private companion object {
        val KEY_STATE = stringPreferencesKey(STATE_KEY)
        val KEY_QUARANTINE = stringPreferencesKey("state_quarantine")
    }
}
