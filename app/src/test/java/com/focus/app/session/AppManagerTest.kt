package com.focus.app.session

import com.focus.app.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class AppManagerTest {
    private inline fun <reified T> stub(crossinline answer: (String) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, _ -> answer(m.name) } as T

    @Test fun systemRemovalIsRecordedAndLockedOrOwnedAppsAreRefused() = runBlocking {
        var saved = emptyList<RemovedApp>()
        val manager = AppManager(
            source = stub { null },
            ops = stub { true },
            store = object : RemovedAppsStore {
                override suspend fun load() = saved
                override suspend fun save(apps: List<RemovedApp>) { saved = apps }
            },
            device = stub { true },
            settings = stub { flowOf(KillSettings()) },
            guard = object : DeviceGuard {
                override suspend fun <T> withOwnedSuspensions(block: suspend (Set<String>?) -> T) = block(setOf("a.owned"))
            },
            io = Dispatchers.Unconfined,
        )
        assertFalse(manager.remove(ManagedApp("a.locked", "L", system = true, locked = true)))
        assertFalse(manager.remove(ManagedApp("a.owned", "O", system = true, locked = false)))
        assertTrue(manager.remove(ManagedApp("a.sys", "S", system = true, locked = false)))
        assertEquals(listOf("a.sys"), saved.map { it.packageName })
    }
}
