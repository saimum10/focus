package com.focus.app.device

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** The structured outcome of one command. [exitCode] is null when the command did not end by itself. */
internal data class ShellResult(
    val exitCode: Int?,
    val output: String,
    val timedOut: Boolean = false,
    val truncated: Boolean = false,
    val cancelled: Boolean = false,
)

/**
 * Runs a command with a real time limit, bounded output and cancellation. Arguments are passed as
 * a list, never joined into a command line. Plain Java, so it is covered by JVM tests; on the
 * device it runs inside [ShellUserService].
 */
internal class ProcessRunner {
    private val running = ConcurrentHashMap<Long, Process>()
    private val cancelled: MutableSet<Long> = ConcurrentHashMap.newKeySet<Long>()

    fun run(id: Long, command: List<String>, timeoutMillis: Long, maxChars: Int): ShellResult {
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        running[id] = process
        val output = StringBuilder()
        var truncated = false
        // Output is drained to the end even past the limit, so a chatty command cannot block on a full pipe.
        val reader = Thread {
            try {
                process.inputStream.reader().use { input ->
                    val buffer = CharArray(4096)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        synchronized(output) {
                            val room = maxChars - output.length
                            if (room > 0) output.appendRange(buffer, 0, minOf(n, room))
                            if (n > room) truncated = true
                        }
                    }
                }
            } catch (_: IOException) {
                // The process was destroyed while it was being read.
            }
        }.apply {
            isDaemon = true
            start()
        }
        try {
            if (id in cancelled) process.destroyForcibly()
            val finished = process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                process.waitFor(1, TimeUnit.SECONDS)
            }
            reader.join(1_000)
            val wasCancelled = id in cancelled
            return synchronized(output) {
                ShellResult(
                    exitCode = if (finished && !wasCancelled) process.exitValue() else null,
                    output = output.toString(),
                    timedOut = !finished,
                    truncated = truncated,
                    cancelled = wasCancelled,
                )
            }
        } finally {
            running.remove(id)
            cancelled.remove(id)
            process.destroy()
        }
    }

    fun cancel(id: Long) {
        val process = running[id] ?: return
        cancelled.add(id)
        process.destroyForcibly()
    }
}
