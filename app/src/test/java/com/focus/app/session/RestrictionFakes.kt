package com.focus.app.session

import com.focus.app.domain.DeploymentLevel
import com.focus.app.domain.DeviceCapabilities
import com.focus.app.domain.DeviceControl
import com.focus.app.domain.DiscoveredApp
import com.focus.app.domain.InstalledAppsSource
import com.focus.app.domain.InterruptionRestore
import com.focus.app.domain.InterruptionSnapshot
import com.focus.app.domain.RestrictionJournal
import com.focus.app.domain.RestrictionJournalEntry
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow

/** The filter value the fake uses for "priority only". */
const val PRIORITY = 2

class SimulatedCrash(step: String) : Error(step)

/** In-memory fakes for the restriction tests. They keep the "device" state so tests can inspect what really happened. */

class FakeApps(var apps: List<DiscoveredApp>) : InstalledAppsSource {
    var fail = false
    var essential: Set<String> = emptySet()
    var failEssential = false

    override suspend fun loadApps(): List<DiscoveredApp> {
        if (fail) throw IllegalStateException("apps")
        return apps
    }

    override suspend fun essentialPackages(): Set<String> {
        if (failEssential) throw IllegalStateException("essential")
        return essential
    }

    override fun changes(): Flow<Unit> = emptyFlow()
}

class FakeJournal(var stored: RestrictionJournalEntry? = null) : RestrictionJournal {
    var failLoad = false
    var failSave = false

    override suspend fun load(): RestrictionJournalEntry? {
        if (failLoad) throw IOException("load")
        return stored
    }

    override suspend fun save(entry: RestrictionJournalEntry) {
        if (failSave) throw IOException("save")
        stored = entry
    }

    override suspend fun clear() {
        if (failSave) throw IOException("clear")
        stored = null
    }
}

class FakeDevice(var caps: DeviceCapabilities) : DeviceControl {
    /** What the "system" really has suspended. */
    val suspended = mutableSetOf<String>()
    var refuse: Set<String> = emptySet()
    var refuseUnsuspend: Set<String> = emptySet()
    var throwOnSuspend = false
    var ignoreUnsuspend: Set<String> = emptySet()
    var lockTaskAllowlist: Set<String>? = null
    var lockTaskRefuses = false

    var interruption = InterruptionSnapshot(filter = 1, categories = 0, callSenders = 0, messageSenders = 0, visualEffects = 0, conversationSenders = 0)
    var silenced = false
    var dndGranted = true
    var userChangedDnd = false
    var silenceCalls = 0
    /** Bits the "system" adds on its own to the requested policy. */
    var normalisedBits = 0
    var ownershipCleared = false
    var uninstallBlocked = false
    /** Order of the calls that matter: "stop:<packages>", "suspend", "unsuspend". */
    val log = mutableListOf<String>()
    var refuseUninstallBlock = false
    var refuseUninstallUnblock = false

    /** Shizuku stopped and no Device Owner: nothing can be changed or read, exactly like `AndroidDeviceControl`. */
    var unreachable = false
    val changeEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 8)

    /** Simulates the process dying just before this step: an Error, so nothing in the engine catches it. */
    var crashAt: String? = null

    /** Accepted by the call, but the system never reports them as suspended. */
    var ignoreSuspend: Set<String> = emptySet()

    private fun crashPoint(step: String) {
        if (crashAt == step) throw SimulatedCrash(step)
    }

    override fun current(): DeviceCapabilities = caps

    override fun forceStop(packages: Set<String>) {
        crashPoint("forceStop")
        log += "stop:" + packages.sorted().joinToString(",")
    }

    override fun setSuspended(packages: Set<String>, suspended: Boolean): Set<String> {
        log += if (suspended) "suspend" else "unsuspend"
        crashPoint(if (suspended) "suspend" else "unsuspend")
        if (unreachable) throw IllegalStateException("Shizuku is not running or not allowed")
        if (throwOnSuspend) throw SecurityException("not owner")
        val refused = packages.filterTo(HashSet()) { it in (if (suspended) refuse else refuseUnsuspend) }
        packages.filter { it !in refused && !(suspended && it in ignoreSuspend) && !(!suspended && it in ignoreUnsuspend) }.forEach { if (suspended) this.suspended += it else this.suspended -= it }
        return refused
    }

    override fun suspendedAmong(packages: Set<String>): Set<String> {
        crashPoint("verify")
        check(!unreachable) { "Suspension state cannot be read without Device Owner or Shizuku" }
        return packages.filterTo(HashSet()) { it in suspended && it !in unreadable }
    }

    /** Apps whose state cannot be read: neither confirmed suspended nor confirmed free. */
    var unreadable: Set<String> = emptySet()

    override fun notConfirmedReleased(packages: Set<String>): Set<String> {
        check(!unreachable) { "Suspension state cannot be read without Device Owner or Shizuku" }
        return packages.filterTo(HashSet()) { it in suspended || it in unreadable }
    }

    override fun setLockTaskAllowlist(packages: Set<String>?): Boolean {
        crashPoint(if (packages == null) "lockTaskClear" else "lockTaskSet")
        if (packages != null && lockTaskRefuses) return false
        lockTaskAllowlist = packages
        return true
    }

    var throwOnReadInterruption = false

    override fun currentInterruption(): InterruptionSnapshot? {
        if (throwOnReadInterruption) throw SecurityException("policy access")
        return if (dndGranted) interruption else null
    }

    override fun silenceExceptCalls(): Boolean {
        if (!dndGranted) return false
        silenceCalls++
        silenced = true
        interruption = plannedInterruption(interruption).let { it.copy(categories = it.categories or normalisedBits) }
        return true
    }

    override fun isSilenced(): Boolean = silenced && !userChangedDnd

    override fun plannedInterruption(original: InterruptionSnapshot): InterruptionSnapshot = original.copy(filter = PRIORITY)

    override var silencingIsOwnRule = false
    var ownSilenceReleases = 0
    var lastApplied: InterruptionSnapshot? = null

    override fun releaseOwnSilence(): Boolean {
        if (silencingIsOwnRule) {
            ownSilenceReleases++
            silenced = false
        }
        return true
    }

    override fun restoreInterruption(original: InterruptionSnapshot, applied: InterruptionSnapshot?): Boolean {
        crashPoint("dndRestore")
        if (!dndGranted) return false
        lastApplied = applied
        if (userChangedDnd) return true // the person's own change is left alone
        silenced = false
        if (silencingIsOwnRule) return true
        // The real merge rule, so the tests see what a device on Android 14 or older would end up with.
        val step = InterruptionRestore.plan(original, applied ?: plannedInterruption(original), interruption)
        interruption = step.policy ?: interruption
        step.filter?.let { interruption = interruption.copy(filter = it) }
        return true
    }

    override fun setUninstallBlocked(blocked: Boolean): Boolean {
        crashPoint(if (blocked) "block" else "unblock")
        if (unreachable) return false
        if (blocked && refuseUninstallBlock) return false
        if (!blocked && refuseUninstallUnblock) return false
        uninstallBlocked = blocked
        return true
    }

    override fun uninstallBlockHolds(): Boolean? = if (unreachable) null else uninstallBlocked

    /** The shell timer: null = none running. Only a Shizuku-level device can have one. */
    var timerPackages: Set<String>? = null
    var timerSeconds: Long? = null
    var timerStarts = 0
    var timerCancels = 0
    var refuseTimer = false

    override fun startUnblockTimer(packages: Set<String>, remainingSeconds: Long): Boolean {
        if (refuseTimer || caps.level != DeploymentLevel.Shizuku) return false
        timerStarts++
        timerPackages = packages
        timerSeconds = remainingSeconds
        return true
    }

    override fun cancelUnblockTimer(): Boolean {
        timerCancels++
        timerPackages = null
        timerSeconds = null
        return true
    }

    var timerStatusUnknown = false

    override fun unblockTimerRunning(): Boolean? = if (timerStatusUnknown) null else timerPackages != null

    override fun relinquishOwnership(): Boolean {
        if (caps.level != DeploymentLevel.DeviceOwner) return false
        ownershipCleared = true
        caps = caps.copy(level = DeploymentLevel.Regular, canSuspendApps = false, canUseLockTask = false)
        return true
    }

    override fun changes(): Flow<Unit> = changeEvents
}
