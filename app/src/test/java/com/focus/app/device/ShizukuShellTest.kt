package com.focus.app.device

import com.focus.app.domain.ShizukuFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuShellTest {
    private val app = "com.example.app"
    private val states = HashMap<String, Boolean?>()
    private val commands = mutableListOf<List<String>>()
    private var output = ""
    private var marker = true

    private val shell = shellFor(0)

    private fun shellFor(userId: Int) = ShizukuShell(
        userId = userId,
        shell = { command, _ ->
            commands += command
            if (marker) "$output\n${ShizukuShell.END_MARKER}\n" else output
        },
        packageSuspended = { states[it] },
    )

    @Test fun realStateConfirmsWithoutAnyEnglishLine() {
        states[app] = true
        output = "some OEM wording"
        assertTrue(shell.setSuspended(setOf(app), true).isEmpty())
    }

    @Test fun successLineDoesNotOverrideTheRealState() {
        states[app] = false
        output = "Package $app new suspended state: true"
        assertEquals(setOf(app), shell.setSuspended(setOf(app), true))
    }

    @Test fun lineCountsOnlyWhileStateIsUnreadable() {
        output = "Package $app new suspended state: true"
        assertTrue(shell.setSuspended(setOf(app), true).isEmpty())
    }

    @Test fun unknownIsNeitherBlockedNorReleased() {
        output = "$app unknown"
        assertTrue(shell.suspendedAmong(setOf(app)).isEmpty())
        assertEquals(setOf(app), shell.notConfirmedReleased(setOf(app)))
    }

    @Test fun uninstalledPackageIsReleased() {
        output = "$app absent"
        assertTrue(shell.notConfirmedReleased(setOf(app)).isEmpty())
    }

    @Test fun missingEndMarkerIsAFailure() {
        marker = false
        output = "Permission denied"
        val error = assertThrows(ShellException::class.java) { shell.forceStop(setOf(app)) }
        assertEquals(ShizukuFailure.CommandFailed, error.failure)
        assertEquals(ShizukuFailure.CommandFailed, shell.lastFailure)
    }

    @Test fun badPackageNamesNeverReachTheShell() {
        val bad = "x.y; reboot"
        assertEquals(setOf(bad), shell.setSuspended(setOf(bad), true))
        assertTrue(commands.isEmpty())
    }

    @Test fun unreadableListingNeverCountsAsUnblocked() {
        output = "uninstall=1\ncontrol=1\nCan't find service: user"
        assertFalse(shell.setUninstallBlocked(false))
        assertNull(shell.uninstallBlockListed())
        assertThrows(ShellException::class.java) { shell.listedRestrictions() }
    }

    @Test fun partialRestrictionIsNotProtection() {
        output = "uninstall=0\ncontrol=1\n" + userList(0 to listOf("no_uninstall_apps"))
        assertFalse(shell.setUninstallBlocked(true))
    }

    /** The layout of AOSP's `UserManagerService.dump`. */
    private fun userList(vararg users: Pair<Int, List<String>>): String = buildString {
        appendLine("Users:")
        for ((id, keys) in users) {
            appendLine("  UserInfo{$id:name:c13} serialNo=$id isPrimary=${id == 0}")
            appendLine("    State: RUNNING_UNLOCKED")
            appendLine("    Restrictions:")
            keys.ifEmpty { listOf("none") }.forEach { appendLine("      $it") }
            appendLine("    Device policy restrictions:")
            appendLine("      none")
            appendLine("    Effective restrictions:")
            keys.ifEmpty { listOf("none") }.forEach { appendLine("      $it") }
        }
        appendLine()
        appendLine("  Guest restrictions:")
        appendLine("    no_uninstall_apps")
        appendLine("    no_control_apps")
    }

    @Test fun anotherUsersRestrictionsAreNotOurs() {
        output = userList(0 to ShizukuShell.PROTECTION_KEYS.toList(), 10 to emptyList())
        val second = shellFor(10)
        assertTrue(second.listedRestrictions().isEmpty())
        assertEquals(false, second.uninstallBlockListed())
        assertEquals(ShizukuShell.PROTECTION_KEYS, shell.listedRestrictions())
    }

    @Test fun ownRestrictionsAreRead() {
        output = userList(0 to emptyList(), 10 to listOf("no_control_apps"))
        assertEquals(setOf("no_control_apps"), shellFor(10).listedRestrictions())
        assertTrue(shell.listedRestrictions().isEmpty())
    }

    @Test fun devicePolicyRestrictionsAreNotOurs() {
        output = "Users:\n  UserInfo{0:a:13} serialNo=0\n    Restrictions:\n      none\n" +
            "    Device policy global restrictions:\n      no_control_apps\n"
        assertTrue(shell.listedRestrictions().isEmpty())
    }

    @Test fun aMissingUserIsUnreadable() {
        output = userList(0 to emptyList())
        assertNull(shellFor(10).uninstallBlockListed())
        assertThrows(ShellException::class.java) { shellFor(10).listedRestrictions() }
    }

    @Test fun unreadableTimerStatusIsUnknown() {
        output = "garbage"
        assertNull(shell.unblockTimerRunning())
    }

    @Test fun timerGetsOnlyKnownRestrictionKeys() {
        output = "started"
        shell.startUnblockTimer(setOf(app), 60, setOf("no_control_apps", "evil"))
        assertEquals(listOf("sh", "60", "no_control_apps", "0", app), commands.single().drop(3))
    }

    @Test fun commandsActOnTheOwnUser() {
        states[app] = true
        val second = shellFor(10)
        second.setSuspended(setOf(app), true)
        second.forceStop(setOf(app))
        val scripts = commands.map { it[2] }
        assertTrue(scripts.all { "--user 10 " in it })
        assertFalse(scripts.any { "--user 0 " in it })
    }

    @Test fun processIdsIncludeChildProcesses() {
        output = "  PID NAME\n  10 $app\n  11 $app:remote\n  12 ${app}x"
        assertEquals(mapOf(app to setOf(10, 11)), shell.processIds(setOf(app)))
    }

    @Test fun aFailedProcessListIsNotReadAsNoProcess() {
        output = "ps: not allowed"
        assertThrows(ShellException::class.java) { shell.processIds(setOf(app)) }
    }
}
