package com.focus.app.session

import com.focus.app.domain.*
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

private val CRITICAL = setOf(
    "android", "com.google.android.gms", "com.google.android.gsf", "com.android.vending",
    "com.google.android.webview", "com.android.webview", "com.android.packageinstaller",
    "com.google.android.packageinstaller", "com.google.android.permissioncontroller",
)

class AppManager(
    private val source: InstalledAppsSource,
    private val ops: PackageOps,
    private val store: RemovedAppsStore,
    private val device: KillDevice,
    private val settings: KillSettingsRepository,
    private val guard: DeviceGuard,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : AppManagement {

    override suspend fun apps() = withContext(io) {
        source.loadApps()
            .filter { it.protection != ProtectionReason.ThisApp }
            .map {
                val locked = it.isProtected || it.packageName in CRITICAL
                ManagedApp(it.packageName, it.label, ops.isSystem(it.packageName), locked)
            }
            .sortedBy { it.label.lowercase() }
    }

    override suspend fun removed() = store.load()

    override suspend fun health() = withContext(io) { ops.health() }

    /** Refused for locked apps and for anything a running session owns. */
    override suspend fun remove(app: ManagedApp): Boolean = guard.withOwnedSuspensions { owned ->
        if (app.locked || app.packageName in CRITICAL || owned == null || app.packageName in owned) {
            return@withOwnedSuspensions false
        }
        val method = method(app.system) ?: return@withOwnedSuspensions false
        if (method == RemoveMethod.Uninstall) return@withOwnedSuspensions ops.remove(app.packageName, method)
        // Recorded first, so a crash can never lose the way back.
        val entry = RemovedApp(app.packageName, app.label, method)
        val others = store.load().filter { it.packageName != app.packageName }
        store.save(others + entry)
        val done = ops.remove(app.packageName, method)
        if (!done) store.save(others)
        done
    }

    override suspend fun restore(app: RemovedApp): Boolean = withContext(io) {
        val done = ops.restore(app.packageName, app.method)
        if (done) store.save(store.load().filter { it.packageName != app.packageName })
        done
    }

    private suspend fun method(system: Boolean): RemoveMethod? {
        if (!system) return RemoveMethod.Uninstall.takeIf { device.isOwner() }
        val choice = settings.settings.first().method
        return when {
            (choice == KillMethod.Auto || choice == KillMethod.Shizuku) && device.shizukuReady() -> RemoveMethod.ShizukuUninstall
            choice != KillMethod.Shizuku && device.isOwner() -> RemoveMethod.OwnerDisable
            else -> null
        }
    }
}
