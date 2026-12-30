package com.focus.app.domain

import com.focus.app.domain.UsageEventKind.Paused
import com.focus.app.domain.UsageEventKind.Resumed
import com.focus.app.domain.UsageEventKind.ScreenOff
import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenTimeTest {
    private fun e(time: Long, activity: String, kind: UsageEventKind) = UsageEvent(time, activity, kind)

    private fun total(vararg events: UsageEvent) = ScreenTime.total(events.toList(), 100L, 200L)

    @Test
    fun noEventsIsZero() = assertEquals(0L, total())

    @Test
    fun clipsToTheStartOfTheDay() = assertEquals(20L, total(e(50, "a", Resumed), e(120, "a", Paused)))

    @Test
    fun overlappingActivitiesCountOnce() = assertEquals(
        40L,
        total(e(110, "a", Resumed), e(120, "b", Resumed), e(130, "a", Paused), e(150, "b", Paused)),
    )

    @Test
    fun screenOffClosesAMissedPause() = assertEquals(10L, total(e(110, "a", Resumed), e(120, "", ScreenOff)))

    @Test
    fun stillOpenCountsUntilNow() = assertEquals(30L, total(e(170, "a", Resumed)))

    @Test
    fun pauseWithoutResumeIsIgnored() = assertEquals(0L, total(e(150, "a", Paused)))
}
