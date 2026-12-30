package com.focus.app.session

import com.focus.app.domain.Capability
import com.focus.app.domain.CleanupCode
import com.focus.app.domain.CleanupInfo
import com.focus.app.domain.DeploymentLevel
import com.focus.app.domain.DebugLog
import com.focus.app.domain.DeviceControl
import com.focus.app.domain.DeviceGuard
import com.focus.app.domain.DeviceManagement
import com.focus.app.domain.EndReason
import com.focus.app.domain.EnforcementResult
import com.focus.app.domain.FocusMode
import com.focus.app.domain.InstalledAppsSource
import com.focus.app.domain.InterruptionSnapshot
import com.focus.app.domain.DeviceCapabilities
import com.focus.app.domain.DiscoveredApp
import com.focus.app.domain.RestrictionEnforcer
import com.focus.app.domain.RestrictionJournal
import com.focus.app.domain.RestrictionJournalEntry
import com.focus.app.domain.RestrictionPlanner
import com.focus.app.domain.RestrictionStatus
import com.focus.app.domain.RestrictionTargets
import com.focus.app.domain.SessionPlan
import com.focus.app.domain.ShizukuState
import com.focus.app.domain.TimeSource
import com.focus.app.domain.UnavailableReason
import com.focus.app.domain.ModeSupport
import com.focus.app.domain.ProtectionSetting
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The real [RestrictionEnforcer]. Pure Kotlin: every platform call goes through
 * [DeviceControl], so the logic here is covered by JVM tests with fakes.
 *
 * Rules it keeps:
 * - **Write-ahead journal.** Everything that may be changed is saved to [journal] first and
 *   removed from it only after the undo was confirmed. A crash can leave apps suspended, but
 *   never without a record that lets the next start undo it ([releaseIfNotApplied]).
 * - **Honesty.** [apply] returns Applied only if the system confirmed the restriction
 *   (`suspendedAmong`), never because a call merely returned. Partial results are reported in [status].
 * - **Idempotent.** Applying twice, or after a restart, converges on the same state.
 * - **Loss detection.** [losses] re-checks on system events and once a minute. An app that is no longer suspended
 *   (uninstalled and installed again, or freed from outside) is suspended again; it never ends the session.
 * - **Never overwrites the person's own changes** (Do Not Disturb) and never touches protected apps.
 * - **Session protection is on by default** ([blockUninstall] = true): while a session runs, fOCUS and the Shizuku
 *   app cannot be uninstalled, force-stopped or have their data cleared (see [DeviceControl.setUninstallBlocked]).
 *   It is re-asserted after every restart, retried by [check] if it could not be confirmed, recorded in the journal,
 *   and removed only when the system confirmed the removal.
 * - **Restart recovery.** [restore] re-establishes a running session after a restart. When the device cannot enforce
 *   yet (Shizuku not started) it answers [EnforcementResult.Deferred] instead of failing: the journal and the blocks
 *   the system holds stay as they are, and the recovery completes when Shizuku is available again.
 * - **Debug log.** The main steps, counts and timings go to [DebugLog] (shown on the guide screen).
 */
class RestrictionCoordinator(
    private val device: DeviceControl,
    private val journal: RestrictionJournal,
    private val apps: InstalledAppsSource,
    private val time: TimeSource,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val checkIntervalMillis: Long = 60_000L,
    blockUninstall: Boolean = true,
    private val protectionSetting: ProtectionSetting? = null,
    /** Releases what others (Kill) may have left suspended; false keeps Device Owner. */
    private val beforeRelinquish: suspend () -> Boolean = { true },
    private val otherOwned: () -> Set<String> = { emptySet() },
) : RestrictionEnforcer, DeviceManagement, DeviceGuard {

    private val mutex = Mutex()
    private val fixedProtection = blockUninstall
    private val blockUninstall: Boolean get() = protectionSetting?.enabled ?: fixedProtection

    override var sessionProtection: Boolean
        get() = blockUninstall
        set(value) {
            if (applied == null) protectionSetting?.enabled = value // never changed during a session
        }
    private val mutableStatus = MutableStateFlow(RestrictionStatus())

    /** What this process has applied. Null when nothing is applied (also right after a restart). */
    private var applied: Applied? = null

    /** Apps a release could not free while the journal was unreadable, so could not be recorded. */
    private var leftover: Set<String> = emptySet()
    private var journalWriteFailed = false

    private class Applied(
        val plan: SessionPlan,
        var suspended: Set<String>,
        var refused: Set<String>,
        val silenced: Boolean,
        val silenceIsCore: Boolean,
        val lockTask: Boolean,
        var uninstallBlocked: Boolean,
        /** The suspensions were made through Shizuku (not Device Owner), so losing Shizuku does not end the session. */
        val viaShizuku: Boolean,
        val limitNote: Capability,
        val appliedAtElapsed: Long,
        /** Part of [suspended] that the system does not confirm right now; tried again by every check. */
        var unconfirmed: Set<String> = emptySet(),
        /** Suspended before fOCUS touched them (the person or another admin): never released by fOCUS. */
        var foreign: Set<String> = emptySet(),
        /** False once Do Not Disturb no longer holds (access withdrawn or changed by the person). */
        var silenceHolds: Boolean = true,
        /** What the Lock Task allowlist was last set to; follows role changes during the session. */
        var lockTaskPackages: Set<String> = emptySet(),
        /** Protected apps that could not be freed yet. */
        var stuckProtected: Int = 0,
        /** Elapsed-clock time at which the shell timer must fire; null when none was asked for. */
        var timerEndElapsed: Long? = null,
        /** The apps the running shell timer will un-suspend; null when it is not confirmed running. */
        var timerPackages: Set<String>? = null,
        /** Whether session protection was on when the running timer was started. */
        var timerProtection: Boolean = false,
        /** The timer could not be checked. */
        var timerUnknown: Boolean = false,
    )

    override val status: StateFlow<RestrictionStatus> = mutableStatus

    override fun capabilities(): DeviceCapabilities = device.current()

    override fun requestShizukuPermission(): Boolean = device.requestShizukuPermission()

    /** Emits when something that matters on the device changed (ownership, Shizuku, Do Not Disturb, installed apps). */
    fun deviceChanges(): Flow<Unit> = device.changes()

    override suspend fun capability(mode: FocusMode): Capability = ModeSupport.capability(mode, device.current())

    // ---- shell timer --------------------------------------------------------------------

    /**
     * Arms the timer that un-suspends the apps from the system shell (Shizuku level only: a Device Owner
     * holds its suspensions itself). Best effort: if it cannot be started the session still runs and the
     * status says so. [check] restarts it if it died or the app list changed.
     */
    override suspend fun armShellTimer(remainingMillis: Long) {
        mutex.withLock {
            withContext(io) {
                val state = applied ?: return@withContext
                recordDeadline(time.now().wallMillis + remainingMillis)
                if (!state.viaShizuku) return@withContext
                state.timerEndElapsed = time.now().elapsedMillis + remainingMillis
                startTimerLocked(state)
                publish(state)
            }
        }
    }

    /** Best effort: only used if the session state itself later cannot be read. */
    private suspend fun recordDeadline(endWallMillis: Long) {
        try {
            val entry = journal.load() ?: return
            if (!entry.damaged) journal.save(entry.copy(sessionEndWallMillis = endWallMillis))
        } catch (e: IOException) {
            DebugLog.add("journal", "deadline not recorded")
        }
    }

    private fun startTimerLocked(state: Applied) {
        val end = state.timerEndElapsed ?: return
        val left = end - time.now().elapsedMillis
        val packages = state.suspended + state.refused - state.foreign
        if (left <= 0L || packages.isEmpty()) return
        val seconds = (left + 999L) / 1000L
        val ok = safelyOr(false) { timed("timerStart") { device.startUnblockTimer(packages, seconds) } }
        state.timerPackages = if (ok) packages else null
        state.timerProtection = state.uninstallBlocked
        state.timerUnknown = false
        DebugLog.add("timer", "shell timer " + (if (ok) "running" else "NOT started") + ": ${packages.size} apps, ${seconds}s")
    }

    // ---- apply --------------------------------------------------------------------------

    override suspend fun apply(plan: SessionPlan): EnforcementResult =
        mutex.withLock {
            withContext(io) {
                val result = applyLocked(plan)
                DebugLog.add("apply", "result: $result")
                result
            }
        }

    private suspend fun applyLocked(plan: SessionPlan, restoring: Boolean = false): EnforcementResult {
        val caps = device.current()
        val support = ModeSupport.capability(plan.mode, caps)
        DebugLog.add("apply", "mode=${plan.mode} level=${caps.level} canSuspend=${caps.canSuspendApps} support=$support")
        if (support is Capability.Unavailable) return EnforcementResult.Failed(support.reason.toEndReason())

        val discovered: List<DiscoveredApp> = try {
            apps.loadApps()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return EnforcementResult.Failed(EndReason.PolicyFailure)
        }
        val wanted = RestrictionPlanner.plan(plan.mode, plan.packages, discovered, caps)
        DebugLog.add(
            "apply",
            "plan: suspend=${wanted.suspend.size} lockTask=${wanted.lockTask.size} silence=${wanted.silence}; " +
                "apps seen=${discovered.size}, protected=${discovered.count { it.isProtected }}",
        )
        // A running "Selected apps" session outlives a restart even if all its apps are uninstalled or (one of
        // them) cannot be suspended right now: otherwise uninstall, restart, reinstall would end it.
        val resumingSelected = restoring && plan.mode == FocusMode.SelectedApps && caps.canSuspendApps
        if (wanted.isEmpty && !resumingSelected) return EnforcementResult.Failed(EndReason.PolicyFailure)

        val prior: RestrictionJournalEntry = try {
            journal.load() ?: RestrictionJournalEntry()
        } catch (e: IOException) {
            // Without a readable journal an undo cannot be guaranteed, so nothing is changed.
            return EnforcementResult.Failed(EndReason.InternalError)
        }
        if (prior.damaged) return EnforcementResult.Failed(EndReason.InternalError)

        // Provenance: what is already suspended and not in the journal is not ours to release later.
        // What the daily limit holds is fOCUS's own, not the person's.
        val candidates = wanted.suspend - prior.suspended - otherOwned()
        val foreign: Set<String> = if (candidates.isEmpty()) emptySet() else
            safelyOr<Set<String>?>(null) { device.suspendedAmong(candidates) }
                ?: if (restoring) emptySet() else return EnforcementResult.Failed(EndReason.PolicyFailure)
        val owned = wanted.suspend - foreign

        // Write ahead: the journal lists everything this app may be about to change.
        val snapshot: InterruptionSnapshot? = prior.interruption
            ?: if (wanted.silence) safelyOr<InterruptionSnapshot?>(null) { device.currentInterruption() } else null
        val target: InterruptionSnapshot? = snapshot?.let { original ->
            prior.interruptionApplied ?: safelyOr<InterruptionSnapshot?>(null) { device.plannedInterruption(original) }
        }
        // After a restart, a global Do Not Disturb state must not be written over a change the person made meanwhile.
        var alreadySilent = false
        var changedByPerson = false
        if (restoring && wanted.silence && prior.interruption != null && target != null && !device.silencingIsOwnRule) {
            val now = safelyOr<InterruptionSnapshot?>(null) { device.currentInterruption() }
            if (now != null) {
                alreadySilent = now.filter == target.filter
                changedByPerson = !alreadySilent && now != prior.interruption
            }
        }
        val entry = RestrictionJournalEntry(
            suspended = prior.suspended + owned,
            lockTaskSet = prior.lockTaskSet || wanted.lockTask.isNotEmpty(),
            interruption = snapshot,
            interruptionApplied = target,
            uninstallBlocked = prior.uninstallBlocked || (blockUninstall && caps.canSuspendApps),
            // (kept until release confirms removal, even if the toggle is off now)
            backend = if (caps.canSuspendApps) caps.level else prior.backend,
            sessionEndWallMillis = if (restoring) prior.sessionEndWallMillis else null,
        )
        if (!saveJournal(entry)) return EnforcementResult.Failed(EndReason.InternalError)

        // Apps from an earlier apply that are not part of this plan any more are freed first.
        val stale = prior.suspended - wanted.suspend
        if (stale.isNotEmpty()) safely { device.setSuspended(stale, false) }

        // Running apps are stopped first, then suspended so they cannot start again. Protected apps (fOCUS,
        // home, phone, emergency, settings) are never in this set. A failed stop is not fatal: suspending stops the app too.
        if (wanted.suspend.isNotEmpty()) safely { timed("forceStop") { device.forceStop(wanted.suspend) } }

        val refused: Set<String> =
            if (owned.isEmpty()) emptySet() else safelyOr(owned) { timed("suspend") { device.setSuspended(owned, true) } }
        val confirmed: Set<String> =
            if (wanted.suspend.isEmpty()) emptySet() else safelyOr(emptySet<String>()) { timed("verify") { device.suspendedAmong(wanted.suspend - refused) } }
        val missing = wanted.suspend - confirmed
        val strict = plan.mode == FocusMode.SelectedApps && !restoring
        DebugLog.add(
            "apply",
            "suspend result: requested=${wanted.suspend.size} refused=${refused.size} confirmed=${confirmed.size} " +
                "missing=${missing.size}" + (if (missing.isNotEmpty()) " (first 5: ${missing.take(5).joinToString()})" else ""),
        )
        if (wanted.suspend.isNotEmpty() && (confirmed.isEmpty() || (strict && missing.isNotEmpty()))) {
            DebugLog.add("apply", "failing: " + (if (confirmed.isEmpty()) "nothing was confirmed suspended" else "selected apps not all confirmed") + "; releasing")
            releaseLocked()
            return EnforcementResult.Failed(EndReason.PolicyFailure)
        }
        // A refusal by the system is reported as a partial result. An app the system accepted but does not show as
        // suspended is different: the call cannot be trusted, so a new session is not started on it.
        if (!restoring) {
            val unverified = wanted.suspend - refused - confirmed
            val installed = if (unverified.isEmpty()) emptySet() else installedPackages() ?: unverified
            if (unverified.any { it in installed }) {
                DebugLog.add("apply", "failing: read-back mismatch for ${unverified.size} apps; releasing")
                releaseLocked()
                return EnforcementResult.Failed(EndReason.PolicyFailure)
            }
        }

        var silenced = false
        if (wanted.silence) {
            silenced = when {
                alreadySilent -> true
                // Nothing recorded means nothing may be changed: it could never be undone.
                changedByPerson || target == null -> false
                else -> safelyOr(false) { device.silenceExceptCalls() }.also { if (it) recordApplied(target) }
            }
            if (!silenced && wanted.silenceIsCore) {
                releaseLocked()
                return EnforcementResult.Failed(if (changedByPerson) EndReason.EnforcementLost else EndReason.PermissionLost)
            }
        }
        // Lock Task also has to allow the essential apps that have no launcher icon (the home screen above all).
        // If they cannot be found out, Lock Task is left off rather than trapping the person inside fOCUS.
        val essential: Set<String>? =
            if (wanted.lockTask.isEmpty()) null else safelyOr<Set<String>?>(null) { apps.essentialPackages() }
        val allowlist: Set<String> = if (essential == null) emptySet() else wanted.lockTask + essential
        val lockTask = essential != null && safelyOr(false) { device.setLockTaskAllowlist(allowlist) }
        // Best effort: if the system refuses, the session still runs and the screen says fOCUS can be uninstalled.
        val protect = blockUninstall || (restoring && prior.uninstallBlocked)
        val uninstallBlocked = protect && caps.canSuspendApps && safelyOr(false) { device.setUninstallBlocked(true) }

        val record = Applied(
            plan = plan,
            foreign = foreign,
            suspended = if (resumingSelected) wanted.suspend else confirmed,
            refused = if (resumingSelected) emptySet() else missing,
            unconfirmed = if (resumingSelected) missing else emptySet(),
            silenced = silenced,
            silenceIsCore = wanted.silenceIsCore,
            lockTask = lockTask,
            lockTaskPackages = if (lockTask) allowlist else emptySet(),
            uninstallBlocked = uninstallBlocked,
            viaShizuku = caps.level == DeploymentLevel.Shizuku,
            limitNote = support,
            appliedAtElapsed = time.now().elapsedMillis,
        )
        applied = record
        publish(record)
        return EnforcementResult.Applied
    }

    /**
     * Records what the system really holds after silencing (it may normalise the requested policy). The
     * requested state is already on record, so a failure here only makes a later restore less exact.
     */
    private suspend fun recordApplied(target: InterruptionSnapshot) {
        if (device.silencingIsOwnRule) return
        // The filter is applied asynchronously, so the requested one is recorded, not a possibly stale read.
        val actual = safelyOr<InterruptionSnapshot?>(null) { device.currentInterruption() }?.copy(filter = target.filter)
        if (actual == null || actual == target) return
        try {
            val entry = journal.load() ?: return
            if (!entry.damaged) journal.save(entry.copy(interruptionApplied = actual))
        } catch (e: IOException) {
            DebugLog.add("journal", "applied Do Not Disturb state not recorded")
        }
    }

    // ---- restore after a restart --------------------------------------------------------

    /**
     * Re-establishes a session that was running before a restart or process death. If the device can enforce
     * (Device Owner, or Shizuku running and allowed) this is the normal idempotent [apply]. If it cannot, and the
     * journal says restrictions are (or may be) in force, the answer is [EnforcementResult.Deferred]: nothing is
     * changed and nothing is cleared, because the system still holds the blocks and only fOCUS's ability to check
     * and end them is missing. An unreadable journal is treated the same way, since nothing can be ruled out.
     */
    override suspend fun restore(plan: SessionPlan): EnforcementResult =
        mutex.withLock {
            withContext(io) {
                val caps = device.current()
                val entry: RestrictionJournalEntry? = try {
                    journal.load()
                } catch (e: IOException) {
                    RestrictionJournalEntry(damaged = true)
                }
                // Nothing can be ruled out and nothing may be overwritten: keep the session and wait.
                if (entry?.damaged == true) return@withContext deferRestore(caps, shizukuStopped = false)
                // What Device Owner set up is never silently continued through another backend.
                if (entry?.backend == DeploymentLevel.DeviceOwner && caps.level != DeploymentLevel.DeviceOwner) {
                    DebugLog.add("restore", "Device Owner lost; not falling back to ${caps.level}")
                    return@withContext EnforcementResult.Failed(EndReason.PolicyFailure)
                }
                if (!caps.canSuspendApps) {
                    val held = entry != null && (entry.suspended.isNotEmpty() || entry.uninstallBlocked || entry.lockTaskSet)
                    if (held) return@withContext deferRestore(caps, shizukuStopped = true)
                }
                val result = applyLocked(plan, restoring = true)
                DebugLog.add("restore", "result: $result")
                result
            }
        }

    private fun deferRestore(caps: DeviceCapabilities, shizukuStopped: Boolean): EnforcementResult {
        DebugLog.add("restore", "deferred: level=${caps.level} shizuku=${caps.shizuku}; journal kept")
        mutableStatus.value = RestrictionStatus(
            active = true,
            shizukuStopped = shizukuStopped,
            shizukuProblem = if (shizukuStopped) caps.shizuku else null,
            recoveryPending = true,
        )
        return EnforcementResult.Deferred
    }

    /** True while the journal still holds something to undo and this process is not running a session. */
    override suspend fun hasPendingRelease(): Boolean = mutex.withLock {
        if (applied != null) return@withLock false
        try {
            journal.load()?.isEmpty == false
        } catch (e: IOException) {
            true
        }
    }

    // ---- release ------------------------------------------------------------------------

    override suspend fun release() {
        mutex.withLock { withContext(io) { releaseLocked() } }
    }

    /**
     * Start-up safety net: if this process has applied nothing, undo whatever the journal
     * says an earlier process left behind (crash, restart, a failed earlier release).
     */
    suspend fun releaseIfNotApplied() {
        mutex.withLock {
            if (applied == null) {
                withContext(io) { releaseLocked() }
            }
        }
    }

    /**
     * True when everything was confirmed undone and the journal was cleared. Progress is saved after every step,
     * so a crash in the middle resumes where it stopped. An unreadable journal is never cleared or overwritten.
     */
    private suspend fun releaseLocked(): Boolean {
        var unreadable = false
        val entry: RestrictionJournalEntry? = try {
            journal.load()
        } catch (e: IOException) {
            unreadable = true // Undo what this process knows about; the rest cannot be found.
            null
        }
        if (entry?.damaged == true) unreadable = true
        val inMemory = applied
        var clean = !unreadable
        journalWriteFailed = false

        // What would be left to do if the process stopped right now.
        var remaining: RestrictionJournalEntry? =
            if (unreadable) null else entry?.copy(lastReleaseAttemptMillis = time.now().wallMillis)
        suspend fun checkpoint(change: (RestrictionJournalEntry) -> RestrictionJournalEntry = { it }) {
            val next = change(remaining ?: return)
            remaining = next
            if (!saveJournal(next)) journalWriteFailed = true
        }
        checkpoint()

        val toFree = (entry?.suspended ?: emptySet()) + leftover +
            (inMemory?.suspended ?: emptySet()) + (inMemory?.refused ?: emptySet()) -
            (inMemory?.foreign ?: emptySet())
        // The shell timer would un-suspend by itself later; an early end must stop it. Not asked when nothing was ever suspended.
        if (toFree.isNotEmpty() || inMemory?.timerEndElapsed != null) {
            val stopped = safelyOr(false) { device.cancelUnblockTimer() }
            DebugLog.add("release", "shell timer cancelled=$stopped")
        }
        var stillSuspended: Set<String> = emptySet()
        if (toFree.isNotEmpty()) {
            safely { device.setSuspended(toFree, false) }
            // Read back everything, not only what the call refused.
            stillSuspended = safelyOr(toFree) { device.notConfirmedReleased(toFree) }
            if (stillSuspended.isNotEmpty()) clean = false
            checkpoint { it.copy(suspended = stillSuspended) }
        }

        // Always asked: it also tells the activity to leave Lock Task. Harmless when nothing was set.
        val lockCleared = safelyOr(false) { device.setLockTaskAllowlist(null) }
        val lockLeft = !lockCleared && (entry?.lockTaskSet == true || inMemory?.lockTask == true)
        if (lockLeft) clean = false
        checkpoint { it.copy(lockTaskSet = lockLeft) }

        // Only asked when this app may have blocked uninstalling; failing to confirm keeps the journal entry.
        val blockMaybeSet = entry?.uninstallBlocked == true || inMemory?.uninstallBlocked == true
        val blockCleared = !blockMaybeSet || safelyOr(false) { device.setUninstallBlocked(false) }
        if (!blockCleared) clean = false
        checkpoint { it.copy(uninstallBlocked = !blockCleared) }

        var remainingSnapshot: InterruptionSnapshot? = null
        val snapshot = entry?.interruption
        if (snapshot != null && !safelyOr(false) { device.restoreInterruption(snapshot, entry.interruptionApplied) }) {
            clean = false
            remainingSnapshot = snapshot
        }
        // Without a readable record only fOCUS's own rule can safely be switched off.
        if (unreadable) safely { device.releaseOwnSilence() }

        DebugLog.add(
            "release",
            "toFree=${toFree.size} stillSuspended=${stillSuspended.size} lockCleared=$lockCleared " +
                "uninstallBlockCleared=$blockCleared dndRestored=${remainingSnapshot == null} " +
                "journalReadable=${!unreadable} clean=$clean",
        )
        leftover = if (unreadable) stillSuspended else emptySet()
        if (!unreadable) {
            try {
                if (clean) {
                    journal.clear()
                } else {
                    journal.save(
                        RestrictionJournalEntry(
                            suspended = stillSuspended,
                            lockTaskSet = lockLeft,
                            interruption = remainingSnapshot,
                            interruptionApplied = remainingSnapshot?.let { entry?.interruptionApplied },
                            uninstallBlocked = !blockCleared,
                            backend = entry?.backend,
                            sessionEndWallMillis = entry?.sessionEndWallMillis,
                            lastReleaseAttemptMillis = remaining?.lastReleaseAttemptMillis ?: time.now().wallMillis,
                        ),
                    )
                }
            } catch (e: IOException) {
                journalWriteFailed = true
                clean = false
            }
        }
        applied = null
        mutableStatus.value = RestrictionStatus()
        return clean
    }

    // ---- recovery report and manual release ---------------------------------------------

    override suspend fun cleanupInfo(): CleanupInfo = mutex.withLock { withContext(io) { readCleanupLocked() } }

    private suspend fun readCleanupLocked(): CleanupInfo {
        val entry: RestrictionJournalEntry? = try {
            journal.load()
        } catch (e: IOException) {
            RestrictionJournalEntry(damaged = true)
        }
        val idle = applied == null
        if (entry?.damaged == true) {
            return CleanupInfo(
                pending = idle,
                journalUnreadable = true,
                blockedCount = leftover.size,
                codes = setOf(CleanupCode.JournalUnreadable),
            )
        }
        val pending = idle && entry != null && !entry.isEmpty
        val codes = buildSet {
            if (pending) {
                if (entry?.suspended?.isNotEmpty() == true) add(CleanupCode.AppsStillBlocked)
                if (entry?.lockTaskSet == true) add(CleanupCode.LockTaskNotCleared)
                if (entry?.uninstallBlocked == true) add(CleanupCode.UninstallBlockNotCleared)
                if (entry?.interruption != null) add(CleanupCode.DndNotRestored)
                if (entry?.backend == DeploymentLevel.DeviceOwner && device.current().level != DeploymentLevel.DeviceOwner) {
                    add(CleanupCode.DeviceOwnerLost)
                }
            }
            if (journalWriteFailed) add(CleanupCode.JournalWriteFailed)
        }
        return CleanupInfo(
            pending = pending,
            blockedCount = if (pending) entry?.suspended?.size ?: 0 else 0,
            backend = entry?.backend,
            lastAttemptWallMillis = entry?.lastReleaseAttemptMillis,
            sessionEndWallMillis = entry?.sessionEndWallMillis,
            codes = codes,
        )
    }

    /**
     * With a readable journal this is an ordinary [release]. With an unreadable one the list of changed apps is
     * lost, so every launchable app is un-suspended (this can also lift a suspension fOCUS did not make) and the
     * earlier Do Not Disturb state cannot be restored. Only run on the person's explicit request.
     */
    override suspend fun forceCleanup(): Boolean = mutex.withLock {
        withContext(io) {
            val readable = try {
                journal.load()?.damaged != true
            } catch (e: IOException) {
                false
            }
            if (readable) return@withContext releaseLocked()
            safely { device.releaseOwnSilence() }
            if (!device.current().canSuspendApps) return@withContext false
            val all: Set<String> = installedPackages() ?: return@withContext false
            safelyOr(false) { device.cancelUnblockTimer() }
            val refused = safelyOr(all) { device.setSuspended(all, false) }
            val still = if (refused.isEmpty()) emptySet() else safelyOr(refused) { device.notConfirmedReleased(refused) }
            val lockCleared = safelyOr(false) { device.setLockTaskAllowlist(null) }
            val unblocked = safelyOr(false) { device.setUninstallBlocked(false) }
            DebugLog.add("release", "manual: apps=${all.size} stillSuspended=${still.size} lock=$lockCleared block=$unblocked")
            if (still.isNotEmpty() || !lockCleared || !unblocked) return@withContext false
            try {
                journal.clear()
            } catch (e: IOException) {
                return@withContext false
            }
            leftover = emptySet()
            applied = null
            mutableStatus.value = RestrictionStatus()
            true
        }
    }

    // ---- losses -------------------------------------------------------------------------

    override val losses: Flow<EndReason> =
        merge(device.changes(), ticker()).mapNotNull { check() }

    private fun ticker(): Flow<Unit> = flow {
        while (true) {
            delay(checkIntervalMillis)
            emit(Unit)
        }
    }

    /** Re-checks the running restrictions. Returns why they stopped working, or null if all is well. */
    suspend fun check(): EndReason? = mutex.withLock {
        withContext(io) {
            val reason = checkLocked()
            if (reason != null) DebugLog.add("check", "restrictions lost: $reason")
            reason
        }
    }

    private suspend fun checkLocked(): EndReason? {
        val state = applied ?: return null
        val caps = device.current()

        // Lost Device Owner ends the session even if Shizuku could take over: no silent fallback.
        if (!state.viaShizuku && state.suspended.isNotEmpty() && caps.level != DeploymentLevel.DeviceOwner) {
            return EndReason.PolicyFailure
        }

        if (!caps.canSuspendApps && state.suspended.isNotEmpty()) {
            // Shizuku stopped or killed: the suspensions are made by the system and stay in force, so the session
            // keeps running. Nothing can be checked or topped up until Shizuku is back; the screen says so.
            if (state.viaShizuku) {
                publish(state, shizukuStopped = true, problem = caps.shizuku)
                return null
            }
        }
        // Every mode: in "Selected apps" this blocks a chosen app again when it is installed again.
        if (caps.canSuspendApps) topUp(state, caps)

        // Protection that was confirmed earlier is read back from the system: if it was lost (a restriction reset by the
        // system or by the person), it counts as not confirmed again and is asserted again below.
        if (blockUninstall && caps.canSuspendApps && state.uninstallBlocked) {
            if (safelyOr<Boolean?>(null) { device.uninstallBlockHolds() } == false) {
                state.uninstallBlocked = false
                DebugLog.add("check", "session protection was lost; asserting it again")
            }
        }

        // Protection that could not be confirmed at the start (or was removed meanwhile) is tried again. The shell
        // commands behind it are slow, so this only runs while it is not confirmed.
        if (blockUninstall && caps.canSuspendApps && !state.uninstallBlocked) {
            val confirmed = safelyOr(false) { device.setUninstallBlocked(true) }
            if (confirmed) {
                state.uninstallBlocked = true
                DebugLog.add("check", "session protection confirmed on retry")
            }
        }

        if (state.suspended.isNotEmpty()) {
            val still = safelyOr<Set<String>?>(null) { device.suspendedAmong(state.suspended) } ?: return null
            var missing = state.suspended - still
            if (missing.isNotEmpty()) {
                val installed = installedPackages() ?: return null
                state.suspended = state.suspended - (missing - installed) // uninstalled: nothing left to restrict
                missing = missing.intersect(installed)
                val adopted = missing.intersect(state.foreign)
                if (adopted.isNotEmpty() && journalAdd(adopted)) state.foreign = state.foreign - adopted
                missing = missing - state.foreign // never touch what could not be recorded
                if (missing.isNotEmpty()) missing = reassert(missing)
            }
            state.unconfirmed = missing
        } else {
            state.unconfirmed = emptySet()
        }

        if (state.silenced && state.silenceIsCore) {
            if (!caps.notificationControlGranted) return EndReason.PermissionLost
            val settled = time.now().elapsedMillis - state.appliedAtElapsed > SILENCE_GRACE_MILLIS
            if (settled && !safelyOr(true) { device.isSilenced() }) return EndReason.EnforcementLost
        }
        if (state.silenced && time.now().elapsedMillis - state.appliedAtElapsed > SILENCE_GRACE_MILLIS) {
            state.silenceHolds = caps.notificationControlGranted && safelyOr(true) { device.isSilenced() }
        }
        if (state.viaShizuku && caps.canSuspendApps && state.timerEndElapsed != null) {
            val alive: Boolean? =
                if (state.timerPackages == null) false else safelyOr<Boolean?>(null) { device.unblockTimerRunning() }
            state.timerUnknown = alive == null
            // An unknown timer is left alone unless what it has to undo changed.
            val outdated = state.timerPackages != null &&
                (state.timerPackages != state.suspended + state.refused - state.foreign || state.timerProtection != state.uninstallBlocked)
            if (alive == false || outdated) startTimerLocked(state)
        }
        publish(state)
        return null
    }

    /**
     * Suspends again apps that are installed but no longer suspended. Returns those the system still does not
     * hold. They are already in the journal.
     */
    private fun reassert(packages: Set<String>): Set<String> {
        safely { device.setSuspended(packages, true) }
        val held = safelyOr(emptySet<String>()) { device.suspendedAmong(packages) }
        DebugLog.add("check", "suspended again: ${held.size} of ${packages.size}")
        return packages - held
    }

    /** Apps installed (or installed again) during a session that belong to its plan are restricted too. */
    private suspend fun topUp(state: Applied, caps: DeviceCapabilities) {
        val discovered = try {
            apps.loadApps()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        val targets: RestrictionTargets = RestrictionPlanner.plan(state.plan.mode, state.plan.packages, discovered, caps)
        unprotect(state, discovered)
        refreshLockTask(state, targets)
        // A refused app that was uninstalled gets a new try if it is installed again.
        state.refused = state.refused.intersect(discovered.mapTo(HashSet()) { it.packageName })
        val fresh = targets.suspend - state.suspended - state.refused
        if (fresh.isEmpty()) return
        val already = safelyOr<Set<String>?>(null) { device.suspendedAmong(fresh) } ?: return
        val mine = fresh - already
        if (mine.isNotEmpty() && !journalAdd(mine)) return // write ahead
        val refused = if (mine.isEmpty()) emptySet() else safelyOr(mine) { device.setSuspended(mine, true) }
        state.foreign = state.foreign + already
        state.suspended = state.suspended + (fresh - refused)
        state.refused = state.refused + refused
    }

    /** A new default dialer or other essential app must also be openable while Lock Task is on. */
    private suspend fun refreshLockTask(state: Applied, targets: RestrictionTargets) {
        if (!state.lockTask || targets.lockTask.isEmpty()) return
        val essential = safelyOr<Set<String>?>(null) { apps.essentialPackages() } ?: return
        val allowlist = targets.lockTask + essential
        if (allowlist == state.lockTaskPackages) return
        if (safelyOr(false) { device.setLockTaskAllowlist(allowlist) }) state.lockTaskPackages = allowlist
    }

    private suspend fun journalAdd(packages: Set<String>): Boolean = try {
        val entry = journal.load() ?: RestrictionJournalEntry()
        !entry.damaged && saveJournal(entry.copy(suspended = entry.suspended + packages))
    } catch (e: IOException) {
        false
    }

    /**
     * An app that became protected (new home, dialer or keyboard) is freed at once. It leaves the journal only
     * after the system confirmed it; otherwise it stays recorded and is tried again by the next check.
     */
    private suspend fun unprotect(state: Applied, discovered: List<DiscoveredApp>) {
        val essential = safelyOr(emptySet<String>()) { apps.essentialPackages() }
        val protectedNow = discovered.filter { it.isProtected }.mapTo(HashSet()) { it.packageName } + essential
        val due = (state.suspended + state.refused).intersect(protectedNow) - state.foreign
        state.stuckProtected = 0
        if (due.isEmpty()) return
        safely { device.setSuspended(due, false) }
        val still = safelyOr(due) { device.notConfirmedReleased(due) }
        val freed = due - still
        state.stuckProtected = still.size
        state.suspended = state.suspended - freed
        state.refused = state.refused - freed
        try {
            val entry = journal.load() ?: return
            if (!entry.damaged) journal.save(entry.copy(suspended = entry.suspended - freed))
        } catch (e: IOException) {
            DebugLog.add("journal", "protected apps freed but not recorded")
        }
        DebugLog.add("check", "newly protected: freed=${freed.size} stillBlocked=${still.size}")
    }

    private suspend fun installedPackages(): Set<String>? = try {
        apps.loadApps().mapTo(HashSet()) { it.packageName }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    // ---- management ---------------------------------------------------------------------

    override suspend fun <T> withOwnedSuspensions(block: suspend (Set<String>?) -> T): T = mutex.withLock {
        withContext(io) {
            val owned: Set<String>? = try {
                val entry = journal.load()
                if (entry?.damaged == true) {
                    null
                } else {
                    val mine = applied?.let { it.suspended + it.refused - it.foreign }.orEmpty()
                    entry?.suspended.orEmpty() + mine + leftover
                }
            } catch (_: IOException) {
                null
            }
            block(owned)
        }
    }

    override suspend fun relinquishDeviceOwner(): Boolean {
        // Before the lock: the release takes the same lock.
        if (!beforeRelinquish()) return false
        return relinquishLocked()
    }

    private suspend fun relinquishLocked(): Boolean = mutex.withLock {
        withContext(io) {
            if (applied != null) return@withContext false
            if (!releaseLocked()) return@withContext false
            safelyOr(false) { device.relinquishOwnership() }
        }
    }

    // ---- helpers ------------------------------------------------------------------------

    private fun publish(state: Applied, shizukuStopped: Boolean = false, problem: ShizukuState? = null) {
        val timerUnknown = state.timerPackages != null && (shizukuStopped || state.timerUnknown)
        mutableStatus.value = RestrictionStatus(
            active = true,
            suspendedCount = state.suspended.size - state.unconfirmed.size,
            notRestrictedCount = state.refused.size + state.unconfirmed.size,
            notificationsSilenced = state.silenced && state.silenceHolds,
            lockTaskRequested = state.lockTask,
            limit = (state.limitNote as? Capability.Limited)?.limit,
            uninstallBlocked = state.uninstallBlocked,
            protectionRequested = blockUninstall,
            protectedStillBlocked = state.stuckProtected,
            shizukuStopped = shizukuStopped,
            shellTimer = state.timerPackages != null && !timerUnknown,
            shellTimerUnknown = timerUnknown,
            shizukuProblem = problem,
            shellTimerFailed = state.viaShizuku && state.timerEndElapsed != null && state.timerPackages == null,
        )
    }

    /** Saves and reads back: a write that cannot be confirmed counts as failed. */
    private suspend fun saveJournal(entry: RestrictionJournalEntry): Boolean = try {
        journal.save(entry)
        val stored = journal.load() ?: RestrictionJournalEntry()
        !stored.damaged && stored.suspended == entry.suspended && stored.lockTaskSet == entry.lockTaskSet &&
            stored.interruption == entry.interruption &&
            stored.interruptionApplied == entry.interruptionApplied && stored.uninstallBlocked == entry.uninstallBlocked
    } catch (e: IOException) {
        false
    }

    /** Platform calls must never throw into the state machine; a failure is a failed restriction. */
    private inline fun safely(block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.add("error", "${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private inline fun <T> safelyOr(fallback: T, block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        DebugLog.add("error", "${e.javaClass.simpleName}: ${e.message}")
        fallback
    }

    /** Runs [block] and logs how long it took, also when it throws. */
    private inline fun <T> timed(label: String, block: () -> T): T {
        val started = System.nanoTime()
        try {
            return block()
        } finally {
            DebugLog.add("apply", "$label took ${(System.nanoTime() - started) / 1_000_000} ms")
        }
    }

    private fun UnavailableReason.toEndReason(): EndReason = when (this) {
        UnavailableReason.PermissionMissing -> EndReason.PermissionLost
        UnavailableReason.PolicyRejected -> EndReason.PolicyFailure
        UnavailableReason.StorageError -> EndReason.InternalError
        UnavailableReason.EngineMissing, UnavailableReason.DeviceUnsupported -> EndReason.DeviceUnsupported
    }

    private companion object {
        /** Do Not Disturb changes are applied asynchronously; do not read them back as lost right away. */
        const val SILENCE_GRACE_MILLIS = 5_000L
    }
}
