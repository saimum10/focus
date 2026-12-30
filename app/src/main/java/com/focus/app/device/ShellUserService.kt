package com.focus.app.device

import android.os.Bundle
import java.io.IOException
import kotlin.system.exitProcess

internal const val RESULT_EXIT = "exit"
internal const val RESULT_OUTPUT = "output"
internal const val RESULT_TIMED_OUT = "timedOut"
internal const val RESULT_TRUNCATED = "truncated"
internal const val RESULT_CANCELLED = "cancelled"

/**
 * The Shizuku user service: a separate process with shell rights that runs the commands fOCUS
 * sends. Shizuku hands its binder only to fOCUS. It is created by class name, so it is kept in
 * proguard-rules.pro and needs a constructor without arguments.
 */
class ShellUserService : IShellService.Stub() {
    private val runner = ProcessRunner()

    override fun run(id: Long, command: Array<String>, timeoutMillis: Long, maxChars: Int): Bundle {
        val result = try {
            runner.run(id, command.toList(), timeoutMillis, maxChars)
        } catch (e: IOException) {
            ShellResult(exitCode = null, output = e.message.orEmpty())
        } catch (_: InterruptedException) {
            ShellResult(exitCode = null, output = "", cancelled = true)
        }
        return Bundle().apply {
            result.exitCode?.let { putInt(RESULT_EXIT, it) }
            putString(RESULT_OUTPUT, result.output)
            putBoolean(RESULT_TIMED_OUT, result.timedOut)
            putBoolean(RESULT_TRUNCATED, result.truncated)
            putBoolean(RESULT_CANCELLED, result.cancelled)
        }
    }

    override fun cancel(id: Long) = runner.cancel(id)

    override fun destroy() {
        // Only this process ends. A shell timer runs in its own session (setsid) and is not stopped here.
        exitProcess(0)
    }
}
