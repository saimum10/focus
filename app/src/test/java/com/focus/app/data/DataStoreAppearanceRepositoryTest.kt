package com.focus.app.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.focus.app.domain.AccentColor
import com.focus.app.domain.Appearance
import com.focus.app.domain.ThemeMode
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataStoreAppearanceRepositoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun defaultsThenSavedValue() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repo = DataStoreAppearanceRepository(
                PreferenceDataStoreFactory.create(scope = scope) { File(folder.root, "a.preferences_pb") },
            )
            assertEquals(Appearance(), repo.appearance.first())
            val changed = Appearance(ThemeMode.Dark, AccentColor.Rose, compact = true)
            repo.save(changed)
            assertEquals(changed, repo.appearance.first())
        } finally {
            scope.coroutineContext[Job]!!.cancelAndJoin()
        }
    }
}
