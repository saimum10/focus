package com.focus.app.device

import com.focus.app.domain.ShizukuFailure
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal class ShellException(val failure: ShizukuFailure, message: String, cause: Throwable? = null) :
    IOException(message, cause)

/** How a command reaches the shell. Throws [ShellException]. */
internal fun interface ShellTransport {
    fun run(command: List<String>, timeoutSeconds: Long): String
}

/** The calls fOCUS makes on a connected user service. They may throw anything the binder throws. */
internal interface RemoteShell {
    fun run(id: Long, command: List<String>, timeoutMillis: Long, maxChars: Int): ShellResult
    fun cancel(id: Long)
}

/** Binding and unbinding the user service. Both return at once; the callbacks come later. */
internal interface ServiceLink {
    fun bind(onConnected: (RemoteShell) -> Unit, onLost: () -> Unit)
    fun unbind()
}

/** Keeps one connection to the user service, bound on first use and again after it died. No polling. */
internal class ServiceConnector(private val link: ServiceLink, private val bindTimeoutMillis: Long) {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var service: RemoteShell? = null
    private var binding = false
    private var generation = 0

    /** Blocks until connected: never call on the main thread, where the callbacks are delivered. */
    fun get(): RemoteShell = lock.withLock {
        service?.let { return it }
        if (!binding) {
            binding = true
            val mine = ++generation
            try {
                link.bind({ connected(mine, it) }, { lost(mine) })
            } catch (e: RuntimeException) {
                binding = false
                throw ShellException(ShizukuFailure.ServiceUnavailable, "cannot bind the Shizuku service", e)
            }
        }
        val waitingFor = generation
        var left = TimeUnit.MILLISECONDS.toNanos(bindTimeoutMillis)
        while (service == null && binding && waitingFor == generation && left > 0) {
            left = try {
                changed.awaitNanos(left)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw ShellException(ShizukuFailure.ServiceUnavailable, "interrupted while binding", e)
            }
        }
        service ?: run {
            reset()
            throw ShellException(ShizukuFailure.ServiceUnavailable, "the Shizuku service did not connect")
        }
    }

    private fun connected(from: Int, remote: RemoteShell) = lock.withLock {
        if (from != generation) return@withLock
        service = remote
        binding = false
        changed.signalAll()
    }

    private fun lost(from: Int) = lock.withLock {
        if (from != generation) return@withLock
        service = null
        binding = false
        changed.signalAll()
    }

    /** Drops the connection (dead binder, hung command). The next [get] binds again. */
    fun reset() = lock.withLock {
        val used = service != null || binding
        service = null
        binding = false
        generation++
        changed.signalAll()
        if (used) {
            try {
                link.unbind()
            } catch (_: RuntimeException) {
                // Shizuku is gone already: there is nothing left to unbind.
            }
        }
    }
}

/**
 * Runs commands through the user service. The service enforces the time limit itself; this side
 * adds [graceMillis] on top, so a hung or dead service cannot hang fOCUS.
 */
internal class UserServiceShell(
    private val connector: ServiceConnector,
    private val graceMillis: Long = 5_000L,
    private val maxChars: Int = MAX_OUTPUT_CHARS,
) : ShellTransport {
    private val ids = AtomicLong()
    private val executor = Executors.newCachedThreadPool { r -> Thread(r, "shizuku-shell").apply { isDaemon = true } }

    override fun run(command: List<String>, timeoutSeconds: Long): String {
        val remote = connector.get()
        val id = ids.incrementAndGet()
        val timeoutMillis = timeoutSeconds * 1_000L
        val call = executor.submit(Callable { remote.run(id, command, timeoutMillis, maxChars) })
        val result = try {
            call.get(timeoutMillis + graceMillis, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            abandon(remote, id)
            connector.reset()
            throw ShellException(ShizukuFailure.TimedOut, "no answer after ${timeoutSeconds}s", e)
        } catch (e: InterruptedException) {
            abandon(remote, id)
            Thread.currentThread().interrupt()
            throw ShellException(ShizukuFailure.CommandFailed, "command cancelled", e)
        } catch (e: ExecutionException) {
            connector.reset()
            throw ShellException(ShizukuFailure.ServiceDied, "the Shizuku service stopped: ${e.cause?.message}", e)
        }
        return when {
            result.timedOut -> throw ShellException(ShizukuFailure.TimedOut, "command timed out after ${timeoutSeconds}s")
            result.truncated -> throw ShellException(ShizukuFailure.CommandFailed, "command output too large")
            result.cancelled -> throw ShellException(ShizukuFailure.CommandFailed, "command cancelled")
            else -> result.output
        }
    }

    /** Sent from another thread: the service may be the thing that is stuck. */
    private fun abandon(remote: RemoteShell, id: Long) {
        executor.execute {
            try {
                remote.cancel(id)
            } catch (_: Exception) {
                // The service is gone; its command went with it.
            }
        }
    }

    companion object {
        /** A binder reply holds about 1 MB, and a character takes two bytes. */
        const val MAX_OUTPUT_CHARS = 200_000
    }
}
