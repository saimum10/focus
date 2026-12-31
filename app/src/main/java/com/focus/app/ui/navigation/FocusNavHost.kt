package com.focus.app.ui.navigation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import com.focus.app.R
import com.focus.app.domain.AllowedCandidatesSource
import com.focus.app.domain.Appearance
import com.focus.app.domain.DeviceCapabilities
import com.focus.app.domain.FocusMode
import com.focus.app.domain.ModeSupport
import com.focus.app.domain.RecoveryController
import com.focus.app.domain.RecoveryStatus
import com.focus.app.domain.RestrictionStatus
import com.focus.app.domain.ScreenTimeReading
import com.focus.app.domain.ScreenTimeSource
import com.focus.app.domain.SessionState
import com.focus.app.domain.allowsNewSession
import com.focus.app.ui.FocusDependencies
import com.focus.app.ui.active.ActiveSessionScreen
import com.focus.app.ui.apps.AppSelectionScreen
import com.focus.app.ui.apps.AppSelectionViewModel
import com.focus.app.ui.components.FocusScreen
import com.focus.app.ui.components.Hairline
import com.focus.app.ui.components.NavRow
import com.focus.app.ui.components.NoteText
import com.focus.app.ui.components.SectionCard
import com.focus.app.ui.confirm.ConfirmScreen
import com.focus.app.ui.device.AppManagerScreen
import com.focus.app.ui.device.HealthScreen
import com.focus.app.ui.device.LimitScreen
import com.focus.app.ui.device.LimitStatusRow
import com.focus.app.ui.device.ReelsScreen
import com.focus.app.ui.device.ReelsStatusRow
import com.focus.app.ui.device.WebEntry
import com.focus.app.ui.device.WebFilterScreen
import com.focus.app.ui.device.WebStatusRow
import com.focus.app.ui.duration.DurationScreen
import com.focus.app.ui.emergency.EmergencyScreen
import com.focus.app.ui.format.rememberNowMillis
import com.focus.app.ui.guide.PermissionGuideScreen
import com.focus.app.ui.history.HistoryScreen
import com.focus.app.ui.home.DashboardSection
import com.focus.app.ui.home.DeviceTabScreen
import com.focus.app.ui.home.FocusTabScreen
import com.focus.app.ui.home.HomeScreen
import com.focus.app.ui.kill.KillCard
import com.focus.app.ui.kill.KillSettingsScreen
import com.focus.app.ui.mode.ModeScreen
import com.focus.app.ui.onboarding.OnboardingScreen
import com.focus.app.ui.profiles.ProfilesScreen
import com.focus.app.ui.recovery.AuditScreen
import com.focus.app.ui.recovery.RecoveryScreen
import com.focus.app.ui.recovery.RecoveryStatusScreen
import com.focus.app.ui.recovery.TrustedPersonScreen
import com.focus.app.ui.schedule.ScheduleScreen
import com.focus.app.ui.settings.AppearanceScreen
import com.focus.app.ui.settings.SettingsScreen
import com.focus.app.ui.state.AppViewModel
import com.focus.app.ui.state.AuditViewModel
import com.focus.app.ui.state.ConfirmViewModel
import com.focus.app.ui.state.HistoryViewModel
import com.focus.app.ui.state.RecoveryViewModel
import com.focus.app.ui.state.SessionDraftViewModel
import com.focus.app.ui.state.StatsViewModel
import com.focus.app.ui.state.TrustedPersonViewModel
import com.focus.app.ui.stats.StatsScreen
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Route names. New-session flow:
 * home -> mode -> (apps | schedule | duration) -> confirm.
 */
object FocusRoutes {
    const val ONBOARDING = "onboarding"
    const val HOME = "home"
    const val FOCUS = "focus"
    const val DEVICE = "device"
    const val KILL_SETTINGS = "kill_settings"
    const val MODE = "mode"
    const val APPS = "apps"
    const val ALLOWED = "allowed"
    const val DURATION = "duration"
    const val SCHEDULE = "schedule"
    const val CONFIRM = "confirm"
    const val ACTIVE = "active"
    const val SETTINGS = "settings"
    const val APPEARANCE = "appearance"
    const val GUIDE = "guide"
    const val HISTORY = "history"
    const val STATS = "stats"
    const val EMERGENCY = "emergency"
    const val RECOVERY = "recovery"
    const val STATUS = "recovery_status"
    const val TRUSTED = "trusted"
    const val AUDIT = "audit"
}

/**
 * The trusted-person status, read again every time the screen comes back to the foreground
 * (for example after setting someone up). Null until the first answer.
 */
@Composable
private fun rememberRecoveryStatus(recovery: RecoveryController): State<RecoveryStatus?> {
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        tick++
        onPauseOrDispose { }
    }
    return produceState<RecoveryStatus?>(initialValue = null, tick) { value = recovery.status() }
}

private const val TRANSITION_MS = 300

/** Read again on every return, since provisioning and permissions change outside the app. */
@Composable
private fun rememberCapabilities(
    dependencies: FocusDependencies,
    state: SessionState,
    status: RestrictionStatus,
): State<DeviceCapabilities?> {
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        resumes++
        onPauseOrDispose {}
    }
    // Binder and PackageManager calls stay off the main thread.
    return produceState<DeviceCapabilities?>(null, resumes, state, status) {
        value = withContext(Dispatchers.IO) { dependencies.management.capabilities() }
    }
}

/** Re-read on every return (the permission is granted outside the app) and once a minute. */
@Composable
private fun rememberScreenTime(source: ScreenTimeSource): State<ScreenTimeReading?> {
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        resumes++
        onPauseOrDispose {}
    }
    val minute by rememberNowMillis(60_000L)
    return produceState<ScreenTimeReading?>(null, resumes, minute) { value = source.today() }
}

/** Whether a session could be ended early right now: null while unknown. */
private fun RecoveryStatus?.canEndEarly(): Boolean? = when (this) {
    null -> null
    RecoveryStatus.Unreadable, RecoveryStatus.NotSetUp -> false
    is RecoveryStatus.SetUp -> hasPin
}

private fun routeAfterMode(mode: FocusMode?): String? = when (mode) {
    FocusMode.SelectedApps -> FocusRoutes.APPS
    FocusMode.ScheduledFocus -> FocusRoutes.SCHEDULE
    FocusMode.FullFocus, FocusMode.CallOnly -> FocusRoutes.DURATION
    null -> null
}

@Composable
fun FocusNavHost(
    appViewModel: AppViewModel,
    draftViewModel: SessionDraftViewModel,
    dependencies: FocusDependencies,
    navController: NavHostController,
    modifier: Modifier = Modifier,
) {
    val back: () -> Unit = { navController.popBackStack() }
    val scope = rememberCoroutineScope()
    val tabRoutes = remember { Tab.entries.map { it.route }.toSet() }
    // Opens the Focus tab at its root and pushes [route] on it.
    val openInFocus: (String) -> Unit = { route ->
        navController.openTab(FocusRoutes.FOCUS)
        navController.navigate(route)
    }
    val newSession: () -> Unit = {
        draftViewModel.reset()
        appViewModel.beginConfiguring()
        openInFocus(FocusRoutes.MODE)
    }

    // Pages move side by side (push): no shrinking and no overlap. Compose scales these by the
    // system animator setting, so "remove animations" turns them off. Tabs only fade.
    val push = tween<IntOffset>(TRANSITION_MS)
    val fade = tween<Float>(TRANSITION_MS)
    val popEnter: AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition = {
        if (initialState.destination.route in tabRoutes) fadeIn(fade)
        else slideInHorizontally(push) { -it }
    }
    val popExit: AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = {
        if (initialState.destination.route in tabRoutes) fadeOut(fade)
        else slideOutHorizontally(push) { it }
    }
    NavHost(
        navController = navController,
        startDestination = FocusRoutes.HOME,
        modifier = modifier,
        enterTransition = {
            if (targetState.destination.route in tabRoutes) fadeIn(fade)
            else slideInHorizontally(push) { it }
        },
        exitTransition = {
            if (targetState.destination.route in tabRoutes) fadeOut(fade)
            else slideOutHorizontally(push) { -it }
        },
        popEnterTransition = popEnter,
        popExitTransition = popExit,
        // The back swipe has its own pair; without these Navigation shrinks the page to 70%.
        predictivePopEnterTransition = { popEnter() },
        predictivePopExitTransition = { popExit() },
    ) {

        composable(FocusRoutes.HOME) {
            val state by appViewModel.sessionState.collectAsStateWithLifecycle()
            val report by appViewModel.recovery.collectAsStateWithLifecycle()
            // Coming back here from the setup flow ends the "configuring" state.
            LaunchedEffect(Unit) { appViewModel.cancelConfiguring() }
            val status by dependencies.management.status.collectAsStateWithLifecycle()
            val caps by rememberCapabilities(dependencies, state, status)
            val screenTime by rememberScreenTime(dependencies.screenTime)
            HomeScreen(
                state = state,
                recovery = report,
                caps = caps,
                status = status,
                screenTime = screenTime,
                onRecoveryStatus = { navController.navigate(FocusRoutes.STATUS) },
                remainingMillis = appViewModel::remainingMillis,
                onNewSession = newSession,
                onViewSession = { openInFocus(FocusRoutes.ACTIVE) },
                onDismiss = appViewModel::acknowledge,
                onEmergency = { navController.navigate(FocusRoutes.EMERGENCY) },
                blockingStatus = {
                    ReelsStatusRow(dependencies.reels)
                    Hairline()
                    LimitStatusRow(dependencies.dailyLimit)
                    Hairline()
                    WebStatusRow(dependencies.webFilter)
                },
            )
        }

        composable(FocusRoutes.FOCUS) {
            val state by appViewModel.sessionState.collectAsStateWithLifecycle()
            LaunchedEffect(Unit) { appViewModel.cancelConfiguring() }
            FocusTabScreen(
                sessionRunning = state is SessionState.Active || state is SessionState.RecoveryPending,
                canStart = state.allowsNewSession,
                onNewSession = {
                    draftViewModel.reset()
                    appViewModel.beginConfiguring()
                    navController.navigate(FocusRoutes.MODE)
                },
                onViewSession = { navController.navigate(FocusRoutes.ACTIVE) },
                onOpenHistory = { navController.navigate(FocusRoutes.HISTORY) },
                onOpenStats = { navController.navigate(FocusRoutes.STATS) },
            )
        }

        composable(FocusRoutes.DEVICE) {
            val state by appViewModel.sessionState.collectAsStateWithLifecycle()
            val status by dependencies.management.status.collectAsStateWithLifecycle()
            val draft by draftViewModel.draft.collectAsStateWithLifecycle()
            val caps by rememberCapabilities(dependencies, state, status)
            DeviceTabScreen(
                onOpenGuide = { navController.navigate(FocusRoutes.GUIDE) },
                kill = {
                    KillCard(dependencies.killer, dependencies.killSettings) {
                        navController.navigate(FocusRoutes.KILL_SETTINGS)
                    }
                    SectionCard(stringResource(R.string.device_manage)) {
                    NavRow(stringResource(R.string.manager_title), null) { navController.navigate("apps_manager") }
                    NavRow(stringResource(R.string.health_title), null) { navController.navigate("health") }
                    NavRow(stringResource(R.string.pm_title), null) { navController.navigate("profile_manager") }
                    NavRow(stringResource(R.string.reels_title), null) { navController.navigate("reels") }
                    WebEntry(dependencies.webFilter) { navController.navigate("web") }
                    NavRow(stringResource(R.string.limit_title), null) { navController.navigate("limit") }
                    NavRow(stringResource(R.string.auto_title), null) { navController.navigate("auto") }
                    }
                },
                status = { caps?.let { DashboardSection(it, status, draft.selectedPackages.size) } },
            )
        }

        composable(FocusRoutes.KILL_SETTINGS) {
            KillSettingsScreen(
                killer = dependencies.killer,
                settings = dependencies.killSettings,
                screenOff = dependencies.screenOffKill,
                onOpenWhitelist = { navController.navigate(FocusRoutes.ALLOWED) },
                onBack = back,
            )
        }

        composable("apps_manager") { AppManagerScreen(dependencies.appManagement, dependencies.appIcons, back) }
        composable("reels") { ReelsScreen(dependencies.reels, back) }
        composable("web") { WebFilterScreen(dependencies.webFilter, dependencies.recovery, back) }
        composable("limit") {
            val context = LocalContext.current
            LimitScreen(dependencies.dailyLimit, { com.focus.app.ui.startLimitWatch(context) }, back)
        }
        composable("auto") { com.focus.app.ui.device.AutoTaskScreen(dependencies.autoTasks, back) }
        composable("health") { HealthScreen(dependencies.appManagement, back) }

        composable(FocusRoutes.ONBOARDING) {
            OnboardingScreen(onFinish = back)
        }

        composable(FocusRoutes.MODE) {
            val draft by draftViewModel.draft.collectAsStateWithLifecycle()
            // What this device can really enforce, read from the device when the screen opens.
            val support = remember {
                val caps = dependencies.management.capabilities()
                FocusMode.entries.associateWith { ModeSupport.capability(it, caps) }
            }
            ModeScreen(
                selected = draft.mode,
                support = support,
                onSelect = draftViewModel::setMode,
                onContinue = { routeAfterMode(draft.mode)?.let { navController.navigate(it) } },
                onBack = back,
            )
        }

        composable(FocusRoutes.APPS) {
            // Scoped to this back-stack entry: the list is loaded and watched only while
            // this part of the flow exists.
            val appsViewModel: AppSelectionViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        AppSelectionViewModel(dependencies.installedApps, dependencies.appSelection)
                    }
                },
            )
            LifecycleResumeEffect(appsViewModel) {
                appsViewModel.refresh()
                onPauseOrDispose { }
            }
            val state by appsViewModel.uiState.collectAsStateWithLifecycle()
            val query by appsViewModel.query.collectAsStateWithLifecycle()
            AppSelectionScreen(
                state = state,
                query = query,
                iconSource = dependencies.appIcons,
                onQueryChange = appsViewModel::setQuery,
                onToggle = appsViewModel::setSelected,
                onClear = appsViewModel::clearSelection,
                onRetry = appsViewModel::retry,
                onContinue = { navController.navigate(FocusRoutes.DURATION) },
                onBack = back,
            )
        }

        composable(FocusRoutes.ALLOWED) {
            val session by appViewModel.sessionState.collectAsStateWithLifecycle()
            // Never editable during a session: allowing an app would be a way around it.
            if (!session.allowsNewSession) {
                FocusScreen(title = stringResource(R.string.allowed_title), onBack = back) {
                    NoteText(stringResource(R.string.allowed_locked))
                }
            } else {
                val allowedViewModel: AppSelectionViewModel = viewModel(
                    factory = viewModelFactory {
                        initializer {
                            AppSelectionViewModel(
                                AllowedCandidatesSource(dependencies.installedApps),
                                dependencies.alwaysAllowed,
                            )
                        }
                    },
                )
                LifecycleResumeEffect(allowedViewModel) {
                    allowedViewModel.refresh()
                    onPauseOrDispose { }
                }
                val state by allowedViewModel.uiState.collectAsStateWithLifecycle()
                val query by allowedViewModel.query.collectAsStateWithLifecycle()
                AppSelectionScreen(
                    state = state,
                    query = query,
                    iconSource = dependencies.appIcons,
                    onQueryChange = allowedViewModel::setQuery,
                    onToggle = allowedViewModel::setSelected,
                    onClear = allowedViewModel::clearSelection,
                    onRetry = allowedViewModel::retry,
                    onContinue = back,
                    onBack = back,
                    title = stringResource(R.string.allowed_title),
                    actionLabel = stringResource(R.string.allowed_done),
                    requireSelection = false,
                    note = stringResource(R.string.allowed_note),
                )
            }
        }

        composable(FocusRoutes.DURATION) {
            val draft by draftViewModel.draft.collectAsStateWithLifecycle()
            DurationScreen(
                durationMinutes = draft.durationMinutes,
                onChange = draftViewModel::setDuration,
                onContinue = { navController.navigate(FocusRoutes.CONFIRM) },
                onBack = back,
            )
        }

        composable(FocusRoutes.SCHEDULE) {
            val draft by draftViewModel.draft.collectAsStateWithLifecycle()
            ScheduleScreen(
                draft = draft,
                onToggleDay = draftViewModel::toggleDay,
                onStartChange = draftViewModel::setScheduleStart,
                onDurationChange = draftViewModel::setDuration,
                onContinue = { navController.navigate(FocusRoutes.CONFIRM) },
                onBack = back,
            )
        }

        composable(FocusRoutes.CONFIRM) {
            val draft by draftViewModel.draft.collectAsStateWithLifecycle()
            val confirmViewModel: ConfirmViewModel = viewModel(
                factory = viewModelFactory { initializer { ConfirmViewModel(dependencies.sessions) } },
            )
            val ui by confirmViewModel.state.collectAsStateWithLifecycle()
            val support = remember(draft.mode) {
                draft.mode?.let { ModeSupport.capability(it, dependencies.management.capabilities()) }
            }
            val recoveryStatus by rememberRecoveryStatus(dependencies.recovery)
            // The engine answers whether this draft can start right now; ask again when it changes.
            LaunchedEffect(draft) { confirmViewModel.refresh(draft) }
            ConfirmScreen(
                draft = draft,
                ui = ui,
                support = support,
                recovery = recoveryStatus,
                onSetUpTrustedPerson = { navController.navigate(FocusRoutes.TRUSTED) },
                onStart = {
                    confirmViewModel.submit(draft) { navController.popBackStack(FocusRoutes.HOME, inclusive = false) }
                },
                onBack = back,
            )
        }

        composable(FocusRoutes.ACTIVE) {
            val state by appViewModel.sessionState.collectAsStateWithLifecycle()
            val status by dependencies.management.status.collectAsStateWithLifecycle()
            val recoveryStatus by rememberRecoveryStatus(dependencies.recovery)
            when (val current = state) {
                is SessionState.Active -> ActiveSessionScreen(
                    session = current.session,
                    recoveryPending = false,
                    status = status,
                    remainingMillis = appViewModel::remainingMillis,
                    recoveryAvailable = recoveryStatus.canEndEarly(),
                    onEmergency = { navController.navigate(FocusRoutes.EMERGENCY) },
                    onEndWithTrustedPerson = { navController.navigate(FocusRoutes.RECOVERY) },
                    onBack = back,
                )
                is SessionState.RecoveryPending -> ActiveSessionScreen(
                    session = current.session,
                    recoveryPending = true,
                    status = status,
                    remainingMillis = appViewModel::remainingMillis,
                    recoveryAvailable = recoveryStatus.canEndEarly(),
                    onEmergency = { navController.navigate(FocusRoutes.EMERGENCY) },
                    onEndWithTrustedPerson = { navController.navigate(FocusRoutes.RECOVERY) },
                    onBack = back,
                )
                // The session ended (or never was): nothing to show here.
                else -> LaunchedEffect(Unit) { navController.popBackStack() }
            }
        }

        composable("profiles") {
            val state by appViewModel.sessionState.collectAsStateWithLifecycle()
            ProfilesScreen(
                profiles = dependencies.profiles,
                switching = dependencies.profileSwitching,
                shortcuts = dependencies.shortcuts,
                sessionIdle = state.allowsNewSession,
                onOpenGuide = { navController.navigate(FocusRoutes.GUIDE) },
                onOpenApps = { navController.navigate("profiles/$it") },
                onBack = back,
                onOpenOem = { navController.navigate("oem") },
                onOpenDetails = { navController.navigate("profile_dashboard/$it") },
                onRename = dependencies.secondSpace::rename,
            )
        }

        composable("profile_manager") {
            com.focus.app.ui.profiles.ProfileManagerScreen({ navController.navigate(it) }, back)
        }

        composable("app_manager") {
            com.focus.app.ui.profiles.AppManagerScreen(dependencies.profiles, { navController.navigate("profiles/$it") }, back)
        }

        composable("shortcuts") {
            com.focus.app.ui.profiles.AppManagerScreen(
                dependencies.profiles,
                { navController.navigate("profile_dashboard/$it") },
                back,
                R.string.pm_shortcuts,
            )
        }

        composable("capabilities") {
            com.focus.app.ui.profiles.CapabilitiesScreen(
                dependencies.profiles,
                dependencies.profileSwitching,
                dependencies.profileApps,
                dependencies.shortcuts,
                { navController.navigate(FocusRoutes.GUIDE) },
                back,
            )
        }

        composable("oem") {
            com.focus.app.ui.profiles.OemScreen(dependencies.oem, back)
        }

        composable("profiles/{userId}") { entry ->
            val state by appViewModel.sessionState.collectAsStateWithLifecycle()
            val userId = entry.arguments?.getString("userId")?.toIntOrNull()
            if (userId != null) {
                com.focus.app.ui.profiles.ProfileAppsScreen(
                    userId,
                    dependencies.profileApps,
                    dependencies.shortcuts,
                    state.allowsNewSession,
                    back,
                )
            }
        }

        composable("profile_dashboard/{userId}") { entry ->
            val state by appViewModel.sessionState.collectAsStateWithLifecycle()
            val userId = entry.arguments?.getString("userId")?.toIntOrNull()
            if (userId != null) {
                ProfilesScreen(
                    profiles = dependencies.profiles,
                    switching = dependencies.profileSwitching,
                    shortcuts = dependencies.shortcuts,
                    sessionIdle = state.allowsNewSession,
                    onOpenGuide = { navController.navigate(FocusRoutes.GUIDE) },
                    onOpenApps = { navController.navigate("profiles/$it") },
                    onBack = back,
                    focusUserId = userId,
                )
            }
        }

        composable(FocusRoutes.SETTINGS) {
            var protection by remember { mutableStateOf(dependencies.management.sessionProtection) }
            SettingsScreen(
                onOpenAppearance = { navController.navigate(FocusRoutes.APPEARANCE) },
                protectionEnabled = protection,
                onToggleProtection = {
                    dependencies.management.sessionProtection = !protection
                    protection = dependencies.management.sessionProtection
                },
                onOpenGuide = { navController.navigate(FocusRoutes.GUIDE) },
                onOpenIntro = { navController.navigate(FocusRoutes.ONBOARDING) },
                onOpenEmergency = { navController.navigate(FocusRoutes.EMERGENCY) },
                onOpenTrusted = { navController.navigate(FocusRoutes.TRUSTED) },
                onOpenAllowed = { navController.navigate(FocusRoutes.ALLOWED) },
                onOpenRoute = { navController.navigate(it) },
                onOpenAudit = { navController.navigate(FocusRoutes.AUDIT) },
                onOpenRecoveryStatus = { navController.navigate(FocusRoutes.STATUS) },
            )
        }

        composable(FocusRoutes.APPEARANCE) {
            val appearance by dependencies.appearance.appearance.collectAsStateWithLifecycle(Appearance())
            AppearanceScreen(
                appearance = appearance,
                onAppearanceChange = { value ->
                    scope.launch {
                        // A failed write leaves the old theme showing, which is the truth.
                        try {
                            dependencies.appearance.save(value)
                        } catch (_: IOException) {
                        }
                    }
                },
                onBack = back,
            )
        }

        composable(FocusRoutes.GUIDE) {
            val state by appViewModel.sessionState.collectAsStateWithLifecycle()
            PermissionGuideScreen(
                management = dependencies.management,
                secondSpace = dependencies.secondSpace,
                canRelinquish = state.allowsNewSession,
                onOpenProfiles = { navController.navigate("profiles") },
                onBack = back,
            )
        }

        composable(FocusRoutes.HISTORY) {
            val historyViewModel: HistoryViewModel = viewModel(
                factory = viewModelFactory { initializer { HistoryViewModel(dependencies.sessionHistory) } },
            )
            val historyState by historyViewModel.state.collectAsStateWithLifecycle()
            val clearFailed by historyViewModel.clearFailed.collectAsStateWithLifecycle()
            HistoryScreen(
                state = historyState,
                clearFailed = clearFailed,
                onClear = historyViewModel::clear,
                onRetry = historyViewModel::retry,
                onBack = back,
            )
        }

        composable(FocusRoutes.STATS) {
            // Scoped to this entry: the queries and the midnight timer exist only while it does
            // (and only while the screen is started, see StatsViewModel).
            val statsViewModel: StatsViewModel = viewModel(
                factory = viewModelFactory { initializer { StatsViewModel(dependencies.sessionHistory) } },
            )
            val statsState by statsViewModel.state.collectAsStateWithLifecycle()
            StatsScreen(state = statsState, onRetry = statsViewModel::retry, onBack = back)
        }

        composable(FocusRoutes.EMERGENCY) {
            val state by appViewModel.sessionState.collectAsStateWithLifecycle()
            EmergencyScreen(
                sessionRunning = state is SessionState.Active || state is SessionState.RecoveryPending,
                onRecover = { navController.navigate(FocusRoutes.RECOVERY) },
                onBack = back,
            )
        }

        composable(FocusRoutes.RECOVERY) {
            val state by appViewModel.sessionState.collectAsStateWithLifecycle()
            if (state is SessionState.Active || state is SessionState.RecoveryPending) {
                val recoveryViewModel: RecoveryViewModel = viewModel(
                    factory = viewModelFactory { initializer { RecoveryViewModel(dependencies.recovery) } },
                )
                val ui by recoveryViewModel.state.collectAsStateWithLifecycle()
                RecoveryScreen(
                    ui = ui,
                    onSubmit = { pin ->
                        recoveryViewModel.submit(pin) { navController.popBackStack(FocusRoutes.HOME, inclusive = false) }
                    },
                    onCancel = {
                        // Leaving without a PIN: the session simply carries on.
                        recoveryViewModel.cancel()
                        navController.popBackStack()
                    },
                    onEmergency = { navController.navigate(FocusRoutes.EMERGENCY) },
                )
            } else {
                // No running session (it ended, or never was): back to the dashboard, which shows the result.
                LaunchedEffect(Unit) { navController.popBackStack(FocusRoutes.HOME, inclusive = false) }
            }
        }

        composable(FocusRoutes.STATUS) {
            val state by appViewModel.sessionState.collectAsStateWithLifecycle()
            val report by appViewModel.recovery.collectAsStateWithLifecycle()
            val status by dependencies.management.status.collectAsStateWithLifecycle()
            val releaseFailed by appViewModel.releaseFailed.collectAsStateWithLifecycle()
            LaunchedEffect(Unit) { appViewModel.reconcile() }
            val level = remember(report, state) { dependencies.management.capabilities().level }
            RecoveryStatusScreen(
                state = state,
                report = report,
                status = status,
                level = level,
                releaseFailed = releaseFailed,
                onRetry = appViewModel::reconcile,
                onReleaseManually = appViewModel::releaseManually,
                onEmergency = { navController.navigate(FocusRoutes.EMERGENCY) },
                onBack = back,
            )
        }

        composable(FocusRoutes.TRUSTED) {
            val state by appViewModel.sessionState.collectAsStateWithLifecycle()
            val trustedViewModel: TrustedPersonViewModel = viewModel(
                factory = viewModelFactory { initializer { TrustedPersonViewModel(dependencies.recovery) } },
            )
            val ui by trustedViewModel.state.collectAsStateWithLifecycle()
            TrustedPersonScreen(
                ui = ui,
                sessionRunning = !state.allowsNewSession,
                onSetUp = trustedViewModel::setUp,
                onChange = trustedViewModel::change,
                onRemove = trustedViewModel::remove,
                onRequestRemoval = trustedViewModel::requestRemoval,
                onCancelRemoval = trustedViewModel::cancelRemoval,
                onCompleteRemoval = trustedViewModel::completeRemoval,
                onDismissMessage = trustedViewModel::dismissMessage,
                onBack = back,
            )
        }

        composable(FocusRoutes.AUDIT) {
            val state by appViewModel.sessionState.collectAsStateWithLifecycle()
            val auditViewModel: AuditViewModel = viewModel(
                factory = viewModelFactory { initializer { AuditViewModel(dependencies.recovery) } },
            )
            val events by auditViewModel.events.collectAsStateWithLifecycle()
            AuditScreen(
                events = events,
                sessionRunning = !state.allowsNewSession,
                onClear = auditViewModel::clear,
                onBack = back,
            )
        }
    }
}
