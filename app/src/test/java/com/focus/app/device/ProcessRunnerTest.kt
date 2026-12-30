package com.focus.app.device

import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs real processes; needs `sh` (the CI runner is Linux). */
class ProcessRunnerTest {
    private val runner = ProcessRunner()

    private fun sh(script: String, vararg args: String) = listOf("sh", "-c", script, "sh") + args

    @Test fun reportsExitCodeAndOutput() {
        val result = runner.run(1, sh("echo hi; exit 3"), 5_000, 100)
        assertEquals(3, result.exitCode)
        assertEquals("hi", result.output.trim())
    }

    @Test fun argumentsAreNotInterpreted() {
        val result = runner.run(1, sh("echo \"\$1\"", "a; echo injected"), 5_000, 100)
        assertEquals("a; echo injected", result.output.trim())
    }

    @Test fun slowCommandTimesOut() {
        val result = runner.run(1, sh("exec sleep 10"), 200, 100)
        assertTrue(result.timedOut)
        assertNull(result.exitCode)
    }

    @Test fun outputIsBounded() {
        val result = runner.run(1, sh("i=0; while [ \$i -lt 500 ]; do echo xxxxxxxxxx; i=\$((i+1)); done"), 5_000, 50)
        assertTrue(result.truncated)
        assertEquals(50, result.output.length)
    }

    @Test fun runningCommandCanBeCancelled() {
        val canceller = thread { Thread.sleep(300); runner.cancel(7) }
        val result = runner.run(7, sh("exec sleep 10"), 8_000, 100)
        canceller.join()
        assertTrue(result.cancelled)
        assertNull(result.exitCode)
    }
}
