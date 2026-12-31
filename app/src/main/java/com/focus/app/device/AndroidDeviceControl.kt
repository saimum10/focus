package com.focus.app.device

import android.app.NotificationManager
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.focus.app.domain.DebugLog
import com.focus.app.domain.DeploymentLevel
import com.focus.app.domain.DeviceCapabilities
import com.focus.app.domain.DeviceControl
import com.focus.app.domain.InterruptionRestore
import com.focus.app.domain.InterruptionSnapshot
import com.focus.app.domain.MutableLockTaskSignal
import com.focus.app.domain.ProtectionPolicy
import com.focus.app.domain.ShizukuState
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.merge
import rikka.shizuku.Shizuku

private const val UIDS_PER_USER = 100_000

/** `UserManager.DISALLOW_APPS_CONTROL`: no force stop, no clearing data, no disabling from Settings. */
private const val NO_CONTROL_APPS = "no_control_apps"

/**
 * The only class that talks to `DevicePolicyManager` and `NotificationManager` for restrictions.
 *
 * Three levels, detected on every call and never assumed:
 * - **Device Owner** (set up through provisioning, see the guide): suspends apps with
 *   `setPackagesSuspended` and can set a Lock Task allowlist.
 * - **Shizuku** (running, and the person allowed fOCUS): suspends apps by running `pm suspend`
 *   with shell rights. No Lock Task. Only works while Shizuku itself is running.
 * - **Regular app**: cannot block other apps. It can silence notifications through Do Not
 *   Disturb, but only if the person granted notification-policy access.
 *
 * All methods block on system services: call them off the main thread.
 */
class AndroidDeviceControl(
    context: Context,
    private val lockTask: MutableLockTaskSignal,
) : DeviceControl {
    private val app = context.applicationContext
    private val dpm: DevicePolicyManager? = app.getSystemService(DevicePolicyManager::class.java)
    private val nm: NotificationManager? = app.getSystemService(NotificationManager::class.java)
    private val admin = ComponentName(app, FocusDeviceAdminReceiver::class.java)

    internal val gateway = ShizukuGateway(app)
    internal val shizuku = ShizukuShell(gateway.transport, Process.myUid() / UIDS_PER_USER, gateway::packageSuspended)

    internal fun isOwner(): Boolean =
        dpm?.let { it.isDeviceOwnerApp(app.packageName) && it.isAdminActive(admin) } == true

    /** What was already restricted before fOCUS set session protection; those are never cleared by fOCUS. */
    private val baseline get() = app.getSharedPreferences("protection_baseline", Context.MODE_PRIVATE)

    override fun current(): DeviceCapabilities {
        val owner = isOwner()
        val shizukuState = gateway.state()
        val viaShizuku = !owner && shizukuState == ShizukuState.Granted
        return DeviceCapabilities(
            level = when {
                owner -> DeploymentLevel.DeviceOwner
                viaShizuku -> DeploymentLevel.Shizuku
                else -> DeploymentLevel.Regular
            },
            canSuspendApps = owner || viaShizuku,
            canUseLockTask = owner && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P,
            notificationControlAvailable = nm != null && policyAccessScreenExists(),
            notificationControlGranted = nm?.isNotificationPolicyAccessGranted == true,
            shizuku = shizukuState,
            shizukuDetails = DebugLog.text(),
            shizukuFailure = shizuku.lastFailure,
            adminActive = dpm?.isAdminActive(admin) == true,
        )
    }

    override fun requestShizukuPermission(): Boolean = gateway.requestPermission()

    @Suppress("DEPRECATION")
    private fun policyAccessScreenExists(): Boolean {
        val intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
        return if (Build.VERSION.SDK_INT >= 33) {
            app.packageManager.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(0L)) != null
        } else {
            app.packageManager.resolveActivity(intent, 0) != null
        }
    }

    // ---- Suspension: Device Owner, or Shizuku -------------------------------------------

    override fun setSuspended(packages: Set<String>, suspended: Boolean): Set<String> {
        if (packages.isEmpty()) return emptySet()
        val manager = dpm
        if (manager != null && isOwner()) {
            return manager.setPackagesSuspended(admin, packages.toTypedArray(), suspended).toSet()
        }
        if (gateway.state() == ShizukuState.Granted) return shizuku.setSuspended(packages, suspended)
        return packages
    }

    override fun forceStop(packages: Set<String>) {
        if (packages.isEmpty()) return
        // Only Shizuku can do this. On a Device Owner, setPackagesSuspended already stops the app.
        if (!isOwner() && gateway.state() == ShizukuState.Granted) shizuku.forceStop(packages)
    }

    override fun suspendedAmong(packages: Set<String>): Set<String> {
        val manager = dpm
        if (manager == null || !isOwner()) {
            // With neither Device Owner nor a usable Shizuku the state cannot be read. Answering "none"
            // would let the engine clear its journal while apps may still be suspended, so this throws:
            // the engine then keeps the journal and tries again when Shizuku is back.
            check(gateway.state() == ShizukuState.Granted) { "Suspension state cannot be read without Device Owner or Shizuku" }
            return shizuku.suspendedAmong(packages)
        }
        return packages.filterTo(HashSet()) { pkg ->
            try {
                manager.isPackageSuspended(admin, pkg)
            } catch (_: PackageManager.NameNotFoundException) {
                false // uninstalled: nothing to restrict
            }
        }
    }

    override fun notConfirmedReleased(packages: Set<String>): Set<String> {
        if (isOwner()) return suspendedAmong(packages)
        check(gateway.state() == ShizukuState.Granted) { "Suspension state cannot be read without Device Owner or Shizuku" }
        return shizuku.notConfirmedReleased(packages)
    }

    // ---- Session protection: fOCUS and the Shizuku app cannot be removed, stopped or wiped -----

    private fun shizukuAppInstalled(): Boolean = try {
        app.packageManager.getPackageInfo(ProtectionPolicy.SHIZUKU_PACKAGE, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    /**
     * Device Owner protection, per package, for fOCUS and the Shizuku app:
     * - uninstall: `setUninstallBlocked`;
     * - force stop and clear data: `setUserControlDisabledPackages` (Android 11+). Before that there is no per-package
     *   switch, so the user-wide `no_control_apps` restriction is tried instead (by its string key, because the
     *   constant is newer than minSdk). A system that does not know it fails the read-back, and the status then says
     *   the protection is not confirmed, never that it is on.
     * Everything is saved by the system, so it survives a restart. Counts as done only when read back as requested.
     * When removing, both packages are always named, so nothing is left behind if Shizuku was uninstalled meanwhile.
     */
    private fun setOwnerProtection(manager: DevicePolicyManager, blocked: Boolean, keep: Set<String>): Boolean {
        val everyTarget = setOf(app.packageName, ProtectionPolicy.SHIZUKU_PACKAGE)
        val targets: Set<String> = if (blocked) {
            buildSet<String> {
                add(app.packageName)
                if (shizukuAppInstalled()) add(ProtectionPolicy.SHIZUKU_PACKAGE)
            }
        } else {
            everyTarget
        }
        val removableControl = everyTarget.filterTo(HashSet()) { "c:$it" !in keep }
        return try {
            var confirmed = true
            for (pkg in targets) {
                if (!blocked && "u:$pkg" in keep) continue
                manager.setUninstallBlocked(admin, pkg, blocked)
                if (manager.isUninstallBlocked(admin, pkg) != blocked) confirmed = false
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val current = manager.getUserControlDisabledPackages(admin).toSet()
                val wanted = if (blocked) current + targets else current - removableControl
                manager.setUserControlDisabledPackages(admin, wanted.toList())
                val after = manager.getUserControlDisabledPackages(admin).toSet()
                if (blocked && !after.containsAll(targets)) confirmed = false
                if (!blocked && after.any { it in removableControl }) confirmed = false
            } else if (blocked || "r" !in keep) {
                if (blocked) {
                    manager.addUserRestriction(admin, NO_CONTROL_APPS)
                } else {
                    manager.clearUserRestriction(admin, NO_CONTROL_APPS)
                }
                if (manager.getUserRestrictions(admin).getBoolean(NO_CONTROL_APPS) != blocked) confirmed = false
            }
            confirmed
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    override fun setUninstallBlocked(blocked: Boolean): Boolean {
        val manager = dpm
        if (manager != null && isOwner()) {
            if (blocked && !baseline.contains("owner")) {
                val before = try { ownerState(manager) } catch (_: SecurityException) { return false }
                if (!baseline.edit().putStringSet("owner", before).commit()) return false
            }
            val ok = setOwnerProtection(manager, blocked, baseline.getStringSet("owner", null).orEmpty())
            if (ok && !blocked) baseline.edit().remove("owner").commit()
            return ok
        }
        // Not confirmable without Device Owner or Shizuku, in either direction: the engine keeps its journal.
        if (gateway.state() != ShizukuState.Granted) return false
        if (blocked && !baseline.contains("shell")) {
            if (!baseline.edit().putStringSet("shell", shizuku.listedRestrictions()).commit()) return false
        }
        val keep = if (blocked) emptySet() else baseline.getStringSet("shell", null).orEmpty()
        val ok = shizuku.setUninstallBlocked(blocked, ShizukuShell.PROTECTION_KEYS - keep)
        if (ok && !blocked) baseline.edit().remove("shell").commit()
        return ok
    }

    private fun ownerState(manager: DevicePolicyManager): Set<String> = buildSet {
        for (pkg in setOf(app.packageName, ProtectionPolicy.SHIZUKU_PACKAGE)) {
            if (manager.isUninstallBlocked(admin, pkg)) add("u:$pkg")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            manager.getUserControlDisabledPackages(admin).forEach { add("c:$it") }
        } else if (manager.getUserRestrictions(admin).getBoolean(NO_CONTROL_APPS)) {
            add("r")
        }
    }

    override fun uninstallBlockHolds(): Boolean? {
        val manager = dpm
        if (manager != null && isOwner()) {
            return try {
                manager.isUninstallBlocked(admin, app.packageName) &&
                    (Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
                        app.packageName in manager.getUserControlDisabledPackages(admin))
            } catch (_: SecurityException) {
                null
            }
        }
        if (gateway.state() != ShizukuState.Granted) return null
        return shizuku.uninstallBlockListed()
    }

    // ---- Shell timer (Shizuku only) -----------------------------------------------------
    // A Device Owner needs none of this: its suspensions are held by fOCUS itself and survive a reboot.

    override fun startUnblockTimer(packages: Set<String>, remainingSeconds: Long): Boolean {
        if (isOwner() || gateway.state() != ShizukuState.Granted) return false
        // Only the restrictions fOCUS added itself: what was there before the session stays.
        val before = baseline.getStringSet("shell", null)
        val ours = if (before == null) emptySet() else ShizukuShell.PROTECTION_KEYS - before
        return shizuku.startUnblockTimer(packages, remainingSeconds, ours)
    }

    override fun cancelUnblockTimer(): Boolean {
        if (isOwner()) return true
        // Without a usable Shizuku the timer cannot be reached, so "nothing left" is not confirmed.
        if (gateway.state() != ShizukuState.Granted) return false
        return shizuku.cancelUnblockTimer()
    }

    override fun unblockTimerRunning(): Boolean? {
        if (isOwner()) return false
        if (gateway.state() != ShizukuState.Granted) return null
        return shizuku.unblockTimerRunning()
    }

    // ---- Device Owner: Lock Task --------------------------------------------------------

    override fun setLockTaskAllowlist(packages: Set<String>?): Boolean {
        val manager = dpm
        if (manager == null || !isOwner() || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            lockTask.request(false)
            return packages == null // clearing nothing is fine; setting is not possible
        }
        return try {
            if (packages == null) {
                lockTask.request(false)
                manager.setLockTaskPackages(admin, emptyArray())
                manager.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
            } else {
                // fOCUS itself must be allowed, or the activity could not enter Lock Task. Home stays
                // reachable (so the allowed phone and emergency apps can be opened), and the power
                // menu stays, so the person can always restart the device. KEYGUARD keeps the lock
                // screen: without it Lock Task switches the lock screen off.
                manager.setLockTaskPackages(admin, (packages + app.packageName).toTypedArray())
                manager.setLockTaskFeatures(
                    admin,
                    DevicePolicyManager.LOCK_TASK_FEATURE_HOME or
                        DevicePolicyManager.LOCK_TASK_FEATURE_SYSTEM_INFO or
                        DevicePolicyManager.LOCK_TASK_FEATURE_GLOBAL_ACTIONS or
                        DevicePolicyManager.LOCK_TASK_FEATURE_KEYGUARD,
                )
                lockTask.request(true)
            }
            true
        } catch (_: SecurityException) {
            false
        }
    }

    // ---- Do Not Disturb -----------------------------------------------------------------

    override fun currentInterruption(): InterruptionSnapshot? {
        val manager = nm ?: return null
        return try {
            if (!manager.isNotificationPolicyAccessGranted) return null
            val policy = manager.notificationPolicy
            InterruptionSnapshot(
                filter = manager.currentInterruptionFilter,
                categories = policy.priorityCategories,
                callSenders = policy.priorityCallSenders,
                messageSenders = policy.priorityMessageSenders,
                visualEffects = policy.suppressedVisualEffects,
                conversationSenders = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) policy.priorityConversationSenders else 0,
            )
        } catch (_: RuntimeException) {
            null // access withdrawn between the check and the read, or a manufacturer difference
        }
    }

    /**
     * Android 15+ (for apps targeting it): the calls below no longer change the global state. They create,
     * update and switch a rule that belongs to fOCUS, combined with the person's own settings.
     */
    override val silencingIsOwnRule: Boolean get() = Build.VERSION.SDK_INT >= ANDROID_15

    override fun plannedInterruption(original: InterruptionSnapshot): InterruptionSnapshot {
        // Calls from anyone (and repeat callers) must get through, and alarms must still ring.
        var categories = NotificationManager.Policy.PRIORITY_CATEGORY_CALLS or
            NotificationManager.Policy.PRIORITY_CATEGORY_REPEAT_CALLERS
        if (Build.VERSION.SDK_INT >= 28) categories = categories or NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS
        return original.copy(
            filter = NotificationManager.INTERRUPTION_FILTER_PRIORITY,
            categories = categories,
            callSenders = NotificationManager.Policy.PRIORITY_SENDERS_ANY,
        )
    }

    override fun silenceExceptCalls(): Boolean {
        val manager = nm ?: return false
        val old = currentInterruption() ?: return false
        val target = plannedInterruption(old)
        return try {
            manager.notificationPolicy = buildPolicy(target)
            manager.setInterruptionFilter(target.filter)
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    override fun isSilenced(): Boolean {
        val filter = nm?.currentInterruptionFilter ?: return false
        // With an own rule the system reports the strictest of all rules, which may be stricter than "priority".
        return if (silencingIsOwnRule) {
            filter != NotificationManager.INTERRUPTION_FILTER_ALL && filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        } else {
            filter == NotificationManager.INTERRUPTION_FILTER_PRIORITY
        }
    }

    override fun releaseOwnSilence(): Boolean {
        if (!silencingIsOwnRule) return true
        val manager = nm ?: return false
        return try {
            if (!manager.isNotificationPolicyAccessGranted) return false
            // Switches off only the rule of fOCUS; the person's Do Not Disturb and other rules stay.
            manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    override fun restoreInterruption(original: InterruptionSnapshot, applied: InterruptionSnapshot?): Boolean {
        if (silencingIsOwnRule) return releaseOwnSilence()
        val manager = nm ?: return false
        val current = currentInterruption() ?: return false
        val step = InterruptionRestore.plan(original, applied ?: plannedInterruption(original), current)
        return try {
            step.policy?.let { manager.notificationPolicy = buildPolicy(it) }
            step.filter?.let { manager.setInterruptionFilter(it) }
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun buildPolicy(state: InterruptionSnapshot): NotificationManager.Policy =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            NotificationManager.Policy(
                state.categories, state.callSenders, state.messageSenders, state.visualEffects, state.conversationSenders,
            )
        } else {
            NotificationManager.Policy(state.categories, state.callSenders, state.messageSenders, state.visualEffects)
        }

    // ---- Ownership ----------------------------------------------------------------------

    @Suppress("DEPRECATION")
    override fun relinquishOwnership(): Boolean {
        val manager = dpm
        if (manager == null || !isOwner()) return false
        return try {
            manager.clearDeviceOwnerApp(app.packageName)
            DeviceChangeBus.notifyChanged()
            true
        } catch (_: SecurityException) {
            false
        }
    }

    // ---- Changes ------------------------------------------------------------------------

    override fun changes(): Flow<Unit> = merge(DeviceChangeBus.events, systemBroadcasts(), roleChanges(app))

    private fun systemBroadcasts(): Flow<Unit> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                trySend(Unit)
            }
        }
        val policyFilter = IntentFilter().apply {
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction(NotificationManager.ACTION_NOTIFICATION_POLICY_ACCESS_GRANTED_CHANGED)
        }
        // Shizuku starting, stopping or being allowed changes what fOCUS can do right away.
        val binderReceived = Shizuku.OnBinderReceivedListener { trySend(Unit) }
        val binderDead = Shizuku.OnBinderDeadListener { trySend(Unit) }
        val permissionResult = Shizuku.OnRequestPermissionResultListener { _, _ -> trySend(Unit) }
        Shizuku.addBinderReceivedListener(binderReceived)
        Shizuku.addBinderDeadListener(binderDead)
        Shizuku.addRequestPermissionResultListener(permissionResult)
        val packageFilter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(app, receiver, policyFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(app, receiver, packageFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
        awaitClose {
            app.unregisterReceiver(receiver)
            Shizuku.removeBinderReceivedListener(binderReceived)
            Shizuku.removeBinderDeadListener(binderDead)
            Shizuku.removeRequestPermissionResultListener(permissionResult)
        }
    }

    private companion object {
        const val ANDROID_15 = 35
    }
}
