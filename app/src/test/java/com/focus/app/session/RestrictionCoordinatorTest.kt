package com.focus.app.session

import com.focus.app.domain.CapabilityLimit
import com.focus.app.domain.DeploymentLevel
import com.focus.app.domain.DeviceCapabilities
import com.focus.app.domain.DiscoveredApp
import com.focus.app.domain.EndReason
import com.focus.app.domain.EnforcementResult
import com.focus.app.domain.FocusMode
import com.focus.app.domain.InterruptionSnapshot
import com.focus.app.domain.ProtectionReason
import com.focus.app.domain.ProtectionSetting
import com.focus.app.domain.RestrictionJournalEntry
import com.focus.app.domain.SessionPlan
import com.focus.app.domain.ShizukuState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The restriction logic against fakes: what is suspended, what is never touched, honest
 * reporting of partial results, write-ahead journal, release that retries, restart safety,
 * loss detection. Written in Phase 5, run in Phase 8. The Android calls behind
 * `DeviceControl` (DevicePolicyManager, NotificationManager) are verified on a device in Phase 8.
 */
class RestrictionCoordinatorTest {
    private val ownerCaps = DeviceCapabilities(DeploymentLevel.DeviceOwner, true, true, true, false)
    private val regularCaps = DeviceCapabilities(DeploymentLevel.Regular, false, false, true, true)
    private val shizukuCaps = DeviceCapabilities(DeploymentLevel.Shizuku, true, false, true, false, ShizukuState.Granted)

    private val appList = listOf(
        DiscoveredApp("com.focus.app", "fOCUS", ProtectionReason.ThisApp),
        DiscoveredApp("com.home", "Home", ProtectionReason.Launcher),
        DiscoveredApp("com.game", "Game"),
        DiscoveredApp("com.social", "Social"),
        DiscoveredApp("com.mail", "Mail"),
    )

    private class Rig(caps: DeviceCapabilities, apps: List<DiscoveredApp>) {
        val device = FakeDevice(caps)
        val journal = FakeJournal()
        val apps = FakeApps(apps)
        val time = FakeTime(wall = 1_000_000L)

        fun coordinator(blockUninstall: Boolean = true) =
            RestrictionCoordinator(device, journal, apps, time, io = Dispatchers.Unconfined, blockUninstall = blockUninstall)
    }

    private fun owner() = Rig(ownerCaps, appList)
    private fun regular() = Rig(regularCaps, appList)

    private fun plan(mode: FocusMode, vararg packages: String) = SessionPlan(mode, packages.toSet(), 30)

    // ---- apply: device owner ------------------------------------------------------------

    @Test
    fun selectedApps_suspendsOnlyChosenApps_andReportsIt() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        assertEquals(EnforcementResult.Applied, c.apply(plan(FocusMode.SelectedApps, "com.game", "com.mail")))
        assertEquals(setOf("com.game", "com.mail"), rig.device.suspended)
        assertEquals(setOf("com.game", "com.mail"), rig.journal.stored!!.suspended)
        assertTrue(c.status.value.active)
        assertEquals(2, c.status.value.suspendedCount)
        assertEquals(0, c.status.value.notRestrictedCount)
    }

    @Test
    fun protectedApps_areNeverSuspended_evenIfSelected() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.SelectedApps, "com.game", "com.home", "com.focus.app"))
        assertEquals(setOf("com.game"), rig.device.suspended)
    }

    @Test
    fun selectedApps_nothingRestrictableLeft_fails() = runBlocking {
        val rig = owner()
        val result = rig.coordinator().apply(plan(FocusMode.SelectedApps, "com.home"))
        assertEquals(EnforcementResult.Failed(EndReason.PolicyFailure), result)
        assertTrue(rig.device.suspended.isEmpty())
    }

    @Test
    fun selectedApps_ifTheSystemRefusesOne_theWholeStartFailsAndIsUndone() = runBlocking {
        val rig = owner()
        rig.device.refuse = setOf("com.game")
        val c = rig.coordinator()
        assertEquals(EnforcementResult.Failed(EndReason.PolicyFailure), c.apply(plan(FocusMode.SelectedApps, "com.game", "com.mail")))
        assertTrue(rig.device.suspended.isEmpty())
        assertNull(rig.journal.stored)
        assertFalse(c.status.value.active)
    }

    @Test
    fun fullFocus_suspendsAllRestrictableApps_andRequestsLockTask() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        assertEquals(EnforcementResult.Applied, c.apply(plan(FocusMode.FullFocus)))
        assertEquals(setOf("com.game", "com.social", "com.mail"), rig.device.suspended)
        assertEquals(setOf("com.focus.app", "com.home"), rig.device.lockTaskAllowlist)
        assertTrue(c.status.value.lockTaskRequested)
    }

    @Test
    fun fullFocus_partialRefusal_isReported_notHidden() = runBlocking {
        val rig = owner()
        rig.device.refuse = setOf("com.social")
        val c = rig.coordinator()
        assertEquals(EnforcementResult.Applied, c.apply(plan(FocusMode.FullFocus)))
        assertEquals(2, c.status.value.suspendedCount)
        assertEquals(1, c.status.value.notRestrictedCount)
    }

    @Test
    fun fullFocus_nothingCouldBeSuspended_fails() = runBlocking {
        val rig = owner()
        rig.device.refuse = setOf("com.game", "com.social", "com.mail")
        assertEquals(EnforcementResult.Failed(EndReason.PolicyFailure), rig.coordinator().apply(plan(FocusMode.FullFocus)))
        assertNull(rig.journal.stored)
    }

    @Test
    fun lockTaskRefused_doesNotFakeIt_andDoesNotFailTheSession() = runBlocking {
        val rig = owner()
        rig.device.lockTaskRefuses = true
        val c = rig.coordinator()
        assertEquals(EnforcementResult.Applied, c.apply(plan(FocusMode.FullFocus)))
        assertFalse(c.status.value.lockTaskRequested)
    }

    @Test
    fun aThrowingSystemCall_isAFailedRestriction_notACrash() = runBlocking {
        val rig = owner()
        rig.device.throwOnSuspend = true
        val c = rig.coordinator()
        assertEquals(EnforcementResult.Failed(EndReason.PolicyFailure), c.apply(plan(FocusMode.FullFocus)))
        assertFalse(c.status.value.active)
    }

    @Test
    fun unreadableJournal_meansNothingIsChanged() = runBlocking {
        val rig = owner()
        rig.journal.failLoad = true
        assertEquals(EnforcementResult.Failed(EndReason.InternalError), rig.coordinator().apply(plan(FocusMode.FullFocus)))
        assertTrue(rig.device.suspended.isEmpty())
    }

    @Test
    fun journalThatCannotBeWritten_meansNothingIsChanged() = runBlocking {
        val rig = owner()
        rig.journal.failSave = true
        assertEquals(EnforcementResult.Failed(EndReason.InternalError), rig.coordinator().apply(plan(FocusMode.FullFocus)))
        assertTrue(rig.device.suspended.isEmpty())
    }

    @Test
    fun appsListUnreadable_failsHonestly() = runBlocking {
        val rig = owner()
        rig.apps.fail = true
        assertEquals(EnforcementResult.Failed(EndReason.PolicyFailure), rig.coordinator().apply(plan(FocusMode.FullFocus)))
    }

    @Test
    fun apply_isIdempotent() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.SelectedApps, "com.game"))
        assertEquals(EnforcementResult.Applied, c.apply(plan(FocusMode.SelectedApps, "com.game")))
        assertEquals(setOf("com.game"), rig.device.suspended)
        assertEquals(setOf("com.game"), rig.journal.stored!!.suspended)
    }

    @Test
    fun reapplyWithAnotherSet_freesTheAppsThatLeftThePlan() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.SelectedApps, "com.game"))
        c.apply(plan(FocusMode.SelectedApps, "com.mail"))
        assertEquals(setOf("com.mail"), rig.device.suspended)
    }

    // ---- regular device -----------------------------------------------------------------

    @Test
    fun regularDevice_cannotBlockApps_soThoseModesFail() = runBlocking {
        val rig = regular()
        val c = rig.coordinator()
        listOf(FocusMode.SelectedApps, FocusMode.FullFocus, FocusMode.ScheduledFocus).forEach {
            assertEquals(EnforcementResult.Failed(EndReason.DeviceUnsupported), c.apply(plan(it, "com.game")))
        }
        assertTrue(rig.device.suspended.isEmpty())
        assertFalse(c.status.value.active)
    }

    @Test
    fun regularDevice_callOnly_silencesNotifications_andRestoresThemAfterwards() = runBlocking {
        val rig = regular()
        val original = rig.device.interruption
        val c = rig.coordinator()
        assertEquals(EnforcementResult.Applied, c.apply(plan(FocusMode.CallOnly)))
        assertTrue(rig.device.silenced)
        assertEquals(original, rig.journal.stored!!.interruption) // saved before it was changed
        assertTrue(c.status.value.notificationsSilenced)
        assertEquals(CapabilityLimit.NotificationsOnly, c.status.value.limit)
        assertEquals(0, c.status.value.suspendedCount)

        c.release()
        assertFalse(rig.device.silenced)
        assertEquals(original, rig.device.interruption)
        assertNull(rig.journal.stored)
        assertFalse(c.status.value.active)
    }

    @Test
    fun regularDevice_callOnly_withoutAccess_failsInsteadOfPretending() = runBlocking {
        val rig = regular()
        rig.device.caps = regularCaps.copy(notificationControlGranted = false)
        assertEquals(EnforcementResult.Failed(EndReason.PermissionLost), rig.coordinator().apply(plan(FocusMode.CallOnly)))
        assertFalse(rig.device.silenced)
    }

    @Test
    fun release_neverOverwritesTheUsersOwnDoNotDisturbChange() = runBlocking {
        val rig = regular()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.CallOnly))
        rig.device.userChangedDnd = true
        c.release()
        assertTrue(rig.device.silenced) // untouched: the fake models the person's own setting
        assertNull(rig.journal.stored)
    }

    @Test
    fun deviceOwner_callOnly_silencingIsExtra_notRequired() = runBlocking {
        val rig = owner() // access not granted
        val c = rig.coordinator()
        assertEquals(EnforcementResult.Applied, c.apply(plan(FocusMode.CallOnly)))
        assertFalse(c.status.value.notificationsSilenced)
        assertEquals(3, c.status.value.suspendedCount)
    }

    // ---- release ------------------------------------------------------------------------

    @Test
    fun release_removesEverything_andClearsTheJournal() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.FullFocus))
        c.release()
        assertTrue(rig.device.suspended.isEmpty())
        assertNull(rig.device.lockTaskAllowlist)
        assertNull(rig.journal.stored)
        assertFalse(c.status.value.active)
    }

    @Test
    fun release_isSafeWhenNothingIsApplied() = runBlocking {
        val rig = owner()
        rig.coordinator().release()
        assertNull(rig.journal.stored)
    }

    @Test
    fun release_whenTheSystemRefuses_keepsTheJournalSoItCanBeRetried() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.SelectedApps, "com.game", "com.mail"))
        rig.device.refuseUnsuspend = setOf("com.game")
        c.release()
        assertEquals(setOf("com.game"), rig.device.suspended)
        assertEquals(setOf("com.game"), rig.journal.stored!!.suspended) // still on record

        rig.device.refuseUnsuspend = emptySet()
        c.release()
        assertTrue(rig.device.suspended.isEmpty())
        assertNull(rig.journal.stored)
    }

    // ---- shell timer ---------------------------------------------------------------------

    private fun shizuku() = Rig(shizukuCaps, appList)

    @Test
    fun shellTimer_isArmedWithTheSuspendedApps_andTheRemainingTimeRoundedUp() = runBlocking {
        val rig = shizuku()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.SelectedApps, "com.game", "com.mail"))
        c.armShellTimer(90_500L)
        assertEquals(setOf("com.game", "com.mail"), rig.device.timerPackages)
        assertEquals(91L, rig.device.timerSeconds)
        assertTrue(c.status.value.shellTimer)
    }

    @Test
    fun shellTimer_isNotUsedOnADeviceOwner() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.SelectedApps, "com.game"))
        c.armShellTimer(60_000L)
        assertEquals(0, rig.device.timerStarts)
        assertFalse(c.status.value.shellTimer)
        assertFalse(c.status.value.shellTimerFailed)
    }

    @Test
    fun shellTimer_failingToStart_doesNotEndTheSession_butIsReported() = runBlocking {
        val rig = shizuku()
        rig.device.refuseTimer = true
        val c = rig.coordinator()
        assertEquals(EnforcementResult.Applied, c.apply(plan(FocusMode.SelectedApps, "com.game")))
        c.armShellTimer(60_000L)
        assertTrue(c.status.value.active)
        assertFalse(c.status.value.shellTimer)
        assertTrue(c.status.value.shellTimerFailed)
    }

    @Test
    fun release_stopsTheShellTimer_soAnEarlyEndLeavesNothingBehind() = runBlocking {
        val rig = shizuku()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.SelectedApps, "com.game"))
        c.armShellTimer(60_000L)
        c.release()
        assertNull(rig.device.timerPackages)
        assertTrue(rig.device.suspended.isEmpty())
    }

    @Test
    fun release_withNothingApplied_doesNotTouchTheShell() = runBlocking {
        val rig = shizuku()
        rig.coordinator().release()
        assertEquals(0, rig.device.timerCancels)
    }

    @Test
    fun check_restartsAShellTimerThatDied_withTheTimeThatIsLeft() = runBlocking {
        val rig = shizuku()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.SelectedApps, "com.game", "com.mail"))
        c.armShellTimer(90_000L)
        rig.device.timerPackages = null // killed by the system
        rig.time.advance(10_000L)
        assertNull(c.check())
        assertEquals(2, rig.device.timerStarts)
        assertEquals(80L, rig.device.timerSeconds)
        assertTrue(c.status.value.shellTimer)
    }

    @Test
    fun check_leavesAHealthyShellTimerAlone() = runBlocking {
        val rig = shizuku()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.SelectedApps, "com.game"))
        c.armShellTimer(90_000L)
        assertNull(c.check())
        assertEquals(1, rig.device.timerStarts)
    }

    // ---- restart safety -----------------------------------------------------------------

    @Test
    fun afterACrash_theNextProcessUndoesWhatTheJournalRecords() = runBlocking {
        val rig = owner()
        rig.coordinator().apply(plan(FocusMode.FullFocus))
        assertTrue(rig.device.suspended.isNotEmpty())

        // The process died: a new coordinator starts with the same device and journal, nothing applied.
        val next = rig.coordinator()
        next.releaseIfNotApplied()
        assertTrue(rig.device.suspended.isEmpty())
        assertNull(rig.journal.stored)
    }

    @Test
    fun releaseIfNotApplied_leavesAnAppliedSessionAlone() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.FullFocus))
        c.releaseIfNotApplied()
        assertEquals(3, rig.device.suspended.size)
    }

    @Test
    fun afterARestart_applyingAgainConvergesOnTheSameState() = runBlocking {
        val rig = owner()
        rig.coordinator().apply(plan(FocusMode.SelectedApps, "com.game"))
        val next = rig.coordinator()
        assertEquals(EnforcementResult.Applied, next.apply(plan(FocusMode.SelectedApps, "com.game")))
        assertEquals(setOf("com.game"), rig.device.suspended)
    }

    @Test
    fun theOriginalDoNotDisturbState_isKeptAcrossARestart() = runBlocking {
        val rig = regular()
        val original = rig.device.interruption
        rig.coordinator().apply(plan(FocusMode.CallOnly))
        val next = rig.coordinator()
        next.apply(plan(FocusMode.CallOnly)) // re-applied: must not record "silenced" as the original
        assertEquals(original, rig.journal.stored!!.interruption)
    }

    // ---- loss detection -----------------------------------------------------------------

    @Test
    fun check_isQuietWhileEverythingHolds() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.FullFocus))
        assertNull(c.check())
    }

    @Test
    fun check_isQuietWhenNothingIsApplied() = runBlocking {
        assertNull(owner().coordinator().check())
    }

    @Test
    fun check_suspendsAnAppAgain_insteadOfEndingTheSession() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.SelectedApps, "com.game"))
        rig.device.suspended.remove("com.game") // uninstalled and installed again before any check saw it
        assertNull(c.check())
        assertTrue("com.game" in rig.device.suspended)
        assertEquals(1, c.status.value.suspendedCount)
    }

    @Test
    fun check_reportsAnAppItCannotSuspendAgain_andKeepsTrying() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.SelectedApps, "com.game"))
        rig.device.suspended.remove("com.game")
        rig.device.refuse = setOf("com.game")
        assertNull(c.check())
        assertEquals(0, c.status.value.suspendedCount)
        assertEquals(1, c.status.value.notRestrictedCount)
        rig.device.refuse = emptySet()
        assertNull(c.check())
        assertEquals(1, c.status.value.suspendedCount)
        assertEquals(0, c.status.value.notRestrictedCount)
    }

    @Test
    fun check_ignoresAnAppThatWasUninstalled() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.SelectedApps, "com.game", "com.mail"))
        rig.device.suspended.remove("com.game")
        rig.apps.apps = appList.filterNot { it.packageName == "com.game" }
        assertNull(c.check())
        assertEquals(1, c.status.value.suspendedCount)
    }

    @Test
    fun check_detectsLostDeviceOwnership() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.FullFocus))
        rig.device.caps = regularCaps
        assertEquals(EndReason.PolicyFailure, c.check())
    }

    @Test
    fun shizuku_fullFocus_suspendsApps_withoutLockTask() = runBlocking {
        val rig = Rig(shizukuCaps, appList)
        val c = rig.coordinator()
        assertEquals(EnforcementResult.Applied, c.apply(plan(FocusMode.FullFocus)))
        assertEquals(setOf("com.game", "com.social", "com.mail"), rig.device.suspended)
        assertEquals(null, rig.device.lockTaskAllowlist)
        assertFalse(c.status.value.lockTaskRequested)
    }

    @Test
    fun shizukuStoppingDuringASession_doesNotEndIt_andComesBackCleanly() = runBlocking {
        val rig = Rig(shizukuCaps, appList)
        val c = rig.coordinator()
        c.apply(plan(FocusMode.FullFocus))
        rig.device.caps = regularCaps.copy(shizuku = ShizukuState.NotRunning)
        assertNull(c.check())
        assertTrue(c.status.value.shizukuStopped)
        assertEquals(setOf("com.game", "com.social", "com.mail"), rig.device.suspended) // still blocked
        rig.device.caps = shizukuCaps
        assertNull(c.check())
        assertFalse(c.status.value.shizukuStopped)
    }

    @Test
    fun sessionEndingWhileShizukuIsStopped_keepsTheJournal_untilShizukuIsBack() = runBlocking {
        val rig = Rig(shizukuCaps, appList)
        val c = rig.coordinator()
        c.apply(plan(FocusMode.FullFocus))
        rig.device.caps = regularCaps.copy(shizuku = ShizukuState.NotRunning)
        rig.device.refuseUnsuspend = rig.device.suspended.toSet() // Shizuku cannot be reached
        rig.device.refuseUninstallUnblock = true
        c.release()
        assertEquals(setOf("com.game", "com.social", "com.mail"), rig.journal.stored!!.suspended)
        rig.device.caps = shizukuCaps
        rig.device.refuseUnsuspend = emptySet()
        rig.device.refuseUninstallUnblock = false
        c.releaseIfNotApplied()
        assertTrue(rig.device.suspended.isEmpty())
        assertNull(rig.journal.stored)
    }

    @Test
    fun selectedApps_areStoppedFirst_thenSuspended() = runBlocking {
        val rig = owner()
        rig.coordinator().apply(plan(FocusMode.SelectedApps, "com.game", "com.mail", "com.home"))
        assertEquals(listOf("stop:com.game,com.mail", "suspend"), rig.device.log)
    }

    @Test
    fun fullFocus_stopsEveryRestrictableApp_neverFocusOrProtectedOnes() = runBlocking {
        val rig = owner()
        rig.coordinator().apply(plan(FocusMode.FullFocus))
        assertEquals("stop:com.game,com.mail,com.social", rig.device.log.first())
        assertEquals("suspend", rig.device.log[1])
    }

    @Test
    fun sessionProtectionIsOnByDefault_atBothDeviceLevels_andInEveryMode() = runBlocking {
        for (caps in listOf(ownerCaps, shizukuCaps)) {
            for (mode in listOf(FocusMode.FullFocus, FocusMode.CallOnly)) {
                val rig = Rig(caps, appList)
                // The production constructor default, not the rig's helper.
                val c = RestrictionCoordinator(rig.device, rig.journal, rig.apps, rig.time, io = Dispatchers.Unconfined)
                assertEquals(EnforcementResult.Applied, c.apply(plan(mode)))
                assertTrue(rig.device.uninstallBlocked)
                assertTrue(c.status.value.uninstallBlocked)
                assertTrue(rig.journal.stored!!.uninstallBlocked)
            }
        }
    }

    @Test
    fun protectionCanStillBeSwitchedOff_nothingIsBlocked() = runBlocking {
        val rig = owner()
        val c = rig.coordinator(blockUninstall = false)
        assertEquals(EnforcementResult.Applied, c.apply(plan(FocusMode.FullFocus)))
        assertFalse(rig.device.uninstallBlocked)
        assertFalse(c.status.value.uninstallBlocked)
        assertFalse(rig.journal.stored!!.uninstallBlocked)
    }

    @Test
    fun protectionThatCouldNotBeConfirmed_isRetriedByTheNextCheck() = runBlocking {
        val rig = owner()
        rig.device.refuseUninstallBlock = true
        val c = rig.coordinator()
        c.apply(plan(FocusMode.FullFocus))
        assertFalse(c.status.value.uninstallBlocked)
        rig.device.refuseUninstallBlock = false
        assertNull(c.check())
        assertTrue(rig.device.uninstallBlocked)
        assertTrue(c.status.value.uninstallBlocked)
    }

    @Test
    fun protectionThatWasLostWhileRunning_isAssertedAgainByTheNextCheck() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.FullFocus))
        assertTrue(c.status.value.uninstallBlocked)
        rig.device.uninstallBlocked = false // the system dropped it
        assertNull(c.check())
        assertTrue(rig.device.uninstallBlocked)
        assertTrue(c.status.value.uninstallBlocked)
    }

    // ---- restart recovery -----------------------------------------------------------------

    /** A session was running (journal says what is held), the phone restarted, and fOCUS has a new process. */
    private fun Rig.heldByTheSystem(vararg packages: String, protection: Boolean = true) {
        device.suspended += packages
        device.uninstallBlocked = protection
        journal.stored = RestrictionJournalEntry(suspended = packages.toSet(), uninstallBlocked = protection)
    }

    private val stoppedShizukuCaps = DeviceCapabilities(DeploymentLevel.Regular, false, false, true, false, ShizukuState.NotRunning)

    @Test
    fun restore_whileShizukuIsStopped_isDeferred_andChangesNothing() = runBlocking {
        val rig = Rig(stoppedShizukuCaps, appList)
        rig.heldByTheSystem("com.game", "com.mail")
        rig.device.unreachable = true
        val c = rig.coordinator()

        assertEquals(EnforcementResult.Deferred, c.restore(plan(FocusMode.SelectedApps, "com.game", "com.mail")))

        assertEquals(setOf("com.game", "com.mail"), rig.device.suspended) // the blocks stay in force
        assertTrue(rig.device.uninstallBlocked)
        assertEquals(RestrictionJournalEntry(setOf("com.game", "com.mail"), uninstallBlocked = true), rig.journal.stored)
        assertTrue(rig.device.log.isEmpty()) // not one suspend/unsuspend call
        assertTrue(c.status.value.recoveryPending)
        assertTrue(c.status.value.shizukuStopped)
    }

    @Test
    fun restore_withAnUnreadableJournal_isDeferred_notFailed() = runBlocking {
        val rig = Rig(stoppedShizukuCaps, appList)
        rig.journal.failLoad = true
        assertEquals(EnforcementResult.Deferred, rig.coordinator().restore(plan(FocusMode.FullFocus)))
    }

    @Test
    fun restore_whenNothingIsHeldAndNothingCanEnforce_failsAsBefore() = runBlocking {
        val rig = Rig(regularCaps, appList)
        assertEquals(EnforcementResult.Failed(EndReason.DeviceUnsupported), rig.coordinator().restore(plan(FocusMode.FullFocus)))
    }

    @Test
    fun restore_onDeviceOwner_worksWithoutShizuku_andReassertsProtection() = runBlocking {
        val rig = owner() // Device Owner; Shizuku was never started after the restart
        rig.heldByTheSystem("com.game", "com.social", "com.mail", protection = false) // protection lost or never confirmed
        val c = rig.coordinator()

        assertEquals(EnforcementResult.Applied, c.restore(plan(FocusMode.FullFocus)))

        assertEquals(setOf("com.game", "com.social", "com.mail"), rig.device.suspended)
        assertTrue(rig.device.uninstallBlocked)
        assertFalse(c.status.value.recoveryPending)
    }

    @Test
    fun restore_afterShizukuIsBack_completesTheRecovery_andReArmsTheProtection() = runBlocking {
        val rig = Rig(stoppedShizukuCaps, appList)
        rig.heldByTheSystem("com.game", "com.mail", protection = false)
        rig.device.unreachable = true
        val c = rig.coordinator()
        assertEquals(EnforcementResult.Deferred, c.restore(plan(FocusMode.SelectedApps, "com.game", "com.mail")))

        rig.device.unreachable = false
        rig.device.caps = shizukuCaps
        assertEquals(EnforcementResult.Applied, c.restore(plan(FocusMode.SelectedApps, "com.game", "com.mail")))

        assertTrue(rig.device.uninstallBlocked)
        assertFalse(c.status.value.recoveryPending)
        assertFalse(c.status.value.shizukuStopped)
        c.armShellTimer(20 * 60_000L)
        assertEquals(setOf("com.game", "com.mail"), rig.device.timerPackages)
    }

    // ---- release must never lose the recovery information ----------------------------------

    @Test
    fun releaseWhileShizukuIsStopped_keepsEverything_andIsReportedAsPending() = runBlocking {
        val rig = Rig(shizukuCaps, appList)
        val c = rig.coordinator()
        c.apply(plan(FocusMode.FullFocus))
        assertFalse(c.hasPendingRelease()) // a running session is not a pending release

        rig.device.unreachable = true
        c.release()

        assertEquals(setOf("com.game", "com.social", "com.mail"), rig.journal.stored!!.suspended)
        assertTrue(rig.journal.stored!!.uninstallBlocked) // protection is not dropped from the record either
        assertTrue(c.hasPendingRelease())
    }

    @Test
    fun pendingRelease_isCompletedWhenShizukuIsBack_andTheJournalIsThenCleared() = runBlocking {
        val rig = Rig(shizukuCaps, appList)
        val c = rig.coordinator()
        c.apply(plan(FocusMode.FullFocus))
        rig.device.unreachable = true
        c.release()

        rig.device.unreachable = false
        c.release()

        assertTrue(rig.device.suspended.isEmpty())
        assertFalse(rig.device.uninstallBlocked)
        assertNull(rig.journal.stored)
        assertFalse(c.hasPendingRelease())
    }

    @Test
    fun release_freesEveryTargetApp_includingOnesTheSystemRefusedAtTheStart_andLateInstalls() = runBlocking {
        val rig = owner()
        rig.device.refuse = setOf("com.mail")
        val c = rig.coordinator()
        c.apply(plan(FocusMode.FullFocus))
        rig.apps.apps = appList + DiscoveredApp("com.new", "New")
        c.check()
        rig.device.refuse = emptySet()

        c.release()

        assertTrue(rig.device.suspended.isEmpty())
        assertNull(rig.journal.stored)
    }

    @Test
    fun aJournalThatCannotBeCleared_isNeverReportedAsClean() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.FullFocus))
        rig.journal.failSave = true // clear() fails
        c.release()
        assertTrue(rig.journal.stored != null) // still there
        rig.journal.failSave = false
        assertTrue(c.hasPendingRelease())
        c.release()
        assertNull(rig.journal.stored)
    }

    @Test
    fun suspendingApps_alsoBlocksUninstall_whenEnabled_andReleaseUndoesIt() = runBlocking {
        val rig = owner()
        val c = rig.coordinator(blockUninstall = true)
        c.apply(plan(FocusMode.FullFocus))
        assertTrue(rig.device.uninstallBlocked)
        assertTrue(c.status.value.uninstallBlocked)
        assertTrue(rig.journal.stored!!.uninstallBlocked)
        c.release()
        assertFalse(rig.device.uninstallBlocked)
        assertNull(rig.journal.stored)
    }

    @Test
    fun uninstallBlockRefused_sessionStillRuns_andStatusSaysSo() = runBlocking {
        val rig = owner()
        rig.device.refuseUninstallBlock = true
        val c = rig.coordinator(blockUninstall = true)
        assertEquals(EnforcementResult.Applied, c.apply(plan(FocusMode.FullFocus)))
        assertFalse(c.status.value.uninstallBlocked)
    }

    @Test
    fun uninstallBlockThatCannotBeUndone_keepsTheJournal_untilItCan() = runBlocking {
        val rig = owner()
        val c = rig.coordinator(blockUninstall = true)
        c.apply(plan(FocusMode.FullFocus))
        rig.device.refuseUninstallUnblock = true
        c.release()
        assertTrue(rig.journal.stored!!.uninstallBlocked)
        rig.device.refuseUninstallUnblock = false
        c.releaseIfNotApplied()
        assertFalse(rig.device.uninstallBlocked)
        assertNull(rig.journal.stored)
    }

    @Test
    fun check_restrictsAppsInstalledDuringFullFocus() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.FullFocus))
        rig.apps.apps = appList + DiscoveredApp("com.new", "New")
        assertNull(c.check())
        assertTrue("com.new" in rig.device.suspended)
        assertTrue("com.new" in rig.journal.stored!!.suspended)
        assertEquals(4, c.status.value.suspendedCount)
    }

    @Test
    fun check_blocksAChosenAppAgain_whenItIsReinstalledLater() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.SelectedApps, "com.game", "com.mail"))
        rig.device.suspended.remove("com.game")
        rig.apps.apps = appList.filterNot { it.packageName == "com.game" }
        assertNull(c.check()) // uninstalled
        rig.apps.apps = appList
        assertNull(c.check()) // installed again
        assertTrue("com.game" in rig.device.suspended)
        assertEquals(2, c.status.value.suspendedCount)
    }

    @Test
    fun restore_selectedApps_allUninstalled_keepsTheSession_andBlocksThemWhenBack() = runBlocking {
        val rig = owner()
        rig.apps.apps = appList.filterNot { it.packageName == "com.game" }
        val c = rig.coordinator()
        assertEquals(EnforcementResult.Applied, c.restore(plan(FocusMode.SelectedApps, "com.game")))
        rig.apps.apps = appList
        assertNull(c.check())
        assertTrue("com.game" in rig.device.suspended)
    }

    @Test
    fun lockTask_alsoAllowsEssentialAppsWithoutALauncherIcon() = runBlocking {
        val rig = owner()
        rig.apps.essential = setOf("com.vendor.home")
        rig.coordinator().apply(plan(FocusMode.FullFocus))
        assertEquals(setOf("com.focus.app", "com.home", "com.vendor.home"), rig.device.lockTaskAllowlist)
    }

    @Test
    fun lockTask_staysOff_whenEssentialAppsCannotBeFound() = runBlocking {
        val rig = owner()
        rig.apps.failEssential = true
        val c = rig.coordinator()
        assertEquals(EnforcementResult.Applied, c.apply(plan(FocusMode.FullFocus)))
        assertEquals(null, rig.device.lockTaskAllowlist)
        assertFalse(c.status.value.lockTaskRequested)
    }

    @Test
    fun check_doesNotAddAppsDuringSelectedApps() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.SelectedApps, "com.game"))
        rig.apps.apps = appList + DiscoveredApp("com.new", "New")
        c.check()
        assertEquals(setOf("com.game"), rig.device.suspended)
    }

    @Test
    fun check_regularCallOnly_detectsDoNotDisturbTurnedOff_afterTheGracePeriod() = runBlocking {
        val rig = regular()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.CallOnly))
        rig.device.userChangedDnd = true
        assertNull(c.check()) // Do Not Disturb changes land asynchronously: not read back as lost right away
        rig.time.advance(10_000L)
        assertEquals(EndReason.EnforcementLost, c.check())
    }

    @Test
    fun check_regularCallOnly_detectsWithdrawnAccess() = runBlocking {
        val rig = regular()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.CallOnly))
        rig.device.caps = regularCaps.copy(notificationControlGranted = false)
        assertEquals(EndReason.PermissionLost, c.check())
    }

    @Test
    fun check_deviceOwnerCallOnly_doesNotEndTheSessionWhenDoNotDisturbChanges() = runBlocking {
        val rig = owner()
        rig.device.caps = ownerCaps.copy(notificationControlGranted = true)
        val c = rig.coordinator()
        c.apply(plan(FocusMode.CallOnly))
        rig.device.userChangedDnd = true
        rig.time.advance(10_000L)
        assertNull(c.check()) // suspension is the enforcement; Do Not Disturb is extra
    }

    // ---- management ---------------------------------------------------------------------

    @Test
    fun relinquish_isRefusedWhileRestrictionsAreApplied() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.FullFocus))
        assertFalse(c.relinquishDeviceOwner())
        assertFalse(rig.device.ownershipCleared)
        assertEquals(3, rig.device.suspended.size)
    }

    @Test
    fun relinquish_cleansUpFirst_thenGivesUpOwnership() = runBlocking {
        val rig = owner()
        // Leftovers from a crashed process: on record in the journal, still suspended.
        rig.device.suspended += "com.game"
        rig.journal.stored = RestrictionJournalEntry(setOf("com.game"))
        val c = rig.coordinator()
        assertTrue(c.relinquishDeviceOwner())
        assertTrue(rig.device.suspended.isEmpty())
        assertTrue(rig.device.ownershipCleared)
    }

    @Test
    fun relinquish_isRefusedIfCleanupFails() = runBlocking {
        val rig = owner()
        rig.device.suspended += "com.game"
        rig.device.refuseUnsuspend = setOf("com.game")
        rig.journal.stored = RestrictionJournalEntry(setOf("com.game"))
        assertFalse(rig.coordinator().relinquishDeviceOwner())
        assertFalse(rig.device.ownershipCleared)
    }

    @Test
    fun capability_followsTheDevice() = runBlocking {
        val rig = regular()
        val c = rig.coordinator()
        assertTrue(c.capability(FocusMode.FullFocus) is com.focus.app.domain.Capability.Unavailable)
        rig.device.caps = ownerCaps
        assertEquals(com.focus.app.domain.Capability.Available, c.capability(FocusMode.FullFocus))
    }

    // ---- Phase 2 ------------------------------------------------------------------------

    @Test
    fun preExistingSuspension_survivesRelease() = runBlocking {
        val rig = owner()
        rig.device.suspended += "com.game"
        val c = rig.coordinator()
        c.apply(plan(FocusMode.SelectedApps, "com.game", "com.mail"))
        assertEquals(setOf("com.mail"), rig.journal.stored!!.suspended)
        c.release()
        assertEquals(setOf("com.game"), rig.device.suspended)
    }

    @Test
    fun appThatBecomesProtected_isFreedDuringTheSession() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.SelectedApps, "com.game", "com.mail"))
        rig.apps.apps = appList.map { if (it.packageName == "com.mail") it.copy(protection = ProtectionReason.Launcher) else it }
        c.check()
        assertEquals(setOf("com.game"), rig.device.suspended)
        assertEquals(setOf("com.game"), rig.journal.stored!!.suspended)
    }

    @Test
    fun protectionToggle_offByDefault_andLockedDuringSession() = runBlocking {
        val rig = owner()
        val setting = object : ProtectionSetting { override var enabled = false }
        val c = RestrictionCoordinator(
            rig.device, rig.journal, rig.apps, rig.time, io = Dispatchers.Unconfined, protectionSetting = setting,
        )
        c.apply(plan(FocusMode.SelectedApps, "com.game"))
        assertEquals(false, rig.device.uninstallBlocked)
        c.sessionProtection = true
        assertEquals(false, setting.enabled)
    }

    @Test
    fun release_thatOnlyLooksSuccessful_keepsTheJournal() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.SelectedApps, "com.game", "com.mail"))
        rig.device.ignoreUnsuspend = setOf("com.mail")
        c.release()
        assertEquals(setOf("com.mail"), rig.journal.stored!!.suspended)
    }

    @Test
    fun protectedAppThatCannotBeFreed_isReportedAndKept() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.SelectedApps, "com.game", "com.mail"))
        rig.device.refuseUnsuspend = setOf("com.mail")
        rig.apps.apps = appList.map { if (it.packageName == "com.mail") it.copy(protection = ProtectionReason.Keyboard) else it }
        c.check()
        assertEquals(1, c.status.value.protectedStillBlocked)
        assertTrue("com.mail" in rig.journal.stored!!.suspended)
    }

    // ---- Phase 3: unknown states are never reported as released or running ----------------

    @Test
    fun unreadableStateKeepsTheJournalOnRelease() = runBlocking {
        val rig = shizuku()
        val engine = rig.coordinator()
        engine.apply(plan(FocusMode.FullFocus))
        rig.device.unreadable = rig.device.suspended.toSet()
        engine.release()
        assertEquals(rig.device.unreadable, rig.journal.load()?.suspended)
        rig.device.unreadable = emptySet()
        engine.release()
        assertNull(rig.journal.load())
    }

    @Test
    fun timerThatCannotBeCheckedShowsUnknownAndIsNotRestarted() = runBlocking {
        val rig = shizuku()
        val engine = rig.coordinator()
        engine.apply(plan(FocusMode.FullFocus))
        engine.armShellTimer(60_000)
        rig.device.timerStatusUnknown = true
        engine.check()
        assertTrue(engine.status.value.shellTimerUnknown)
        assertFalse(engine.status.value.shellTimer)
        assertEquals(1, rig.device.timerStarts)
    }

    // ---- Do Not Disturb: only fOCUS's own changes are undone ------------------------------

    @Test
    fun dnd_policyChangedByThePerson_isKept_evenThoughTheFilterIsUnchanged() = runBlocking {
        val rig = regular()
        val original = rig.device.interruption
        val c = rig.coordinator()
        c.apply(plan(FocusMode.CallOnly))
        rig.device.interruption = rig.device.interruption.copy(messageSenders = 2)
        c.release()
        assertEquals(original.copy(messageSenders = 2), rig.device.interruption)
        assertNull(rig.journal.stored)
    }

    @Test
    fun dnd_filterChangedByThePerson_isKept() = runBlocking {
        val rig = regular()
        val original = rig.device.interruption
        val c = rig.coordinator()
        c.apply(plan(FocusMode.CallOnly))
        rig.device.interruption = rig.device.interruption.copy(filter = 3)
        c.release()
        assertEquals(original.copy(filter = 3), rig.device.interruption)
    }

    @Test
    fun dnd_whatTheSystemReallyApplied_isRecorded_andUndone() = runBlocking {
        val rig = regular()
        rig.device.normalisedBits = 64
        val original = rig.device.interruption
        val c = rig.coordinator()
        c.apply(plan(FocusMode.CallOnly))
        assertEquals(64, rig.journal.stored!!.interruptionApplied!!.categories)
        c.release()
        assertEquals(original, rig.device.interruption)
    }

    @Test
    fun dnd_accessWithdrawnBeforeRelease_keepsTheRecord_andRestoresLater() = runBlocking {
        val rig = regular()
        val original = rig.device.interruption
        val c = rig.coordinator()
        c.apply(plan(FocusMode.CallOnly))
        rig.device.dndGranted = false
        c.release()
        assertEquals(original, rig.journal.stored!!.interruption)
        assertEquals(PRIORITY, rig.journal.stored!!.interruptionApplied!!.filter)
        rig.device.dndGranted = true
        c.release()
        assertEquals(original, rig.device.interruption)
        assertNull(rig.journal.stored)
    }

    @Test
    fun dnd_unreadableState_changesNothing() = runBlocking {
        val rig = regular()
        rig.device.throwOnReadInterruption = true
        assertEquals(EnforcementResult.Failed(EndReason.PermissionLost), rig.coordinator().apply(plan(FocusMode.CallOnly)))
        assertEquals(0, rig.device.silenceCalls)
        assertNull(rig.journal.stored)
    }

    @Test
    fun dnd_restartWhileStillSilent_writesNothing() = runBlocking {
        val rig = regular()
        rig.coordinator().apply(plan(FocusMode.CallOnly))
        rig.device.interruption = rig.device.interruption.copy(messageSenders = 2)
        val next = rig.coordinator()
        assertEquals(EnforcementResult.Applied, next.restore(plan(FocusMode.CallOnly)))
        assertEquals(1, rig.device.silenceCalls)
        assertEquals(2, rig.device.interruption.messageSenders)
        assertTrue(next.status.value.notificationsSilenced)
    }

    @Test
    fun dnd_restartAfterThePersonTurnedItOff_doesNotTurnItOnAgain() = runBlocking {
        val rig = regular()
        rig.coordinator().apply(plan(FocusMode.CallOnly))
        rig.device.interruption = rig.device.interruption.copy(filter = 1, messageSenders = 2)
        val result = rig.coordinator().restore(plan(FocusMode.CallOnly))
        assertEquals(EnforcementResult.Failed(EndReason.EnforcementLost), result)
        assertEquals(1, rig.device.silenceCalls)
        assertEquals(1, rig.device.interruption.filter)
        assertEquals(2, rig.device.interruption.messageSenders)
    }

    @Test
    fun dnd_restartAfterACrashBeforeSilencing_silencesNow() = runBlocking {
        val rig = regular()
        val original = rig.device.interruption
        rig.journal.stored = RestrictionJournalEntry(interruption = original, interruptionApplied = original.copy(filter = PRIORITY))
        assertEquals(EnforcementResult.Applied, rig.coordinator().restore(plan(FocusMode.CallOnly)))
        assertEquals(1, rig.device.silenceCalls)
    }

    @Test
    fun dnd_ownRule_isSwitchedOnAgainAfterARestart() = runBlocking {
        val rig = regular()
        rig.device.silencingIsOwnRule = true
        rig.coordinator().apply(plan(FocusMode.CallOnly))
        rig.device.interruption = rig.device.interruption.copy(filter = 1)
        assertEquals(EnforcementResult.Applied, rig.coordinator().restore(plan(FocusMode.CallOnly)))
        assertEquals(2, rig.device.silenceCalls)
    }

    @Test
    fun dnd_ownRule_isSwitchedOffEvenIfTheRecordIsUnreadable() = runBlocking {
        val rig = regular()
        rig.device.silencingIsOwnRule = true
        val c = rig.coordinator()
        c.apply(plan(FocusMode.CallOnly))
        rig.journal.failLoad = true
        c.release()
        assertFalse(rig.device.silenced)
        assertEquals(1, rig.device.ownSilenceReleases)
    }

    @Test
    fun dnd_deviceOwner_statusStopsClaimingSilenceWhenAccessIsWithdrawn() = runBlocking {
        val rig = owner()
        rig.device.caps = ownerCaps.copy(notificationControlGranted = true)
        val c = rig.coordinator()
        c.apply(plan(FocusMode.CallOnly))
        assertTrue(c.status.value.notificationsSilenced)
        rig.device.caps = ownerCaps.copy(notificationControlGranted = false)
        rig.time.advance(10_000L)
        assertNull(c.check())
        assertFalse(c.status.value.notificationsSilenced)
    }

    // ---- role changes while a session runs ------------------------------------------------

    @Test
    fun roleChange_lockTaskAllowlistFollowsANewEssentialApp() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.FullFocus))
        assertFalse("com.newdialer" in rig.device.lockTaskAllowlist!!)
        rig.apps.essential = setOf("com.newdialer")
        c.check()
        assertTrue("com.newdialer" in rig.device.lockTaskAllowlist!!)
    }

    @Test
    fun roleChange_anAppThatStopsBeingProtectedIsBlockedAgain() = runBlocking {
        val rig = owner()
        val c = rig.coordinator()
        c.apply(plan(FocusMode.SelectedApps, "com.game", "com.mail"))
        rig.apps.apps = appList.map { if (it.packageName == "com.mail") it.copy(protection = ProtectionReason.Phone) else it }
        c.check()
        assertEquals(setOf("com.game"), rig.device.suspended)
        rig.apps.apps = appList
        c.check()
        assertEquals(setOf("com.game", "com.mail"), rig.device.suspended)
    }
}
