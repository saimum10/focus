package com.focus.app.session

import com.focus.app.domain.AppKiller
import com.focus.app.domain.DebugLog
import com.focus.app.domain.DeviceGuard
import com.focus.app.domain.InstalledAppsSource
import com.focus.app.domain.KillAvailability
import com.focus.app.domain.KillBlocker
import com.focus.app.domain.KillDevice
import com.focus.app.domain.KillJournal
import com.focus.app.domain.KillMethod
import com.focus.app.domain.KillPlan
import com.focus.app.domain.KillReport
import com.focus.app.domain.KillRoute
import com.focus.app.domain.KillSettings
import com.focus.app.domain.KillSettingsRepository
import com.focus.app.domain.KillState
import com.focus.app.domain.OwnerKillVerdict
import com.focus.app.domain.OwnerTestResult
import com.focus.app.domain.planKill
import com.focus.app.domain.resolveKillRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * "Kill all". Only one run at a time. A result is counted only after the system state was read back.
 * The Device Owner method (suspend, then unsuspend) is used only after [testOwnerMethod] proved on
 * this system build that it ends processes; every suspension is journaled first and released by
 * [recover] if a run was interrupted. Apps the session owns are never touched.
 */
class KillEngine(
    private val apps: InstalledAppsSource,
    private val device: KillDevice,
    private val settings: KillSettingsRepository,
    private val journal: KillJournal,
    private val guard: DeviceGuard,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val settleMillis: Long = 700L,
) : AppKiller {

    private val busy = Mutex()
    private val mutableState = MutableStateFlow<KillState>(KillState.Idle)
    override val state: StateFlow<KillState> = mutableState

    override fun killAll() = exclusive { run() }

    override fun killOnScreenOff() {
        if (device.inCall()) return
        killAll()
    }

    override suspend fun killNow(): Boolean {
        if (device.inCall() || !busy.tryLock()) return false
        val result = runLocked { run() }
        // A run in which every attempted app survived did nothing, so it is not a success.
        return result is KillState.Done && (result.report.done > 0 || result.report.failed == 0)
    }

    override fun testOwnerMethod() = exclusive { KillState.Tested(test()) }

    override fun tryOwnerHide() = exclusive { runHide(limit = TRIAL) }

    override fun dismiss() {
        if (mutableState.value != KillState.Running) mutableState.value = KillState.Idle
    }

    private fun exclusive(work: suspend () -> KillState) {
        if (!busy.tryLock()) return
        // Set before launching, so the caller sees the run at once.
        mutableState.value = KillState.Running
        scope.launch { runLocked(work) }
    }

    /** The caller holds [busy]; it is released here. */
    private suspend fun runLocked(work: suspend () -> KillState): KillState {
        mutableState.value = KillState.Running
        var result: KillState = KillState.Failed
        try {
            result = withContext(io) { work() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.add("kill", "${e.javaClass.simpleName}: ${e.message}")
        } finally {
            mutableState.value = result
            busy.unlock()
        }
        return result
    }

    override suspend fun availability(): KillAvailability = withContext(io) {
        val owner = device.isOwner()
        val shizuku = device.shizukuReady()
        val route = resolveKillRoute(
            settings.settings.first().method,
            owner,
            shizuku,
            settings.ownerVerdict(device.build),
        )
        val stuck = try {
            journal.load().size
        } catch (_: IOException) {
            0
        }
        KillAvailability(route, canTestOwner = owner && shizuku, stuck = stuck)
    }

    private suspend fun plan(current: KillSettings, owned: Set<String>): KillPlan =
        planKill(
            apps.loadApps(),
            device::state,
            owned + setOfNotNull(device.wallpaperPackage()),
            current.includeSystem,
        )

    private suspend fun run(): KillState {
        val current = settings.settings.first()
        val route = resolveKillRoute(
            current.method,
            device.isOwner(),
            device.shizukuReady(),
            settings.ownerVerdict(device.build),
        )
        return when (route) {
            is KillRoute.Blocked -> KillState.Blocked(route.reason)
            is KillRoute.Use ->
                when (route.method) {
                    KillMethod.Shizuku -> runShizuku(current)
                    KillMethod.OwnerHide -> runHide()
                    else -> runOwner(current)
                }
        }
    }

    private suspend fun runShizuku(current: KillSettings): KillState {
        val plan = plan(current, emptySet())
        for (chunk in plan.targets.chunked(CHUNK)) {
            try {
                device.forceStop(chunk.toSet())
            } catch (e: Exception) {
                // The read back below counts these as failed.
                DebugLog.add("kill", "force-stop: ${e.message}")
            }
        }
        val done = plan.targets.count { device.state(it)?.stopped == true }
        return KillState.Done(
            KillReport(KillMethod.Shizuku, done, plan.alreadyStopped, plan.skipped, plan.targets.size - done),
        )
    }

    private suspend fun runOwner(current: KillSettings): KillState = guard.withOwnedSuspensions { owned ->
        if (owned == null) return@withOwnedSuspensions KillState.Failed
        release(owned)
        val plan = plan(current, owned)
        val failed = pulse(plan.targets)
        KillState.Done(
            KillReport(
                KillMethod.DeviceOwner,
                plan.targets.size - failed.size,
                plan.alreadyStopped,
                plan.skipped,
                failed.size,
            ),
        )
    }

    private suspend fun runHide(limit: Int? = null): KillState = guard.withOwnedSuspensions { owned ->
        if (owned == null || !device.isOwner()) return@withOwnedSuspensions KillState.Failed
        release(owned)
        // System apps are never hidden, whatever the setting says.
        val current = settings.settings.first().copy(includeSystem = false)
        val plan = plan(current, owned + device.keepVisible())
        val targets = if (limit == null) plan.targets else plan.targets.take(limit).toSet()
        val failed = hidePulse(targets)
        if (limit == null) {
            KillState.Done(
                KillReport(
                    KillMethod.OwnerHide,
                    targets.size - failed.size,
                    plan.alreadyStopped,
                    plan.skipped,
                    failed.size,
                ),
            )
        } else {
            val labels = apps.loadApps().associate { it.packageName to it.label }
            KillState.Tried((targets - failed).map { labels[it] ?: it }, failed.size)
        }
    }

    /** Hides and shows [targets] one at a time. Returns those refused or still hidden. */
    private suspend fun hidePulse(targets: Set<String>): Set<String> {
        if (targets.isEmpty()) return emptySet()
        // Nothing is hidden unless this write worked.
        journal.save(journal.load() + targets)
        val failed = HashSet<String>()
        for (packageName in targets) {
            try {
                try {
                    if (!device.setHidden(packageName, true)) failed += packageName
                } finally {
                    device.setHidden(packageName, false)
                }
            } catch (e: RuntimeException) {
                failed += packageName
                DebugLog.add("kill", "hide $packageName: ${e.message}")
            }
        }
        val stuck = targets.filterTo(HashSet()) { device.isHidden(it) }
        journal.save(journal.load() - (targets - stuck))
        return failed + stuck
    }

    /** Suspends and releases [targets]. Returns those refused or still suspended. */
    private suspend fun pulse(targets: Set<String>): Set<String> {
        if (targets.isEmpty()) return emptySet()
        // Nothing is suspended unless this write worked.
        journal.save(journal.load() + targets)
        var refused: Set<String> = targets
        try {
            refused = device.setSuspended(targets, true)
            delay(settleMillis)
        } finally {
            // Also when suspending threw half way or the run was cancelled.
            device.setSuspended(targets, false)
        }
        val stuck = targets.filterTo(HashSet()) { device.state(it)?.suspended == true }
        journal.save(journal.load() - (targets - stuck))
        return refused + stuck
    }

    override suspend fun recover(): Boolean = withContext(io) {
        try {
            guard.withOwnedSuspensions { owned ->
                if (owned == null) journal.load().isEmpty() else release(owned)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.add("kill", "recover: ${e.message}")
            false
        }
    }

    /** Must run inside the guard. */
    private suspend fun release(owned: Set<String>): Boolean {
        val pending = journal.load()
        if (pending.isEmpty()) return true
        // What the session owns is released by the session.
        val mine = pending - owned
        if (device.isOwner() && mine.isNotEmpty()) {
            device.setSuspended(mine, false)
            mine.filter { device.isHidden(it) }.forEach { device.setHidden(it, false) }
        }
        val stuck = mine.filterTo(HashSet()) { device.state(it)?.suspended == true || device.isHidden(it) }
        journal.save(stuck)
        return stuck.isEmpty()
    }

    private suspend fun test(): OwnerTestResult {
        if (!device.isOwner() || !device.shizukuReady()) return OwnerTestResult.NeedsOwnerAndShizuku
        return guard.withOwnedSuspensions { owned ->
            if (owned == null) return@withOwnedSuspensions OwnerTestResult.Failed
            release(owned)
            val targets = plan(settings.settings.first().copy(includeSystem = false), owned).targets
            val before = device.processIds(targets).filterValues { it.isNotEmpty() }
            val sample = before.keys.take(SAMPLE).toSet()
            if (sample.isEmpty()) return@withOwnedSuspensions OwnerTestResult.NothingRunning
            val failed = pulse(sample)
            val tested = sample - failed
            if (tested.isEmpty() || failed.any { device.state(it)?.suspended == true }) {
                return@withOwnedSuspensions OwnerTestResult.Failed
            }
            val after = device.processIds(tested)
            // An app that started again has new ids; only a surviving old id counts against the method.
            val kills = tested.all { pkg -> after[pkg].orEmpty().none { it in before.getValue(pkg) } }
            settings.saveOwnerVerdict(
                device.build,
                if (kills) OwnerKillVerdict.Kills else OwnerKillVerdict.DoesNotKill,
            )
            if (kills) OwnerTestResult.Kills else OwnerTestResult.DoesNotKill
        }
    }

    private companion object {
        const val CHUNK = 25
        const val SAMPLE = 3
        const val TRIAL = 3
    }
}
