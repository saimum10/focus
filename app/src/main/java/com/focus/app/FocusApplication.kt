package com.focus.app

import com.focus.app.domain.ProtectionSetting
import android.app.Application
import com.focus.app.data.DataStoreAppSelectionRepository
import com.focus.app.data.DataStoreAppearanceRepository
import com.focus.app.data.DataStoreAuditLog
import com.focus.app.data.DataStoreKillRepository
import com.focus.app.data.DataStoreOnboardingRepository
import com.focus.app.data.DataStoreRecoveryRepository
import com.focus.app.data.DataStoreRestrictionJournal
import com.focus.app.data.DataStoreSessionStore
import com.focus.app.data.room.FocusDatabase
import com.focus.app.data.room.RoomScheduleRepository
import com.focus.app.data.room.RoomSessionHistoryRepository
import com.focus.app.device.AlarmWakeScheduler
import com.focus.app.device.AndroidTimeSource
import com.focus.app.device.AndroidDeviceControl
import com.focus.app.device.AndroidKillDevice
import com.focus.app.device.AndroidScreenOffKillControl
import com.focus.app.device.PackageAppIconSource
import com.focus.app.device.PackageInstalledAppsSource
import com.focus.app.device.UsageStatsScreenTimeSource
import com.focus.app.device.WorkManagerWakeScheduler
import com.focus.app.domain.AppKillerHolder
import com.focus.app.domain.MutableLockTaskSignal
import com.focus.app.domain.RecoveryController
import com.focus.app.domain.SessionController
import com.focus.app.domain.SessionControllerHolder
import com.focus.app.domain.SessionState
import com.focus.app.domain.allowsNewSession
import com.focus.app.recovery.Pbkdf2PinHasher
import com.focus.app.recovery.RecoveryService
import com.focus.app.session.CompositeWakeScheduler
import com.focus.app.session.KillEngine
import com.focus.app.session.RestrictionCoordinator
import com.focus.app.session.SessionEngine
import com.focus.app.ui.FocusDependencies
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Composition root: the only place that picks concrete `data`/`device`/`session`
 * implementations. The UI receives `domain` interfaces and never imports the
 * implementations. Manual wiring on purpose: a handful of dependencies do not justify a
 * DI framework.
 */
class FocusApplication : Application(), SessionControllerHolder, AppKillerHolder, com.focus.app.domain.LimitHolder,
    com.focus.app.domain.WebFilterHolder,
    com.focus.app.domain.AutoHolder {
    override val autoTasks by lazy {
        com.focus.app.domain.AutoTasks(com.focus.app.device.AndroidAutoPlatform(this) { task ->
            when (task.action) {
                com.focus.app.domain.AutoAction.KillAll -> appKiller.killNow()
                com.focus.app.domain.AutoAction.StartFocus -> sessionController.start(
                    com.focus.app.domain.SessionPlan(com.focus.app.domain.FocusMode.FullFocus, emptySet(), task.minutes),
                ) == com.focus.app.domain.StartResult.Started
                com.focus.app.domain.AutoAction.BlockReels -> com.focus.app.device.AndroidReelsBlocker(this).let {
                    it.serviceEnabled() && it.start(com.focus.app.domain.ReelsPlatform.entries.toSet(), task.minutes)
                }
            }
        })
    }

    private val limitPlatform by lazy { com.focus.app.device.AndroidLimitPlatform(this, deviceControl) }
    override val dailyLimit: com.focus.app.domain.DailyLimit by lazy {
        com.focus.app.session.LimitEngine(installedApps, limitPlatform, restrictions)
    }

    private val webPlatform by lazy { com.focus.app.device.AndroidWebPlatform(this, deviceControl) }
    private val webEngine by lazy {
        com.focus.app.session.WebFilterEngine(
            installedApps, webPlatform, restrictions, verifyPin = { recoveryController.verifyPin(it) },
        )
    }
    override val webFilter: com.focus.app.domain.WebFilter get() = webEngine

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val database: FocusDatabase by lazy { FocusDatabase.create(this) }
    private val sessionHistory by lazy { RoomSessionHistoryRepository(database.historyDao()) }
    private val lockTaskSignal = MutableLockTaskSignal()
    private val alwaysAllowed by lazy { DataStoreAppSelectionRepository.alwaysAllowed(this) }
    private val installedApps by lazy {
        PackageInstalledAppsSource(this) { alwaysAllowed.selectedPackages.first() }
    }

    private val deviceControl by lazy { AndroidDeviceControl(this, lockTaskSignal) }
    private val killRepository by lazy { DataStoreKillRepository(this) }
    private val screenOffKill by lazy { AndroidScreenOffKillControl(this) }

    override val appKiller: KillEngine by lazy {
        KillEngine(
            apps = installedApps,
            device = AndroidKillDevice(this, deviceControl),
            settings = killRepository,
            journal = killRepository,
            guard = restrictions,
            scope = applicationScope,
        )
    }

    fun startLimit() = com.focus.app.device.LimitService.start(this)

    /** After a restart or update: release what a broken run left and restart the screen-off watcher. */
    override suspend fun restoreKill(): Boolean {
        appKiller.recover()
        if (limitPlatform.load().next.any { it > 0 } || limitPlatform.owned().isNotEmpty()) {
            com.focus.app.device.LimitService.start(this)
        }
        return screenOffKill.sync(killRepository.settings.first().autoOnScreenOff)
    }

    /** Applies and removes the real restrictions; also what the UI asks about device capabilities. */
    private val restrictions: RestrictionCoordinator by lazy {
        RestrictionCoordinator(
            device = deviceControl,
            journal = DataStoreRestrictionJournal(this),
            protectionSetting = object : ProtectionSetting {
                private val prefs get() = getSharedPreferences("protection", MODE_PRIVATE)
                override var enabled: Boolean
                    get() = prefs.getBoolean("enabled", false)
                    set(value) = prefs.edit().putBoolean("enabled", value).apply()
            },
            apps = installedApps,
            time = AndroidTimeSource(this),
            // Device Owner is not given up while the daily limit still holds apps.
            beforeRelinquish = { appKiller.recover() && limitPlatform.owned().isEmpty() && webEngine.releaseAll() &&
                dependencies.appManagement.let { manager ->
                    manager.removed().filter { it.method == com.focus.app.domain.RemoveMethod.OwnerDisable }
                        .map { manager.restore(it) }.all { it }
                } },
            otherOwned = { limitPlatform.owned() + webPlatform.ownedBrowsers() },
        )
    }

    /** Shared with the WorkManager worker through [SessionControllerHolder]. */
    override val sessionController: SessionController by lazy {
        SessionEngine(
            store = DataStoreSessionStore(this),
            history = sessionHistory,
            scheduleRepository = RoomScheduleRepository(database.scheduleDao()),
            enforcer = restrictions,
            time = AndroidTimeSource(this),
            waker = CompositeWakeScheduler(listOf(WorkManagerWakeScheduler(this), AlarmWakeScheduler(this))),
            timerScope = applicationScope,
        )
    }

    /** Trusted-person recovery. Talks to the session only through [SessionController]. */
    private val recoveryController: RecoveryController by lazy {
        RecoveryService(
            repository = DataStoreRecoveryRepository(this),
            hasher = Pbkdf2PinHasher(),
            audit = DataStoreAuditLog(this),
            sessions = sessionController,
            time = AndroidTimeSource(this),
            otherLock = { webPlatform.load().lock.remaining(webPlatform.now()) > 0 },
        )
    }

    private val secondSpace by lazy { com.focus.app.device.AndroidSecondSpace(this) }

    private val profileShortcuts by lazy {
        com.focus.app.session.ProfileShortcutService(
            com.focus.app.device.AndroidShortcuts(this, com.focus.app.ui.profiles.ProfileShortcutActivity::class.java),
        )
    }

    private val oem by lazy { com.focus.app.device.OplusMultiAppCompat(this, deviceControl.gateway) }

    private val profiles by lazy {
        com.focus.app.session.ProfileManager(
            platform = com.focus.app.device.AndroidProfiles(this, deviceControl.gateway, secondSpace, oem),
            store = com.focus.app.data.DataStoreCreatedProfiles(this),
            sessionIdle = { sessionController.state.value.allowsNewSession },
            onRemoved = { profileShortcuts.disableFor(it) },
        )
    }

    private val profileSwitcher by lazy {
        com.focus.app.session.ProfileSwitcher(
            profiles = profiles,
            platform = com.focus.app.device.AndroidSwitch(this, deviceControl.gateway, secondSpace),
            sessionIdle = { sessionController.state.value.allowsNewSession },
            limitReached = { dailyLimit.tick().blocked },
        )
    }

    val dependencies: FocusDependencies by lazy {
        FocusDependencies(
            onboarding = DataStoreOnboardingRepository(this),
            sessions = sessionController,
            sessionHistory = sessionHistory,
            installedApps = installedApps,
            appIcons = PackageAppIconSource(this),
            appSelection = DataStoreAppSelectionRepository(this),
            alwaysAllowed = alwaysAllowed,
            management = restrictions,
            secondSpace = secondSpace,
            profiles = profiles,
            profileApps = com.focus.app.device.AndroidProfileApps(
                this,
                sessionIdle = { sessionController.state.value.allowsNewSession },
                limitReached = { dailyLimit.tick().blocked },
                oem = oem,
            ),
            oem = oem,
            profileSwitching = profileSwitcher,
            shortcuts = profileShortcuts,
            lockTask = lockTaskSignal,
            recovery = recoveryController,
            appearance = DataStoreAppearanceRepository(this),
            screenTime = UsageStatsScreenTimeSource(this),
            killer = appKiller,
            dailyLimit = dailyLimit,
            webFilter = webFilter,
            autoTasks = autoTasks,
            reels = com.focus.app.device.AndroidReelsBlocker(this),
            appManagement = com.focus.app.session.AppManager(
                installedApps,
                com.focus.app.device.AndroidPackageOps(this, deviceControl),
                com.focus.app.data.DataStoreRemovedApps(this),
                AndroidKillDevice(this, deviceControl),
                killRepository,
                restrictions,
            ),
            killSettings = killRepository,
            screenOffKill = screenOffKill,
        )
    }

    override fun onCreate() {
        super.onCreate()
        com.focus.app.device.ProfileAgentService.affiliate(this)
        com.focus.app.device.ReturnToMain.refresh(this)
        // Restore a stored session (process death, restart) as soon as the process exists.
        applicationScope.launch {
            // Before the session: an app a broken Kill left suspended must not look like the person's own.
            // Its own try, so a failure here never skips the session restore.
            try {
                restoreKill()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
            // An uncaught error here would end the process on every launch (a crash loop, on an
            // app that must never leave the device unusable). The next foreground reconcile
            // retries, and the engine never shows a session as running that it could not confirm.
            try {
                sessionController.reconcile()
                // No session running after that: undo anything an earlier process left behind
                // (a crash, a restart, a release that failed). A running session re-applied its own.
                autoTasks.tick()
                val state = sessionController.state.value
                // Unreadable state may be a running session: the engine decides then, not this cleanup.
                if (state !is SessionState.Active && state !is SessionState.RecoveryPending &&
                    !sessionController.recovery.value.stateUnreadable
                ) {
                    restrictions.releaseIfNotApplied()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
        applicationScope.launch {
            sessionController.state.collect { com.focus.app.device.FocusWidget.update(this@FocusApplication) }
        }
        // No user switching while a session runs. Followed from the stored state, so a restart keeps
        // the lock and an ended session lifts it. State not read yet, or unreadable, changes nothing.
        applicationScope.launch {
            sessionController.state.collect { state ->
                if (state != SessionState.Restoring && !sessionController.recovery.value.stateUnreadable) {
                    secondSpace.lockSwitching(!state.allowsNewSession)
                }
            }
        }
        // Separate from the session restore: the DNS check needs the network and must not delay it.
        applicationScope.launch {
            try {
                webFilter.reconcile()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
        // Shizuku (or Device Owner, Do Not Disturb, an installed app) changed. One reconcile covers every case:
        // - a session is running but could not be re-established after a restart (Shizuku was not started yet):
        //   it is restored now, protection and the shell timer come back, and the recovery is complete;
        // - a session ended while Shizuku was stopped, which left apps blocked and the journal open: the
        //   release is finished now (the engine keeps the journal until every undo was confirmed).
        // Bursts of events (several package changes at once) are merged, and nothing here may end the process.
        applicationScope.launch {
            try {
                restrictions.deviceChanges().conflate().collect {
                    try {
                        sessionController.reconcile()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                    }
                    delay(DEVICE_CHANGE_PAUSE_MILLIS)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    private companion object {
        const val DEVICE_CHANGE_PAUSE_MILLIS = 500L
    }
}
