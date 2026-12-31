package com.focus.app.device

import com.focus.app.domain.NewProfileType
import com.focus.app.domain.ProfileState
import com.focus.app.domain.ProfileType
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileShellTest {
    private val commands = mutableListOf<List<String>>()

    private fun shell(reply: String) = ProfileShell { command, _ -> commands += command; "$reply\nfocus-end\n" }

    @Test fun readsTheVerboseUserList() {
        val users = shell(
            """
            2 users:

            0: id=0, name=Owner, type=full.SYSTEM, flags=ADMIN|FULL|SYSTEM (running) (current)
            1: id=999, name=Multi, app, type=profile.CLONE, flags=PROFILE (parentId=0) (running)
            """.trimIndent(),
        ).list()
        assertEquals(listOf(0, 999), users.map { it.id })
        assertEquals(listOf(ProfileType.Owner, ProfileType.Clone), users.map { it.type })
        assertEquals("Multi, app", users[1].name)
    }

    @Test fun plainListDoesNotGuessTypes() {
        val users = ProfileShell.parsePlain("Users:\n\tUserInfo{0:Owner:c13} running\n\tUserInfo{10:Work:410}")
        assertEquals(listOf(ProfileType.Owner, ProfileType.Unknown), users.map { it.type })
    }

    @Test fun unreadableValuesStayUnknown() {
        val details = shell(
            "state 0 RUNNING_UNLOCKED\napps 0 210\nadded 0 40\nstate 10 User is not started: 10\napps 10 0",
        ).details(listOf(0, 10))
        assertEquals(ProfileState.Unlocked, details.getValue(0).state)
        assertEquals(210, details.getValue(0).apps)
        assertEquals(ProfileState.Stopped, details.getValue(10).state)
        assertNull(details.getValue(10).apps)
    }

    @Test fun theNameIsAnArgumentNotScriptText() {
        val name = "x\"; rm -rf /"
        assertEquals(12, shell("Success: created user id 12").create(NewProfileType.FullUser, name, 0))
        assertTrue(name !in commands.single()[2])
        assertEquals(name, commands.single()[4])
    }

    @Test fun refusalsAreFailures() {
        assertThrows(IOException::class.java) { shell("Error: couldn't create User.").create(NewProfileType.Managed, "a", 0) }
        assertThrows(IOException::class.java) { shell("Error: couldn't remove user id 10").remove(10) }
        assertThrows(IOException::class.java) { ProfileShell { _, _ -> "Success: removed user" }.remove(10) }
        assertThrows(IllegalArgumentException::class.java) { shell("").remove(0) }
    }

    @Test fun switchAndStartReadTheAnswer() {
        shell("").switchUser(10)
        assertEquals("10", commands.single()[4])
        assertThrows(IOException::class.java) { shell("Error: Failed to switch to user 10").switchUser(10) }
        assertEquals(10, shell("10").currentUser())
        assertNull(shell("unknown").currentUser())
        shell("Success: user started").startUser(999)
        assertThrows(IOException::class.java) { shell("Error: could not start user").startUser(999) }
    }
}
