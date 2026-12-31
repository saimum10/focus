package com.focus.app.device

import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings
import com.focus.app.domain.OemIntegration
import com.focus.app.domain.OemReport
import com.focus.app.domain.OemStatus
import com.focus.app.domain.ProfileType
import com.focus.app.domain.ShizukuState
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext

private const val UIDS_PER_USER = 100_000
/** `MultiAppManager.MULTI_USER_ID` in the Oplus launcher. Used only when the system tells no type. */
private const val OPLUS_CLONE_USER = 999
private const val CLONER = "com.oplus.multiapp"
/** The Oplus launcher accepts these broadcasts only from holders of this permission. */
private const val OPLUS_SENDER = "oplus.permission.OPLUS_COMPONENT_SAFE"
private val OPLUS_MAKERS = setOf("realme", "oppo", "oneplus")

/**
 * The one place with Oplus-specific code. `OplusMultiAppManager` is not part of the launcher
 * source, so none of it is called: everything here is public Android API plus names the launcher
 * source shows (the cloner package, its broadcasts and the clone user id).
 */
internal class OplusMultiAppCompat(
    context: Context,
    private val gateway: ShizukuGateway,
) : OemIntegration {
    private val app = context.applicationContext
    private val users get() = app.getSystemService(UserManager::class.java)
    private val types = ConcurrentHashMap<Int, ProfileType>()
    private val oplusDevice = Build.MANUFACTURER.lowercase() in OPLUS_MAKERS

    /** Types the system itself reported (through Shizuku). They win over the fixed Oplus id. */
    fun learn(reported: Map<Int, ProfileType>) {
        types.keys.retainAll(reported.keys)
        types.putAll(reported)
    }

    fun isCloneUser(userId: Int): Boolean {
        types[userId]?.let { return it == ProfileType.Clone }
        // Without a type: the Oplus id, and only if it really is a profile of this user.
        return oplusDevice && userId == OPLUS_CLONE_USER && userId != Process.myUid() / UIDS_PER_USER &&
            UserHandle.getUserHandleForUid(userId * UIDS_PER_USER) in users.userProfiles
    }

    override fun status() = OemStatus(
        oplusDevice = oplusDevice,
        clonerVersion = try {
            app.packageManager.getPackageInfo(CLONER, 0).versionName.orEmpty()
        } catch (_: PackageManager.NameNotFoundException) {
            null
        },
    )

    override suspend fun inspect(): OemReport = withContext(Dispatchers.IO) {
        if (gateway.state() != ShizukuState.Granted) return@withContext OemReport.NeedsShizuku
        try {
            OemReport.Ready(OemInspector(gateway.transport).report())
        } catch (e: IOException) {
            OemReport.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    override fun openClonerSettings(): Boolean {
        val intent = app.packageManager.getLaunchIntentForPackage(CLONER) ?: Intent(Settings.ACTION_SETTINGS)
        return try {
            app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}

/**
 * Something about a profile changed. With [packages], apps being added, removed or changed in this
 * user or its profiles count too. A signal only: the listener reads the state again.
 */
internal fun profileEvents(context: Context, packages: Boolean): Flow<Unit> = callbackFlow {
    val app = context.applicationContext
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            trySend(Unit)
        }
    }
    // A clone profile is not a managed one, so the MANAGED_PROFILE actions alone would miss it.
    val system = IntentFilter().apply {
        addAction(Intent.ACTION_MANAGED_PROFILE_ADDED)
        addAction(Intent.ACTION_MANAGED_PROFILE_REMOVED)
        addAction(Intent.ACTION_MANAGED_PROFILE_AVAILABLE)
        addAction(Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE)
        addAction(Intent.ACTION_MANAGED_PROFILE_UNLOCKED)
        addAction("android.intent.action.PROFILE_ADDED") // API 34
        addAction("android.intent.action.PROFILE_REMOVED") // API 34
        addAction("android.intent.action.PROFILE_ACCESSIBLE") // API 31
        addAction("android.intent.action.PROFILE_INACCESSIBLE") // API 31
    }
    val oplus = IntentFilter().apply {
        addAction("oplus.intent.action.MULTI_APP_PACKAGE_ADDED")
        addAction("oplus.intent.action.MULTI_APP_PACKAGE_REMOVED")
        addDataScheme("package")
    }
    val rename = IntentFilter("oplus.intent.action.MULTI_APP_RENAME")
    // The Oplus ones come from another app, so they are exported but limited to that permission.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        app.registerReceiver(receiver, system, Context.RECEIVER_NOT_EXPORTED)
        app.registerReceiver(receiver, oplus, OPLUS_SENDER, null, Context.RECEIVER_EXPORTED)
        app.registerReceiver(receiver, rename, OPLUS_SENDER, null, Context.RECEIVER_EXPORTED)
    } else {
        app.registerReceiver(receiver, system)
        app.registerReceiver(receiver, oplus, OPLUS_SENDER, null)
        app.registerReceiver(receiver, rename, OPLUS_SENDER, null)
    }

    val launcher = app.getSystemService(LauncherApps::class.java)
    val apps = if (!packages) {
        null
    } else {
        object : LauncherApps.Callback() {
            override fun onPackageAdded(packageName: String, user: UserHandle) { trySend(Unit) }
            override fun onPackageRemoved(packageName: String, user: UserHandle) { trySend(Unit) }
            override fun onPackageChanged(packageName: String, user: UserHandle) { trySend(Unit) }
            override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) {
                trySend(Unit)
            }
            override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) {
                trySend(Unit)
            }
        }.also { launcher.registerCallback(it, Handler(Looper.getMainLooper())) }
    }
    awaitClose {
        app.unregisterReceiver(receiver)
        apps?.let(launcher::unregisterCallback)
    }
}
