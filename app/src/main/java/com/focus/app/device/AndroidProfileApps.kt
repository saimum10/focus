package com.focus.app.device

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import android.os.UserHandle
import android.os.UserManager
import androidx.annotation.RequiresApi
import com.focus.app.domain.*
import com.focus.app.session.ProfileAppLauncher
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val PER_USER = 100_000
private const val TRIES = 20
private const val PAUSE_MILLIS = 500L
private const val BIND_MILLIS = 10_000L

/** Apps of every user: this one directly, owned users through their agent, profiles read-only. */
internal class AndroidProfileApps(
    context: Context,
    private val sessionIdle: () -> Boolean,
    limitReached: suspend () -> Boolean,
    private val oem: OplusMultiAppCompat,
) : ProfileApps {
    private val app = context.applicationContext
    private val dpm get() = app.getSystemService(DevicePolicyManager::class.java)
    private val users get() = app.getSystemService(UserManager::class.java)
    private val launcher get() = app.getSystemService(LauncherApps::class.java)
    private val admin = ComponentName(app, FocusDeviceAdminReceiver::class.java)
    private val local = LocalApps(app)
    private val myId = Process.myUid() / PER_USER
    private val platform = AndroidLaunch(app)
    private val opener = ProfileAppLauncher(platform, sessionIdle, limitReached)

    private class Link(val agent: IProfileAgent, val connection: ServiceConnection)

    private val links = ConcurrentHashMap<Int, Link>()
    private val connecting = Mutex()

    private fun handle(userId: Int): UserHandle = UserHandle.getUserHandleForUid(userId * PER_USER)

    private fun isOwner() = dpm.isDeviceOwnerApp(app.packageName)

    /** A clone or work profile that fOCUS does not own: only what the launcher API shows. */
    private fun readOnly(userId: Int): Boolean {
        val user = handle(userId)
        if (user !in users.userProfiles) return false
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !isOwner() ||
            user !in dpm.getBindDeviceAdminTargetUsers(admin)
    }

    override suspend fun list(userId: Int): AppList = withContext(Dispatchers.IO) {
        try {
            when {
                userId == myId -> AppList(ownList(), manageable = false, launchable = true)
                readOnly(userId) -> profileList(userId)
                !isOwner() || Build.VERSION.SDK_INT < Build.VERSION_CODES.P ->
                    AppList(emptyList(), false, AppsProblem.NeedsDeviceOwner)
                else -> agent(userId)?.let { agent ->
                    AppList(
                        agent.listApps().mapNotNull(ProfileApp::decode),
                        manageable = true,
                        // A profile of this user can be opened too; a separate user cannot.
                        launchable = handle(userId) in users.userProfiles,
                    )
                } ?: AppList(emptyList(), false, AppsProblem.NotConnected)
            }
        } catch (_: RemoteException) {
            drop(userId)
            AppList(emptyList(), false, AppsProblem.Unreadable)
        } catch (_: RuntimeException) {
            AppList(emptyList(), false, AppsProblem.Unreadable)
        }
    }

    override suspend fun installable(userId: Int): List<ProfileApp> = withContext(Dispatchers.IO) {
        val target = list(userId)
        if (!target.manageable) return@withContext emptyList()
        val present = target.apps.map { it.packageName }.toSet()
        local.list().filter { it.packageName !in present }
    }

    override suspend fun act(userId: Int, packageName: String, action: ProfileAppAction): ActionResult =
        withContext(Dispatchers.IO) {
            if (!sessionIdle()) return@withContext ActionResult.SessionRunning
            // The main user's own apps are never changed from here.
            if (userId == myId || Build.VERSION.SDK_INT < Build.VERSION_CODES.P || !isOwner()) {
                return@withContext ActionResult.NotConnected
            }
            try {
                val agent = agent(userId) ?: return@withContext ActionResult.NotConnected
                ActionResult.entries[agent.act(packageName, action.ordinal)]
            } catch (_: RemoteException) {
                drop(userId)
                ActionResult.Failed
            } catch (_: RuntimeException) {
                ActionResult.Failed
            }
        }

    override suspend fun launch(userId: Int, packageName: String, activity: String?): LaunchResult =
        opener.launch(userId, packageName, activity)

    override suspend fun icon(userId: Int, packageName: String): ByteArray? = withContext(Dispatchers.IO) {
        try {
            when {
                userId == myId -> local.icon(packageName)
                // The badged icon carries the system's own clone or work mark.
                readOnly(userId) ->
                    launcher.getActivityList(packageName, handle(userId)).firstOrNull()?.getBadgedIcon(0)?.toPng()
                else -> links[userId]?.agent?.icon(packageName) ?: local.icon(packageName)
            }
        } catch (_: RemoteException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    override fun changes(): Flow<Unit> = profileEvents(app, packages = true)

    override fun close() {
        links.keys.toList().forEach(::drop)
    }

    private fun drop(userId: Int) {
        val link = links.remove(userId) ?: return
        try {
            app.unbindService(link.connection)
        } catch (_: IllegalArgumentException) {
            // Already unbound.
        }
    }

    private fun ownList(): List<ProfileApp> {
        val openable = launcher.getActivityList(null, handle(myId)).map { it.applicationInfo.packageName }.toSet()
        return local.list().map { it.copy(hasLauncher = it.packageName in openable) }
    }

    /** A clone or work profile. A clone that is not unlocked yet is said so, not shown as empty. */
    private fun profileList(userId: Int): AppList {
        val clone = oem.isCloneUser(userId)
        if (clone) {
            val problem = when (platform.state(userId)) {
                ProfileState.Stopped -> AppsProblem.ProfileStopped
                ProfileState.Locked -> AppsProblem.ProfileLocked
                ProfileState.Unlocked, ProfileState.Unknown -> null
            }
            if (problem != null) return AppList(emptyList(), false, problem, clone = true)
        }
        val here = if (clone) {
            launcher.getActivityList(null, handle(myId)).map { it.applicationInfo.packageName }.toSet()
        } else {
            emptySet()
        }
        return AppList(
            launcherList(userId, clone, here),
            manageable = false,
            launchable = true,
            clone = clone,
            alsoHere = here,
        )
    }

    /** One entry per launcher activity, so each one opens exactly what it shows. */
    private fun launcherList(userId: Int, clone: Boolean, here: Set<String>): List<ProfileApp> {
        val user = handle(userId)
        val found = if (clone) {
            cloneActivities(
                packages = here,
                bulk = { launcher.getActivityList(null, user) },
                ofPackage = { launcher.getActivityList(it, user) },
                key = { it.componentName.flattenToString() },
            )
        } else {
            launcher.getActivityList(null, user).distinctBy { it.componentName }
        }
        return found.map {
            val info = it.applicationInfo
            ProfileApp(
                packageName = info.packageName,
                label = it.label.toString(),
                enabled = launcher.isPackageEnabled(info.packageName, user),
                system = info.flags and ApplicationInfo.FLAG_SYSTEM != 0,
                protected = true,
                activity = it.componentName.className,
            )
        }
    }

    /** Starts the user if needed, waits for it to be affiliated, then binds its agent. */
    @RequiresApi(Build.VERSION_CODES.P)
    private suspend fun agent(userId: Int): IProfileAgent? = connecting.withLock {
        links[userId]?.let { if (it.agent.asBinder().isBinderAlive) return@withLock it.agent }
        drop(userId)
        val user = handle(userId)
        dpm.setAffiliationIds(admin, setOf(AFFILIATION))
        dpm.startUserInBackground(admin, user)
        var ready = false
        for (attempt in 1..TRIES) {
            ready = user in dpm.getBindDeviceAdminTargetUsers(admin)
            if (ready) break
            delay(PAUSE_MILLIS)
        }
        if (!ready) return@withLock null

        val bound = CompletableDeferred<IProfileAgent>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                bound.complete(IProfileAgent.Stub.asInterface(service))
            }

            override fun onServiceDisconnected(name: ComponentName) {
                links.remove(userId)
            }
        }
        val intent = Intent(app, ProfileAgentService::class.java)
        var agent: IProfileAgent? = null
        try {
            if (dpm.bindDeviceAdminServiceAsUser(admin, intent, connection, Context.BIND_AUTO_CREATE, user)) {
                agent = withTimeoutOrNull(BIND_MILLIS) { bound.await() }
            }
        } finally {
            val connected = agent
            if (connected != null) {
                links[userId] = Link(connected, connection)
            } else {
                try {
                    app.unbindService(connection)
                } catch (_: IllegalArgumentException) {
                    // Never bound.
                }
            }
        }
        agent
    }
}
