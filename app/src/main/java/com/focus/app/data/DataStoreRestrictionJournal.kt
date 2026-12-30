package com.focus.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.datastore.preferences.preferencesDataStoreFile
import com.focus.app.domain.RestrictionJournal
import com.focus.app.domain.RestrictionJournalEntry
import java.io.File
import kotlinx.coroutines.flow.first

private const val STORE_NAME = "restriction_journal"

/** Set before the store is first read, so the corruption handler knows which file to keep a copy of. */
@Volatile
private var journalFile: File? = null

private val Context.restrictionJournalStore: DataStore<Preferences> by preferencesDataStore(
    name = STORE_NAME,
    corruptionHandler = ReplaceFileCorruptionHandler {
        // Keep the unreadable bytes and leave a marker: the record is never silently treated as empty.
        journalFile?.let { file ->
            runCatching { file.copyTo(File(file.path + ".corrupt-" + System.currentTimeMillis())) }
        }
        preferencesOf(booleanPreferencesKey(RestrictionJournalCodec.DAMAGED) to true)
    },
)

/**
 * The write-ahead record of what fOCUS may have changed on the device, as one atomic
 * DataStore value set. Local only; holds package names and the previous Do Not Disturb
 * numbers, nothing personal. The constructor takes a [DataStore] so tests can use a temp file.
 */
class DataStoreRestrictionJournal(private val store: DataStore<Preferences>) : RestrictionJournal {

    constructor(context: Context) : this(
        context.applicationContext.let { app ->
            journalFile = app.preferencesDataStoreFile(STORE_NAME)
            app.restrictionJournalStore
        },
    )

    override suspend fun load(): RestrictionJournalEntry? {
        val prefs = store.data.first() // an unreadable file throws IOException; the caller refuses to change anything
        return RestrictionJournalCodec.decode(prefs.asMap().mapKeys { it.key.name })
    }

    override suspend fun save(entry: RestrictionJournalEntry) {
        store.edit { prefs ->
            prefs.clear()
            RestrictionJournalCodec.encode(entry).forEach { (name, value) ->
                when (value) {
                    is Boolean -> prefs[booleanPreferencesKey(name)] = value
                    is Int -> prefs[intPreferencesKey(name)] = value
                    is Long -> prefs[longPreferencesKey(name)] = value
                    is String -> prefs[stringPreferencesKey(name)] = value
                    is Set<*> -> prefs[stringSetPreferencesKey(name)] = value.filterIsInstance<String>().toSet()
                }
            }
        }
    }

    override suspend fun clear() {
        store.edit { it.clear() }
    }
}
