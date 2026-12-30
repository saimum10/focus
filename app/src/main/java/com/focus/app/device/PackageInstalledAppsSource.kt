package com.focus.app.device

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.Settings
import android.telecom.TelecomManager
import com.focus.app.domain.DiscoveredApp
import com.focus.app.domain.InstalledAppsSource
import com.focus.app.domain.ProtectedRoles
import com.focus.app.domain.ProtectionPolicy
import com.focus.app.domain.SystemActions
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withContext

/**
 * Lists launchable apps with `PackageManager`, without `QUERY_ALL_PACKAGES`: package
 * visibility on Android 11+ comes from the `<queries>` block in the manifest (launcher
 * entries plus the few intents used to find the home, phone, emergency and settings apps).
 *
 * Only the current user profile is covered; apps in a work or private profile are not listed.
 */
class PackageInstalledAppsSource(
    context: Context,
    /** The person's "Always allowed" list, read on every load. */
    private val alwaysAllowed: suspend () -> Set<String> = { emptySet() },
) : InstalledAppsSource {
    private val appContext = context.applicationContext
    private val packageManager: PackageManager = appContext.packageManager

    // Only labels are cached (the slow part). Protection is recomputed on every load because
    // roles and "Always allowed" change without any package change. sourceDir changes on
    // every install or update, so an updated app gets a fresh label.
    private val labels = ConcurrentHashMap<String, String>()

    override suspend fun loadApps(): List<DiscoveredApp> = withContext(Dispatchers.IO) {
        val roles = detectRoles().copy(alwaysAllowed = alwaysAllowed())
        val own = appContext.packageName
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        queryActivities(launcherIntent)
            .mapNotNull { it.activityInfo?.applicationInfo }
            .distinctBy { it.packageName }
            .map { info ->
                val pkg = info.packageName
                DiscoveredApp(
                    packageName = pkg,
                    label = labels.getOrPut("$pkg|${info.sourceDir}|${Locale.getDefault()}") {
                        info.loadLabel(packageManager).toString().ifBlank { pkg }
                    },
                    protection = ProtectionPolicy.classify(pkg, own, roles),
                )
            }
    }

    override suspend fun essentialPackages(): Set<String> = withContext(Dispatchers.IO) { detectRoles().essential }

    override fun changes(): Flow<Unit> = merge(packageChanges(), roleChanges(appContext))

    private fun packageChanges(): Flow<Unit> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                trySend(Unit)
            }
        }
        // Protected system broadcasts, so no export flag is needed on API 33+.
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        appContext.registerReceiver(receiver, filter)
        awaitClose { appContext.unregisterReceiver(receiver) }
    }

    /**
     * Finds who currently plays each protected role. If a lookup throws, the whole load
     * fails and the screen shows an error, rather than listing apps with partial protection.
     */
    private fun detectRoles(): ProtectedRoles {
        val launchers = queryActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)).packageNames()
        val settings = queryActivities(Intent(Settings.ACTION_SETTINGS)).packageNames()
        val emergency = queryActivities(Intent(SystemActions.EMERGENCY_ASSISTANCE)).packageNames()

        // Default dialer, plus system apps that handle dialing (the stock dialer stays
        // protected even if a third-party dialer is the default).
        // The current default keyboard ("package/service"), and the system's own clock app(s).
        val keyboard = Settings.Secure
            .getString(appContext.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.substringBefore('/')
        val clock = listOf(Intent(AlarmClock.ACTION_SHOW_ALARMS), Intent(AlarmClock.ACTION_SET_ALARM))
            .flatMap { queryActivities(it) }
            .systemPackageNames()

        val dialIntents = listOf(Intent(Intent.ACTION_DIAL), Intent(Intent.ACTION_DIAL, Uri.parse("tel:")))
        val systemDialers = dialIntents
            .flatMap { queryActivities(it) }
            .systemPackageNames()
        val defaultDialer = appContext.getSystemService(TelecomManager::class.java)?.defaultDialerPackage

        return ProtectedRoles(
            launchers = launchers,
            phone = systemDialers + setOfNotNull(defaultDialer),
            emergency = emergency,
            settings = settings,
            keyboard = setOfNotNull(keyboard),
            clock = clock,
            accessibility = Settings.Secure
                .getString(appContext.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                ?.split(':')?.map { it.substringBefore('/') }?.filterTo(HashSet()) { it.isNotEmpty() }.orEmpty(),
        )
    }

    private fun queryActivities(intent: Intent): List<ResolveInfo> =
        if (Build.VERSION.SDK_INT >= 33) {
            packageManager.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentActivities(intent, 0)
        }

    private fun List<ResolveInfo>.systemPackageNames(): Set<String> =
        mapNotNull { it.activityInfo?.applicationInfo }
            .filter { (it.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0 }
            .mapTo(HashSet()) { it.packageName }

    private fun List<ResolveInfo>.packageNames(): Set<String> =
        mapNotNullTo(HashSet()) { it.activityInfo?.packageName }
}
