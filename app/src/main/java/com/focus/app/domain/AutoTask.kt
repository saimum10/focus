package com.focus.app.domain

import java.time.ZonedDateTime
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class AutoTrigger { Time, Boot }
enum class AutoAction { KillAll, StartFocus, BlockReels }
enum class AutoResult { Never, Running, Done, Failed }

/** [days] are 1 (Monday) to 7; [minute] is minute of the day. [lastKey] names the last occurrence handled. */
data class AutoTask(
    val id: Long, val trigger: AutoTrigger, val action: AutoAction, val days: Set<Int>, val minute: Int,
    val minutes: Int, val enabled: Boolean = true, val lastKey: String = "", val lastRun: Long = 0,
    val result: AutoResult = AutoResult.Never,
)

private const val LATE_MINUTES = 30L

private fun AutoTask.at(now: ZonedDateTime, offset: Long): ZonedDateTime? {
    val date = now.toLocalDate().plusDays(offset)
    return if (date.dayOfWeek.value in days) date.atTime(minute / 60, minute % 60).atZone(now.zone) else null
}

/** The time occurrence due now (up to 30 minutes late), as a key; null if none. */
fun AutoTask.dueKey(now: ZonedDateTime): String? = listOf(0L, -1L).mapNotNull { at(now, it) }
    .firstOrNull { !it.isAfter(now) && it.plusMinutes(LATE_MINUTES).isAfter(now) }
    ?.let { "${it.toLocalDate()}@$minute" }

fun AutoTask.nextAt(now: ZonedDateTime): ZonedDateTime? =
    (0L..7L).firstNotNullOfOrNull { d -> at(now, d)?.takeIf { it.isAfter(now) } }

interface AutoPlatform {
    fun load(): List<AutoTask>
    fun save(tasks: List<AutoTask>): Boolean
    fun now(): ZonedDateTime
    fun bootCount(): Int
    suspend fun run(task: AutoTask): Boolean
    /** Null cancels. */
    fun wakeAt(epochMillis: Long?)
}

class AutoTasks(private val platform: AutoPlatform) {
    private val mutex = Mutex()

    fun list() = platform.load()

    suspend fun add(task: AutoTask) = edit { list ->
        // A time that already passed today must not fire on creation.
        list + task.copy(lastKey = task.dueKey(platform.now()).orEmpty())
    }

    suspend fun toggle(id: Long) = edit { list ->
        list.map { if (it.id == id) it.copy(enabled = !it.enabled, lastKey = it.dueKey(platform.now()) ?: it.lastKey) else it }
    }

    suspend fun delete(id: Long) = edit { list -> list.filter { it.id != id } }

    private suspend fun edit(change: (List<AutoTask>) -> List<AutoTask>) {
        mutex.withLock { platform.save(change(platform.load())); schedule() }
    }

    suspend fun tick(booted: Boolean = false) = mutex.withLock {
        for (task in platform.load().filter { it.enabled }) {
            val key = when (task.trigger) {
                AutoTrigger.Time -> task.dueKey(platform.now())
                AutoTrigger.Boot -> if (booted) "boot:${platform.bootCount()}" else null
            }
            if (key == null || key == task.lastKey) continue
            fun record(result: AutoResult) = platform.save(platform.load().map {
                if (it.id == task.id) it.copy(lastKey = key, lastRun = platform.now().toInstant().toEpochMilli(), result = result) else it
            })
            // Recorded before running, so a crash cannot make it fire twice.
            if (!record(AutoResult.Running)) continue
            val ok = runCatching { platform.run(task) }.getOrDefault(false)
            record(if (ok) AutoResult.Done else AutoResult.Failed)
        }
        schedule()
    }

    private fun schedule() = platform.wakeAt(
        platform.load().filter { it.enabled && it.trigger == AutoTrigger.Time }
            .mapNotNull { it.nextAt(platform.now())?.toInstant()?.toEpochMilli() }.minOrNull(),
    )
}

interface AutoHolder { val autoTasks: AutoTasks }
