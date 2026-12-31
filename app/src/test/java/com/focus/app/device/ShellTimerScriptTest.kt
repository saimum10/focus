package com.focus.app.device

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Runs the real timer scripts in a Linux shell with a fake `pm` that only records its calls.
 * This checks the script logic, not Android's shell or `pm`.
 */
class ShellTimerScriptTest {
    private val root: File = Files.createTempDirectory("shelltest").toFile()
    private val dir = File(root, "focus_timer")
    private val calls = File(root, "calls")

    init {
        File(root, "pm").apply {
            writeText("#!/bin/sh\necho \"\$*\" >> '${calls.path}'\n[ \"\$1\" = unsuspend ] && echo \"Package \$4 new suspended state: false\"\nexit 0\n")
            setExecutable(true)
        }
        File(root, "dumpsys").apply {
            writeText("#!/bin/sh\necho 'suspended=false'\n")
            setExecutable(true)
        }
    }

    private fun run(script: String, vararg args: String): String {
        assumeTrue(File("/proc/uptime").exists())
        val text = ShizukuShell.shellScript(script).replace(ShizukuShell.TIMER_DIR, dir.path)
        val builder = ProcessBuilder(listOf("sh", "-c", text, "sh") + args).redirectErrorStream(true)
        builder.environment()["PATH"] = root.path + ":" + System.getenv("PATH")
        val process = builder.start()
        val output = process.inputStream.bufferedReader().readText()
        process.waitFor()
        return output.trim()
    }

    private fun start(seconds: Int, keys: String, pkg: String) =
        run(ShizukuShell.TIMER_START_SCRIPT, seconds.toString(), keys, "10", pkg)

    private fun recorded() = if (calls.exists()) calls.readLines() else emptyList()

    @After fun cleanUp() {
        run(ShizukuShell.TIMER_CANCEL_SCRIPT)
        root.deleteRecursively()
    }

    @Test fun expiryUnsuspendsAndLiftsOnlyTheGivenRestrictions() {
        assertEquals("started", start(1, "no_control_apps", "com.a.one"))
        val deadline = System.currentTimeMillis() + 15_000
        while (File(dir, "pid").exists() && System.currentTimeMillis() < deadline) Thread.sleep(200)
        assertEquals(
            listOf("unsuspend --user 10 com.a.one", "set-user-restriction --user 10 no_control_apps 0"),
            recorded(),
        )
        assertEquals("stopped", run(ShizukuShell.TIMER_CHECK_SCRIPT))
    }

    @Test fun secondStartReplacesTheFirst() {
        start(600, "-", "com.a.one")
        val first = File(dir, "pid").readText().trim()
        start(600, "-", "com.a.two")
        Thread.sleep(300)
        assertTrue(!File("/proc/$first/cmdline").exists() || File("/proc/$first/cmdline").readText().isEmpty())
        assertEquals("com.a.two", File(dir, "pkgs").readText().trim())
        assertEquals("running", run(ShizukuShell.TIMER_CHECK_SCRIPT))
    }

    @Test fun cancelStopsItWithoutUnsuspending() {
        start(600, "-", "com.a.one")
        assertEquals("cancelled", run(ShizukuShell.TIMER_CANCEL_SCRIPT))
        assertEquals("stopped", run(ShizukuShell.TIMER_CHECK_SCRIPT))
        assertTrue(recorded().isEmpty())
    }
}
