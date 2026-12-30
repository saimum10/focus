package com.focus.app.session

import com.focus.app.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LimitTest {
    @Test fun looserValuesWaitForTheNextDay() {
        val set = LimitState(day = 1).set(0, 60).set(0, 90)
        assertEquals(60, set.now[0])
        assertEquals(90, set.rolled(2).now[0])
        assertEquals(60, set.set(0, 0).now[0])
    }

    @Test fun blocksOnlyItsOwnAndReleasesNextDay() = runBlocking {
        val suspended = hashSetOf("a.foreign")
        var owned = emptySet<String>()
        var day = 4L // a Monday
        var state = LimitState(List(7) { 1 }, day = day)
        val platform = object : LimitPlatform {
            override fun time() = TrustedTime(100_000, day, 0)
            override fun load() = state
            override fun save(s: LimitState) = true.also { state = s }
            override fun owned() = owned
            override fun saveOwned(packages: Set<String>) = true.also { owned = packages }
            override fun events(from: Long, to: Long) =
                if (day == 4L) listOf(LimitEvent(0, "k", "a.user", true)) else emptyList()
            override fun canBlock() = true
            override fun setSuspended(packages: Set<String>, on: Boolean) {
                if (on) suspended += packages else suspended -= packages
            }
            override fun isSuspended(packageName: String) = packageName in suspended
            override fun warn(day: Long, minutesLeft: Int) = Unit
        }
        val source = object : InstalledAppsSource {
            override suspend fun loadApps() = listOf("a.user", "a.foreign", "a.session")
                .map { DiscoveredApp(it, it) } + DiscoveredApp("a.phone", "p", ProtectionReason.Phone)
            override fun changes() = emptyFlow<Unit>()
        }
        val guard = object : DeviceGuard {
            override suspend fun <T> withOwnedSuspensions(block: suspend (Set<String>?) -> T) = block(setOf("a.session"))
        }
        val engine = LimitEngine(source, platform, guard, Dispatchers.Unconfined)
        assertTrue(engine.tick().blocked)
        assertEquals(setOf("a.user"), owned)
        day = 5
        state = state.copy(next = List(7) { 0 })
        assertFalse(engine.tick().blocked)
        assertEquals(setOf("a.foreign"), suspended)
        assertEquals(emptySet<String>(), owned)
    }
}
