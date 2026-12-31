package com.focus.app.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.focus.app.domain.CreatedProfilesStore
import kotlinx.coroutines.flow.first

private val Context.profileStore by preferencesDataStore(name = "created_profiles")
private val KEY = stringSetPreferencesKey("profiles")

class DataStoreCreatedProfiles(private val context: Context) : CreatedProfilesStore {
    override suspend fun load(): Map<Long, String> =
        context.profileStore.data.first()[KEY].orEmpty().mapNotNull { line ->
            val serial = line.substringBefore('\t').toLongOrNull() ?: return@mapNotNull null
            serial to line.substringAfter('\t')
        }.toMap()

    override suspend fun save(profiles: Map<Long, String>) {
        context.profileStore.edit { prefs -> prefs[KEY] = profiles.map { "${it.key}\t${it.value}" }.toSet() }
    }
}
