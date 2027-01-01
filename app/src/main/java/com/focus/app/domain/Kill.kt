package com.focus.app.domain

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** How "Kill all" closes apps. [Auto] prefers Shizuku and reports which one really ran. */
enum class KillMethod { Auto, Shizuku, DeviceOwner, OwnerHide }

/** Whether suspend followed by unsuspend really ends processes on this system build. */
enum class OwnerKillVerdict { Untested, Kills, DoesNotKill }

data class KillSettings(
    val method: KillMethod = KillMethod.Auto,
    val includeSystem: Boolean = false,
    val confirm: Boolean = true,
    val autoOnScreenOff: Boolean = false,
)

interface KillSettingsRepository {
    val settings: Flow<KillSettings>

    suspend fun update(change: (KillSettings) -> KillSettings)

    /** The last Device Owner test; [OwnerKillVerdict.Untested] if it was made on another system build. */
    suspend fun ownerVerdict(build: String): OwnerKillVerdict

    suspend fun saveOwnerVerdict(build: String, verdict: OwnerKillVerdict)
}

/** Write-ahead record of apps the Device Owner method suspends for a moment. Throws IOException. */
interface KillJournal {
    suspend fun load(): Set<String>

    suspend fun save(packages: Set<String>)
}

data class KillAppState(val system: Boolean, val stopped: Boolean, val suspended: Boolean)

/** Platform calls for closing apps (implemented in `device`). All blocking. */
interface KillDevice {
    /** Identifies the system build a test verdict belongs to. */
    val build: String

    fun isOwner(): Boolean

    fun shizukuReady(): Boolean

    /** Null when the package is not installed or not visible. */
    fun state(packageName: String): KillAppState?

    /** Shizuku `am force-stop`. Throws if the command cannot run; success is read back with [state]. */
    fun forceStop(packages: Set<String>)

    /** Device Owner only. Returns the packages the system refused. */
    fun setSuspended(packages: Set<String>, suspended: Boolean): Set<String>

    /** Running process ids per package, read through Shizuku. Throws if the list cannot be read. */
    fun processIds(packages: Set<String>): Map<String, Set<Int>>

    /** Device Owner only. Hiding an app ends its processes. False when the system refused. */
    fun setHidden(packageName: String, hidden: Boolean): Boolean = false

    /** True while an installed app is hidden. [state] answers null for such an app. */
    fun isHidden(packageName: String): Boolean = false

    /** Apps that hiding would disturb, such as the default SMS app. */
    fun keepVisible(): Set<String> = emptySet()

    fun inCall(): Boolean

    /** The live wallpaper app: force-stopping it would reset the person's wallpaper. */
    fun wallpaperPackage(): String?
}

/** Lets Kill see what the running session owns, and keeps the session from changing it meanwhile. */
interface DeviceGuard {
    /** [block] gets the packages the session owns, or null if that cannot be read. */
    suspend fun <T> withOwnedSuspensions(block: suspend (Set<String>?) -> T): T
}

enum class KillBlocker { NoBackend, ShizukuNeeded, OwnerNeeded, OwnerUntested, OwnerCannotKill }

sealed interface KillRoute {
    data class Use(val method: KillMethod) : KillRoute

    data class Blocked(val reason: KillBlocker) : KillRoute
}

fun resolveKillRoute(
    setting: KillMethod,
    owner: Boolean,
    shizuku: Boolean,
    verdict: OwnerKillVerdict,
): KillRoute {
    fun ownerRoute(): KillRoute = when {
        !owner -> KillRoute.Blocked(KillBlocker.OwnerNeeded)
        verdict == OwnerKillVerdict.Kills -> KillRoute.Use(KillMethod.DeviceOwner)
        verdict == OwnerKillVerdict.DoesNotKill -> KillRoute.Blocked(KillBlocker.OwnerCannotKill)
        else -> KillRoute.Blocked(KillBlocker.OwnerUntested)
    }
    return when (setting) {
        KillMethod.Shizuku ->
            if (shizuku) KillRoute.Use(KillMethod.Shizuku) else KillRoute.Blocked(KillBlocker.ShizukuNeeded)
        KillMethod.DeviceOwner -> ownerRoute()
        // Chosen by the person, so it needs no Shizuku test.
        KillMethod.OwnerHide ->
            if (owner) KillRoute.Use(KillMethod.OwnerHide) else KillRoute.Blocked(KillBlocker.OwnerNeeded)
        KillMethod.Auto -> when {
            shizuku -> KillRoute.Use(KillMethod.Shizuku)
            owner -> ownerRoute()
            else -> KillRoute.Blocked(KillBlocker.NoBackend)
        }
    }
}

data class KillPlan(val targets: Set<String>, val alreadyStopped: Int, val skipped: Int)

/**
 * Protected and whitelisted apps (both carry a [DiscoveredApp.protection]), suspended apps and the
 * [keep] set are never targets. fOCUS itself is not counted as skipped.
 */
fun planKill(
    apps: List<DiscoveredApp>,
    state: (String) -> KillAppState?,
    keep: Set<String>,
    includeSystem: Boolean,
): KillPlan {
    val targets = LinkedHashSet<String>()
    var stopped = 0
    var skipped = 0
    for (app in apps) {
        if (app.protection == ProtectionReason.ThisApp) continue
        if (app.isProtected || app.packageName in keep) {
            skipped++
            continue
        }
        val current = state(app.packageName) ?: continue
        when {
            current.system && !includeSystem -> Unit
            current.suspended -> skipped++
            current.stopped -> stopped++
            else -> targets += app.packageName
        }
    }
    return KillPlan(targets, stopped, skipped)
}

/**
 * For [KillMethod.Shizuku], [done] apps were confirmed stopped. For [KillMethod.DeviceOwner] they were
 * suspended and released again: the system does not say whether each one had a process.
 */
data class KillReport(
    val method: KillMethod,
    val done: Int,
    val alreadyStopped: Int,
    val skipped: Int,
    val failed: Int,
)

enum class OwnerTestResult { Kills, DoesNotKill, NothingRunning, NeedsOwnerAndShizuku, Failed }

sealed interface KillState {
    data object Idle : KillState

    data object Running : KillState

    data class Done(val report: KillReport) : KillState

    data class Blocked(val reason: KillBlocker) : KillState

    data class Tested(val result: OwnerTestResult) : KillState

    data object Failed : KillState

    /** A hide trial on a few apps: the [names] to look for on the home screen afterwards. */
    data class Tried(val names: List<String>, val failed: Int) : KillState
}

data class KillAvailability(
    val route: KillRoute,
    val canTestOwner: Boolean,
    /** Apps a broken Device Owner run left suspended. */
    val stuck: Int,
)

/** What the UI, the tile and the shortcut call. One use case for all of them. */
interface AppKiller {
    val state: StateFlow<KillState>

    fun killAll()

    /** Like [killAll], but does nothing during a call. */
    fun killOnScreenOff()

    /**
     * For scheduled tasks: runs now and returns when the run has finished. False during a call,
     * while another run is going, when blocked, or when nothing could be stopped.
     */
    suspend fun killNow(): Boolean

    fun testOwnerMethod()

    /** Hides and shows only a few apps, so the person can check icons and widgets first. */
    fun tryOwnerHide() {}

    fun dismiss()

    suspend fun availability(): KillAvailability

    /** Releases apps left suspended by an interrupted run. True when none are left. */
    suspend fun recover(): Boolean
}

/** The service that watches for screen off. It exists only while the setting is on. */
interface ScreenOffKillControl {
    /** False when the system did not let the service start. */
    fun sync(enabled: Boolean): Boolean
}

/** Lets system components reach the composition root. */
interface AppKillerHolder {
    val appKiller: AppKiller

    /** False when the screen-off watcher is switched on but the system did not let it start. */
    suspend fun restoreKill(): Boolean
}
