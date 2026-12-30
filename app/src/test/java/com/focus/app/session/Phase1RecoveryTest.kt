package com.focus.app.session

import com.focus.app.domain.CleanupCode
import com.focus.app.domain.DeploymentLevel
import com.focus.app.domain.DeviceCapabilities
import com.focus.app.domain.DiscoveredApp
import com.focus.app.domain.EndReason
import com.focus.app.domain.FocusMode
import com.focus.app.domain.ProtectionReason
import com.focus.app.domain.RestrictionJournalEntry
import com.focus.app.domain.SessionPlan
import com.focus.app.domain.SessionState
import com.focus.app.domain.ShizukuState
import com.focus.app.domain.StartCheck
import com.focus.app.domain.StartResult
import com.focus.app.domain.UnavailableReason
import com.focus.app.domain.WakeScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 1: the real engine and coordinator together, over a fake device that survives "restarts". */
class Phase1RecoveryTest {
    private val owner = DeviceCapabilities(DeploymentLevel.DeviceOwner, true, true, true, true)
    private val shizuku = DeviceCapabilities(DeploymentLevel.Shizuku, true, false, true, true, ShizukuState.Granted)
    private val stopped = DeviceCapabilities(DeploymentLevel.Regular, false, false, true, true)
    private val minute = 60_000L

    private class Rig(caps: DeviceCapabilities) {
        val device = FakeDevice(caps)
        val journal = FakeJournal()
        val store = FakeSessionStore()
        val history = FakeHistory()
        val time = FakeTime(wall = 10_000_000L)
        val waker = FakeWaker()
        val apps = FakeApps(
            listOf(
                DiscoveredApp("com.focus.app", "fOCUS", ProtectionReason.ThisApp),
                DiscoveredApp("com.home", "Home", ProtectionReason.Launcher),
                DiscoveredApp("com.game", "Game"),
                DiscoveredApp("com.mail", "Mail"),
            ),
        )

        /** A new process: nothing in memory, everything stored is still there. */
        fun boot(): Pair<SessionEngine, RestrictionCoordinator> {
            val coordinator = RestrictionCoordinator(device, journal, apps, time, io = Dispatchers.Unconfined)
            var ids = 0
            val engine = SessionEngine(store, history, FakeSchedules(), coordinator, time, waker, newId = { "id${ids++}" })
            return engine to coordinator
        }

        /** What FocusApplication does when the process starts. */
        suspend fun startProcess(): SessionEngine {
            val (engine, coordinator) = boot()
            engine.reconcile()
            val state = engine.state.value
            if (state !is SessionState.Active && !engine.recovery.value.stateUnreadable) coordinator.releaseIfNotApplied()
            return engine
        }

        fun assertNothingLeft() {
            assertTrue("suspended ${device.suspended}", device.suspended.isEmpty())
            assertNull(device.lockTaskAllowlist)
            assertFalse(device.uninstallBlocked)
            assertFalse(device.silenced)
            assertNull(journal.stored)
        }
    }

    private val plan = SessionPlan(FocusMode.CallOnly, emptySet(), 30)

    private suspend fun expectCrash(block: suspend () -> Unit) {
        var crashed = false
        try {
            block()
        } catch (_: SimulatedCrash) {
            crashed = true
        }
        assertTrue("expected a crash", crashed)
    }

    @Test
    fun crashAtEveryApplyStep_nextStartLeavesNothingBehind() = runBlocking {
        for (step in listOf("forceStop", "suspend", "verify", "lockTaskSet", "block")) {
            val rig = Rig(owner)
            val (engine, _) = rig.boot()
            rig.device.crashAt = step
            expectCrash { engine.start(plan) }
            rig.device.crashAt = null

            val next = rig.startProcess()

            assertTrue(step, next.state.value is SessionState.Failed)
            rig.assertNothingLeft()
        }
    }

    @Test
    fun crashAtEveryReleaseStep_nextStartFinishesTheRelease() = runBlocking {
        for (step in listOf("unsuspend", "lockTaskClear", "unblock", "dndRestore")) {
            val rig = Rig(owner)
            val (engine, _) = rig.boot()
            assertEquals(step, StartResult.Started, engine.start(plan))
            rig.time.advance(31 * minute)
            rig.device.crashAt = step
            expectCrash { engine.reconcile() }
            rig.device.crashAt = null

            val next = rig.startProcess()

            assertTrue(step, next.state.value is SessionState.Completed)
            rig.assertNothingLeft()
        }
    }

    @Test
    fun journalUnreadableAtRelease_isNeverClearedOrOverwritten() = runBlocking {
        val rig = Rig(owner)
        val (engine, _) = rig.boot()
        engine.start(plan)
        val recorded = rig.journal.stored
        rig.time.advance(31 * minute)
        rig.journal.failLoad = true

        val next = rig.startProcess()

        assertEquals(recorded, rig.journal.stored)
        assertTrue(next.recovery.value.needsAttention)
        assertTrue(CleanupCode.JournalUnreadable in next.recovery.value.codes)
        rig.journal.failLoad = false
        next.reconcile()
        rig.assertNothingLeft()
    }

    @Test
    fun damagedJournal_manualReleaseSweepsAndClears() = runBlocking {
        val rig = Rig(owner)
        rig.device.suspended += setOf("com.game")
        rig.journal.stored = RestrictionJournalEntry(damaged = true)
        val engine = rig.startProcess()

        assertEquals(setOf("com.game"), rig.device.suspended)
        assertTrue(engine.recovery.value.manualReleaseAllowed)
        assertTrue(engine.releaseManually())
        assertTrue(rig.device.suspended.isEmpty())
        assertNull(rig.journal.stored)
        assertFalse(engine.recovery.value.needsAttention)
    }

    @Test
    fun manualReleaseIsRefusedForAHealthySession() = runBlocking {
        val rig = Rig(owner)
        val (engine, _) = rig.boot()
        engine.start(plan)

        assertFalse(engine.releaseManually())
        assertFalse(rig.device.suspended.isEmpty())
        assertTrue(engine.state.value is SessionState.Active)
    }

    @Test
    fun journalWriteFailure_changesNothingAndIsNotActive() = runBlocking {
        val rig = Rig(owner)
        rig.journal.failSave = true
        val (engine, _) = rig.boot()

        assertEquals(StartResult.Failed(EndReason.InternalError), engine.start(plan))
        assertTrue(rig.device.suspended.isEmpty())
    }

    @Test
    fun readBackMismatch_failsTheStartAndRollsBack() = runBlocking {
        val rig = Rig(owner)
        rig.device.ignoreSuspend = setOf("com.game")
        val (engine, _) = rig.boot()

        assertEquals(StartResult.Failed(EndReason.PolicyFailure), engine.start(plan))
        rig.assertNothingLeft()
    }

    @Test
    fun duplicateRelease_isHarmless() = runBlocking {
        val rig = Rig(owner)
        val (engine, coordinator) = rig.boot()
        engine.start(plan)

        repeat(3) { coordinator.release() }

        rig.assertNothingLeft()
    }

    @Test
    fun partialRelease_isReportedAndRetried() = runBlocking {
        val rig = Rig(owner)
        val (engine, _) = rig.boot()
        engine.start(plan)
        rig.device.refuseUnsuspend = setOf("com.mail")
        rig.time.advance(31 * minute)
        engine.reconcile()

        val report = engine.recovery.value
        assertTrue(report.cleanup.pending)
        assertEquals(1, report.cleanup.blockedCount)
        assertTrue(CleanupCode.AppsStillBlocked in report.codes)
        assertNotNull(report.cleanup.lastAttemptWallMillis)
        assertEquals(30_000L, rig.waker.lastDelayMillis)

        rig.device.refuseUnsuspend = emptySet()
        engine.reconcile()
        assertFalse(engine.recovery.value.needsAttention)
        rig.assertNothingLeft()
    }

    @Test
    fun rebootBeforeExpiry_keepsTheSession_andLateWakeAfterExpiryReleases() = runBlocking {
        val rig = Rig(owner)
        val (engine, _) = rig.boot()
        engine.start(plan)
        rig.time.wall += 10 * minute
        rig.time.elapsed = 5_000L
        rig.time.boot = 2

        val next = rig.startProcess()
        assertTrue(next.state.value is SessionState.Active)
        assertFalse(rig.device.suspended.isEmpty())

        rig.time.advance(5 * 60 * minute) // the wake-up arrives hours late
        next.reconcile()
        assertTrue(next.state.value is SessionState.Completed)
        rig.assertNothingLeft()
    }

    @Test
    fun clockSetBackWithinOneBoot_doesNotExtendTheSession() = runBlocking {
        val rig = Rig(owner)
        val (engine, _) = rig.boot()
        engine.start(plan)
        rig.time.elapsed += 31 * minute
        rig.time.wall -= 24 * 60 * minute

        engine.reconcile()

        assertTrue(engine.state.value is SessionState.Completed)
        rig.assertNothingLeft()
    }

    @Test
    fun deviceOwnerLost_doesNotFallBackToShizuku() = runBlocking {
        val rig = Rig(owner)
        val (engine, _) = rig.boot()
        engine.start(plan)
        rig.device.caps = shizuku
        rig.device.log.clear()

        val next = rig.startProcess()

        val state = next.state.value
        assertTrue(state is SessionState.Interrupted)
        assertEquals(EndReason.PolicyFailure, (state as SessionState.Interrupted).result.reason)
        assertFalse("suspend" in rig.device.log)
    }

    @Test
    fun deviceOwnerLostWhileRunning_isALoss() = runBlocking {
        val rig = Rig(owner)
        val (engine, coordinator) = rig.boot()
        engine.start(plan)
        rig.device.caps = shizuku

        assertEquals(EndReason.PolicyFailure, coordinator.check())
    }

    @Test
    fun shizukuGoneAtExpiry_keepsTheRecordUntilItIsBack() = runBlocking {
        val rig = Rig(shizuku)
        val (engine, _) = rig.boot()
        engine.start(SessionPlan(FocusMode.FullFocus, emptySet(), 30))
        rig.device.caps = stopped
        rig.device.unreachable = true
        rig.time.advance(31 * minute)

        engine.reconcile()
        assertTrue(engine.recovery.value.cleanup.pending)
        assertNotNull(rig.journal.stored)

        rig.device.caps = shizuku
        rig.device.unreachable = false
        engine.reconcile()
        rig.assertNothingLeft()
    }

    @Test
    fun unreadableState_blocksNewSessions_andReleasesOnlyAfterTheRecordedEnd() = runBlocking {
        val rig = Rig(owner)
        val (engine, _) = rig.boot()
        engine.start(plan)
        val saved = rig.store.stored
        rig.store.failLoad = true

        val next = rig.startProcess()
        assertTrue(next.recovery.value.stateUnreadable)
        assertEquals(StartCheck.Unavailable(UnavailableReason.StorageError), next.checkStart(plan))
        next.acknowledge()
        assertEquals(saved, rig.store.stored)
        assertFalse(rig.device.suspended.isEmpty())

        rig.time.advance(31 * minute)
        next.reconcile()
        rig.assertNothingLeft()
        assertFalse(next.recovery.value.needsAttention)
        assertEquals(SessionState.Idle, next.state.value)
    }

    @Test
    fun stateReadableAgain_resumesTheSession() = runBlocking {
        val rig = Rig(owner)
        val (engine, _) = rig.boot()
        engine.start(plan)
        rig.store.failLoad = true
        val next = rig.startProcess()

        rig.store.failLoad = false
        next.reconcile()

        assertTrue(next.state.value is SessionState.Active)
        assertFalse(next.recovery.value.needsAttention)
    }

    @Test
    fun aFailedStateWriteAtTheEnd_isWrittenLater() = runBlocking {
        val rig = Rig(owner)
        val (engine, _) = rig.boot()
        engine.start(plan)
        rig.time.advance(31 * minute)
        rig.store.failSave = true
        engine.reconcile()
        assertTrue(rig.store.stored is SessionState.Active)

        rig.store.failSave = false
        engine.reconcile()
        assertTrue(rig.store.stored is SessionState.Completed)
    }

    @Test
    fun oneFailingSchedulerDoesNotStopTheOther() {
        val broken = object : WakeScheduler {
            override fun scheduleReconcile(delayMillis: Long) = throw IllegalStateException()
            override fun cancelReconcile() = throw IllegalStateException()
        }
        val working = FakeWaker()
        val both = CompositeWakeScheduler(listOf(broken, working))

        both.scheduleReconcile(5L)
        assertEquals(5L, working.lastDelayMillis)
        both.cancelReconcile()
        assertTrue(working.cancelled)
    }
}
