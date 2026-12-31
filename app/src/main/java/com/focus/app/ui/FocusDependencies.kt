package com.focus.app.ui

import com.focus.app.domain.AppIconSource
import com.focus.app.domain.AppKiller
import com.focus.app.domain.KillSettingsRepository
import com.focus.app.domain.ScreenOffKillControl
import com.focus.app.domain.AppearanceRepository
import com.focus.app.domain.AppSelectionRepository
import com.focus.app.domain.DeviceManagement
import com.focus.app.domain.InstalledAppsSource
import com.focus.app.domain.LockTaskSignal
import com.focus.app.domain.OnboardingRepository
import com.focus.app.domain.RecoveryController
import com.focus.app.domain.ScreenTimeSource
import com.focus.app.domain.SessionController
import com.focus.app.domain.SessionHistoryRepository

/**
 * Everything the UI needs from outside, as `domain` interfaces only. Built once by the
 * composition root ([com.focus.app.FocusApplication]); the UI never sees `data`,
 * `device` or `session` classes.
 */
class FocusDependencies(
    val onboarding: OnboardingRepository,
    val sessions: SessionController,
    val sessionHistory: SessionHistoryRepository,
    val installedApps: InstalledAppsSource,
    val appIcons: AppIconSource,
    val appSelection: AppSelectionRepository,
    /** Apps that are never restricted, by the person's choice. */
    val alwaysAllowed: AppSelectionRepository,
    val management: DeviceManagement,
    val secondSpace: com.focus.app.domain.SecondSpace,
    val profiles: com.focus.app.domain.Profiles,
    val profileApps: com.focus.app.domain.ProfileApps,
    val profileSwitching: com.focus.app.domain.ProfileSwitching,
    val shortcuts: com.focus.app.domain.ProfileShortcuts,
    val oem: com.focus.app.domain.OemIntegration,
    val lockTask: LockTaskSignal,
    val recovery: RecoveryController,
    val appearance: AppearanceRepository,
    val screenTime: ScreenTimeSource,
    val killer: AppKiller,
    val dailyLimit: com.focus.app.domain.DailyLimit,
    val webFilter: com.focus.app.domain.WebFilter,
    val autoTasks: com.focus.app.domain.AutoTasks,
    val reels: com.focus.app.domain.ReelsBlocker,
    val appManagement: com.focus.app.domain.AppManagement,
    val killSettings: KillSettingsRepository,
    val screenOffKill: ScreenOffKillControl,
)
