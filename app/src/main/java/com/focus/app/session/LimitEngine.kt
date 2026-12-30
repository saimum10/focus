package com.focus.app.session

import com.focus.app.domain.*
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Keeps its own record of what it suspended, so it and a focus session never free each other's apps for good. */
class LimitEngine(
    private val apps: InstalledAppsSource,
    private val platform: LimitPlatform,
    private val guard: DeviceGuard,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : DailyLimit {
    private val mutex = Mutex()

    override suspend fun set(weekday: Int, minutes: Int): Boolean = mutex.withLock {
        withContext(io) {
            val today = platform.time().day
            platform.save(platform.load().rolled(today).copy(day = today).set(weekday, minutes.coerceIn(0, 1440)))
        }
    }

    override suspend fun tick(): LimitStatus = mutex.withLock {
        withContext(io) {
            val time = platform.time()
            val state = platform.load().rolled(time.day)
            platform.save(state)
            val minutes = state.now[java.time.LocalDate.ofEpochDay(time.day).dayOfWeek.value - 1]
            val found = apps.loadApps()
            val excluded = found.filter { it.isProtected }.map { it.packageName }.toSet() + apps.essentialPackages()
            val used = platform.events(time.dayStart - 6 * 3_600_000L, time.wall)
                ?.let { foregroundMillis(it, excluded, time.dayStart, time.wall) }
            // Without Usage access the time is unknown, so a set limit blocks.
            val blocked = minutes > 0 && (used == null || used >= minutes * 60_000L)
            if (minutes > 0 && used != null && !blocked) {
                val left = ((minutes * 60_000L - used) / 60_000L).toInt()
                if (left < 15) platform.warn(time.day, if (left < 5) 5 else 15)
            }
            reconcile(if (blocked) found.map { it.packageName }.toSet() - excluded else emptySet())
            LimitStatus(used, minutes, blocked, platform.canBlock(), state.next)
        }
    }

    private suspend fun reconcile(want: Set<String>) = guard.withOwnedSuspensions { session ->
        val mine = platform.owned()
        if (session == null || (mine.isEmpty() && want.isEmpty()) || !platform.canBlock()) {
            return@withOwnedSuspensions
        }
        val release = mine - want
        val free = release - session
        if (free.isNotEmpty()) platform.setSuspended(free, false)
        val stuck = free.filter { platform.isSuspended(it) == true }
        // Never adopt what someone else already suspended.
        val add = want.filter { it !in session && platform.isSuspended(it) == false }.toSet()
        // Recorded before suspending.
        if (platform.saveOwned(mine - release + stuck + add) && add.isNotEmpty()) platform.setSuspended(add, true)
    }
}
