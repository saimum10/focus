package com.focus.app.device

import com.focus.app.domain.ShizukuFailure
import com.focus.app.domain.ShizukuState
import com.focus.app.domain.shizukuStateOf
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UserServiceShellTest {
    private class FakeRemote(var reply: () -> ShellResult) : RemoteShell {
        val cancelled = CountDownLatch(1)
        override fun run(id: Long, command: List<String>, timeoutMillis: Long, maxChars: Int) = reply()
        override fun cancel(id: Long) = cancelled.countDown()
    }

    private class FakeLink(var remote: RemoteShell?) : ServiceLink {
        var binds = 0
        var unbinds = 0
        var lose: () -> Unit = {}
        override fun bind(onConnected: (RemoteShell) -> Unit, onLost: () -> Unit) {
            binds++
            lose = onLost
            remote?.let(onConnected)
        }
        override fun unbind() {
            unbinds++
        }
    }

    private val ok = ShellResult(exitCode = 0, output = "ok")

    private fun shell(link: ServiceLink, grace: Long = 200) = UserServiceShell(ServiceConnector(link, 200), grace)

    private fun failureOf(shell: UserServiceShell, timeoutSeconds: Long = 1) =
        assertThrows(ShellException::class.java) { shell.run(listOf("x"), timeoutSeconds) }.failure

    @Test fun bindsOnceAndReuses() {
        val link = FakeLink(FakeRemote { ok })
        val shell = shell(link)
        assertEquals("ok", shell.run(listOf("x"), 1))
        assertEquals("ok", shell.run(listOf("x"), 1))
        assertEquals(1, link.binds)
    }

    @Test fun serviceThatNeverConnectsFails() {
        val link = FakeLink(null)
        assertEquals(ShizukuFailure.ServiceUnavailable, failureOf(shell(link)))
        assertEquals(1, link.unbinds)
    }

    @Test fun bindsAgainAfterTheServiceWasLost() {
        val link = FakeLink(FakeRemote { ok })
        val shell = shell(link)
        shell.run(listOf("x"), 1)
        link.lose()
        shell.run(listOf("x"), 1)
        assertEquals(2, link.binds)
    }

    @Test fun deadBinderIsReportedAndDropped() {
        val link = FakeLink(FakeRemote { throw RuntimeException("DeadObjectException") })
        val shell = shell(link)
        assertEquals(ShizukuFailure.ServiceDied, failureOf(shell))
        assertEquals(1, link.unbinds)
    }

    @Test fun hungServiceTimesOutAndIsCancelled() {
        val release = CountDownLatch(1)
        val remote = FakeRemote { release.await(); ok }
        assertEquals(ShizukuFailure.TimedOut, failureOf(shell(FakeLink(remote)), timeoutSeconds = 0))
        assertTrue(remote.cancelled.await(2, TimeUnit.SECONDS))
        release.countDown()
    }

    @Test fun serviceSideTimeoutAndTruncationAreFailures() {
        val timedOut = FakeLink(FakeRemote { ShellResult(null, "", timedOut = true) })
        assertEquals(ShizukuFailure.TimedOut, failureOf(shell(timedOut)))
        val truncated = FakeLink(FakeRemote { ShellResult(0, "x", truncated = true) })
        assertEquals(ShizukuFailure.CommandFailed, failureOf(shell(truncated)))
    }

    @Test fun stateOrder() {
        fun state(alive: Boolean, installed: Boolean = true, old: Boolean = false, granted: Boolean = false, denied: Boolean = false) =
            shizukuStateOf(alive, { installed }, { old }, { granted }, { denied })
        assertEquals(ShizukuState.NotInstalled, state(alive = false, installed = false))
        assertEquals(ShizukuState.NotRunning, state(alive = false))
        assertEquals(ShizukuState.Unsupported, state(alive = true, old = true, granted = true))
        assertEquals(ShizukuState.PermissionDenied, state(alive = true, denied = true))
        assertEquals(ShizukuState.NeedsPermission, state(alive = true))
        assertEquals(ShizukuState.Granted, state(alive = true, granted = true))
    }
}
