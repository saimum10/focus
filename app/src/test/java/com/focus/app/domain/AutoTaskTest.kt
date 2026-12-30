package com.focus.app.domain

import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class AutoTaskTest {
    @Test fun oneOccurrenceRunsOnce() = runBlocking {
        var now = ZonedDateTime.parse("2026-12-30T21:00:00Z")
        var saved = emptyList<AutoTask>()
        var runs = 0
        val tasks = AutoTasks(object : AutoPlatform {
            override fun load() = saved
            override fun save(tasks: List<AutoTask>) = true.also { saved = tasks }
            override fun now() = now
            override fun bootCount() = 1
            override suspend fun run(task: AutoTask) = true.also { runs++ }
            override fun wakeAt(epochMillis: Long?) = Unit
        })
        tasks.add(AutoTask(1, AutoTrigger.Time, AutoAction.KillAll, (1..7).toSet(), 22 * 60, 30))
        now = now.plusMinutes(65)
        tasks.tick()
        tasks.tick()
        assertEquals(1, runs)
        now = now.plusDays(1)
        tasks.tick()
        assertEquals(2, runs)
    }
}
