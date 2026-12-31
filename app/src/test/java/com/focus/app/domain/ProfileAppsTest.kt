package com.focus.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProfileAppsTest {
    private val chat = ProfileApp("org.chat", "Chat", enabled = false, system = false, protected = false)
    private val clock = ProfileApp("com.android.clock", "Alarm", enabled = true, system = true, protected = true)

    @Test
    fun rowsSurviveTheTrip() {
        assertEquals(chat, ProfileApp.decode(chat.encode()))
        assertEquals(clock, ProfileApp.decode(clock.encode()))
        assertNull(ProfileApp.decode("nonsense"))
    }

    @Test
    fun searchAndFilter() {
        val all = listOf(chat, clock)
        assertEquals(listOf(clock, chat), all.matching("", AppFilter.All))
        assertEquals(listOf(chat), all.matching("ORG.", AppFilter.All))
        assertEquals(listOf(chat), all.matching("", AppFilter.Disabled))
        assertEquals(listOf(clock), all.matching("", AppFilter.System))
        assertEquals(listOf(chat), all.matching("", AppFilter.User))
    }
}
