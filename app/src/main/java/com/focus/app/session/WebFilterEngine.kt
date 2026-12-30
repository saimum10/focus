package com.focus.app.session

import com.focus.app.domain.*
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val RETRY_MILLIS = 5 * 60_000L

/**
 * Website blocking. Keeps its own write-ahead record ([WebState], owned browsers) and undoes only what that
 * record says fOCUS did. A setting the person changed meanwhile is not overwritten unless Strict is on.
 */
class WebFilterEngine(
    private val apps: InstalledAppsSource,
    private val platform: WebPlatform,
    private val guard: DeviceGuard,
    private val verifyPin: suspend (String) -> RecoveryResult,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : WebFilter {
    private val mutex = Mutex()

    override suspend fun reconcile(): WebStatus = locked { sync() }

    override suspend fun apply(config: WebConfig, lockMinutes: Int): WebResult = locked {
        if (!platform.supported()) return@locked WebResult.Unsupported
        if (config.host == null) return@locked WebResult.InvalidHost
        val now = platform.now()
        val state = platform.load()
        val left = state.lock.remaining(now)
        if (left > 0 && !config.atLeastAsStrictAs(state.config)) return@locked WebResult.Locked
        val wanted = lockMinutes.coerceIn(0, MAX_WEB_LOCK_MINUTES) * 60_000L
        val changed = state.ownHost != null && platform.dns() != DnsSetting(DnsMode.Hostname, state.ownHost)
        val next = state.copy(
            previousDns = if (changed && left == 0L) null else state.previousDns,
            ownHost = if (changed && left == 0L) null else state.ownHost,
            enabled = true,
            config = config.copy(sites = config.sites.take(MAX_BLOCKED_SITES).toSet()),
            lock = if (wanted > left) Deadline.after(now, wanted) else state.lock,
            // A new lock also ends a pause.
            pause = if (wanted > 0) Deadline() else state.pause,
        )
        if (!platform.save(next)) return@locked WebResult.StorageError
        sync()
        WebResult.Done
    }

    override suspend fun disable(): WebResult = locked {
        val state = platform.load()
        if (state.lock.remaining(platform.now()) > 0) return@locked WebResult.Locked
        if (!platform.save(state.copy(enabled = false, pause = Deadline()))) return@locked WebResult.StorageError
        sync()
        WebResult.Done
    }

    /** For giving up Device Owner: true only when nothing of this feature is left on the device. */
    suspend fun releaseAll(): Boolean {
        if (disable() != WebResult.Done) return false
        return locked {
            val state = platform.load()
            state.previousDns == null && state.restrictions.isEmpty() && !state.chrome && platform.ownedBrowsers().isEmpty()
        }
    }

    override suspend fun pause(pin: String?): WebResult {
        val needsPin = locked { platform.load().lock.remaining(platform.now()) > 0 }
        if (needsPin) {
            if (pin == null) return WebResult.NeedsPin
            checkPin(pin)?.let { return it }
        }
        return locked {
            val state = platform.load()
            if (!state.enabled) return@locked WebResult.Done
            val millis = WEB_PAUSE_MINUTES * 60_000L
            if (!platform.save(state.copy(pause = Deadline.after(platform.now(), millis)))) {
                return@locked WebResult.StorageError
            }
            sync()
            WebResult.Done
        }
    }

    override suspend fun endLock(pin: String): WebResult {
        checkPin(pin)?.let { return it }
        return locked {
            if (platform.save(platform.load().copy(lock = Deadline()))) {
                sync()
                WebResult.Done
            } else {
                WebResult.StorageError
            }
        }
    }

    /** Outside [mutex]: hashing is slow and recovery has its own lock. Null when accepted. */
    private suspend fun checkPin(pin: String): WebResult? = when (verifyPin(pin)) {
        RecoveryResult.Done -> null
        RecoveryResult.SessionRunning -> WebResult.SessionRunning
        RecoveryResult.NotConfigured -> WebResult.PinNotSetUp
        RecoveryResult.StorageError -> WebResult.StorageError
        else -> WebResult.PinRejected
    }

    private suspend fun <T> locked(block: suspend () -> T): T = mutex.withLock { withContext(io) { block() } }

    private suspend fun sync(): WebStatus {
        val now = platform.now()
        var state = platform.load()
        val supported = platform.supported()
        val problems = HashSet<WebProblem>()
        val lockLeft = state.lock.remaining(now)
        val pauseLeft = state.pause.remaining(now)
        if (!supported) return status(state, false, lockLeft, pauseLeft, problems)

        fun record(next: WebState): Boolean = platform.save(next).also { if (it) state = next }

        // --- User restrictions: recorded before they are set. ---
        val want = buildSet {
            if (state.enabled) {
                if ((state.config.lockDns || lockLeft > 0) && pauseLeft == 0L) add(WebRestriction.PrivateDns)
                if (state.config.lockVpn) add(WebRestriction.Vpn)
                if (lockLeft > 0) add(WebRestriction.DateTime)
            }
        }
        for (restriction in WebRestriction.entries) {
            if (restriction in want) {
                if (record(state.copy(restrictions = state.restrictions + restriction)) &&
                    !platform.setRestriction(restriction, true)
                ) {
                    problems += WebProblem.Restriction
                }
            } else if (restriction in state.restrictions) {
                if (platform.setRestriction(restriction, false)) {
                    record(state.copy(restrictions = state.restrictions - restriction))
                } else {
                    problems += WebProblem.Restriction
                }
            }
        }

        // --- Private DNS ---
        val host = state.config.host
        if (state.enabled && pauseLeft == 0L && host != null) {
            val current = platform.dns()
            val ownInForce = state.ownHost != null && current == DnsSetting(DnsMode.Hostname, state.ownHost)
            val changedOutside = state.ownHost != null && !ownInForce
            if (changedOutside && lockLeft == 0L && state.ownHost == host) {
                problems += WebProblem.DnsChangedOutside
            } else if (current != DnsSetting(DnsMode.Hostname, host) || state.ownHost != host) {
                if (record(state.copy(previousDns = state.previousDns ?: current))) {
                    when (platform.setDnsHost(host)) {
                        DnsResult.Ok -> record(state.copy(ownHost = host))
                        DnsResult.HostNotServing -> problems += WebProblem.DnsHostNotServing
                        DnsResult.Failed -> problems += WebProblem.DnsFailed
                    }
                }
            }
        } else if (state.previousDns != null) {
            if (!restoreDns(state)) {
                problems += WebProblem.DnsFailed
            } else if (state.enabled) {
                // Paused: keep the original for the final turn-off, and let the next sync apply the filter again.
                record(state.copy(ownHost = null))
            } else {
                record(state.copy(previousDns = null, ownHost = null))
            }
        }

        // --- Chrome ---
        if (state.enabled) {
            if (record(state.copy(chrome = true))) {
                when (platform.applyChrome(state.config.sites)) {
                    ChromeResult.Applied -> Unit
                    ChromeResult.NotInstalled -> problems += WebProblem.ChromeMissing
                    ChromeResult.Unsupported -> problems += WebProblem.ChromeUnsupported
                    ChromeResult.Failed -> problems += WebProblem.ChromeFailed
                }
            }
        } else if (state.chrome) {
            when (platform.applyChrome(null)) {
                ChromeResult.Failed -> problems += WebProblem.ChromeFailed
                else -> record(state.copy(chrome = false))
            }
        }

        syncBrowsers(state.enabled && state.config.blockBrowsers)

        // One alarm for whatever is due first; 0 cancels it.
        val retry = if (WebProblem.DnsFailed in problems || WebProblem.DnsHostNotServing in problems) RETRY_MILLIS else 0L
        platform.wakeAfter(listOf(lockLeft, pauseLeft, retry).filter { it > 0 }.minOrNull() ?: 0L)
        return status(state, true, lockLeft, pauseLeft, problems)
    }

    /** False when it has to be tried again. Never overwrites a setting that is no longer fOCUS's own. */
    private fun restoreDns(state: WebState): Boolean {
        val previous = state.previousDns ?: return true
        val current = platform.dns()
        // config.host too: the process may have died after setting it and before recording it.
        if (current.mode != DnsMode.Hostname || current.host !in setOfNotNull(state.ownHost, state.config.host)) return true
        val result = if (previous.mode == DnsMode.Hostname && previous.host != null) {
            platform.setDnsHost(previous.host)
        } else {
            platform.setDnsAutomatic()
        }
        return result == DnsResult.Ok
    }

    private suspend fun syncBrowsers(block: Boolean) {
        if (!block && platform.ownedBrowsers().isEmpty()) return
        val protected = apps.loadApps().filter { it.isProtected }.map { it.packageName }.toSet() +
            apps.essentialPackages()
        val want = if (block) platform.browsers() - protected else emptySet()
        guard.withOwnedSuspensions { session ->
            if (session == null) return@withOwnedSuspensions
            val mine = platform.ownedBrowsers()
            // While a session holds anything, nothing is let go: it may be counting on these apps being blocked.
            val release = if (session.isEmpty()) mine - want else emptySet()
            if (release.isNotEmpty()) platform.setSuspended(release, false)
            val stuck = release.filter { platform.isSuspended(it) == true }
            // Never adopt what someone else already suspended.
            val add = want.filter { it !in session && platform.isSuspended(it) == false }.toSet()
            if (platform.saveOwnedBrowsers(mine - release + stuck + add) && add.isNotEmpty()) {
                platform.setSuspended(add, true)
            }
        }
    }

    private fun status(
        state: WebState,
        supported: Boolean,
        lockLeft: Long,
        pauseLeft: Long,
        problems: Set<WebProblem>,
    ) = WebStatus(
        supported = supported,
        enabled = state.enabled,
        config = state.config,
        lockMillis = lockLeft,
        pauseMillis = pauseLeft,
        dnsActive = supported && platform.dns().let { it.mode == DnsMode.Hostname && it.host == state.config.host },
        problems = problems,
        heldBrowsers = platform.ownedBrowsers().size,
        restorePending = !state.enabled &&
            (state.previousDns != null || state.chrome || state.restrictions.isNotEmpty()),
        previousWasOff = state.previousDns?.mode == DnsMode.Off,
    )
}
