package com.focus.app.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.focus.app.domain.*
import kotlinx.coroutines.flow.first

private val Context.removedStore by preferencesDataStore(name = "removed_apps")
private val KEY = stringSetPreferencesKey("apps")

class DataStoreRemovedApps(private val context: Context) : RemovedAppsStore {
    override suspend fun load(): List<RemovedApp> =
        context.removedStore.data.first()[KEY].orEmpty().mapNotNull { line ->
            val parts = line.split('\t', limit = 3)
            val method = RemoveMethod.entries.firstOrNull { it.name == parts.getOrNull(1) }
            if (parts.size == 3 && method != null) RemovedApp(parts[0], parts[2], method) else null
        }

    override suspend fun save(apps: List<RemovedApp>) {
        context.removedStore.edit { prefs ->
            prefs[KEY] = apps.map { "${it.packageName}\t${it.method.name}\t${it.label}" }.toSet()
        }
    }
}
