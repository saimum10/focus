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

    private val shell = ShizukuShell(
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
        output = "uninstall=1\ncontrol=1\nlisting-failed"
        assertFalse(shell.setUninstallBlocked(false))
        assertNull(shell.uninstallBlockListed())
        assertThrows(ShellException::class.java) { shell.listedRestrictions() }
    }

    @Test fun partialRestrictionIsNotProtection() {
        output = "uninstall=0\ncontrol=1\nuninstall-listed\ncontrol-absent"
        assertFalse(shell.setUninstallBlocked(true))
    }

    @Test fun unreadableTimerStatusIsUnknown() {
        output = "garbage"
        assertNull(shell.unblockTimerRunning())
    }

    @Test fun timerGetsOnlyKnownRestrictionKeys() {
        output = "started"
        shell.startUnblockTimer(setOf(app), 60, setOf("no_control_apps", "evil"))
        assertEquals(listOf("sh", "60", "no_control_apps", app), commands.single().drop(3))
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
