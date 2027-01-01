package com.focus.app.device

import android.annotation.SuppressLint
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.os.Build
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import com.focus.app.domain.*
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

private const val UIDS_PER_USER = 100_000
private const val MAX_USER_ID = 999

/**
 * Users and profiles through the public APIs, plus Shizuku where the person allowed it.
 * No hidden API and no reflection.
 */
internal class AndroidProfiles(
    context: Context,
    private val gateway: ShizukuGateway,
    private val secondSpace: AndroidSecondSpace,
    private val oem: OplusMultiAppCompat,
) : ProfilePlatform {
    private val app = context.applicationContext
    private val dpm get() = app.getSystemService(DevicePolicyManager::class.java)
    private val users get() = app.getSystemService(UserManager::class.java)
    private val admin = ComponentName(app, FocusDeviceAdminReceiver::class.java)
    private val shell = ProfileShell(gateway.transport)
    private val myId = Process.myUid() / UIDS_PER_USER

    private fun handle(userId: Int): UserHandle = UserHandle.getUserHandleForUid(userId * UIDS_PER_USER)

    /** Found by comparing handles, because the id itself has no public getter. */
    private fun idOf(user: UserHandle): Int? = (0..MAX_USER_ID).firstOrNull { handle(it) == user }

    private fun isOwner() = dpm.isDeviceOwnerApp(app.packageName)

    private fun hasShell() = gateway.state() == ShizukuState.Granted

    private fun ownerCanManage() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && isOwner()

    override fun capabilities(): ProfileCapabilities {
        val shellReady = hasShell()
        // Managing users is offered from the main user only.
        fun pick(available: Boolean, otherwise: CapabilityStatus) = when {
            myId != 0 -> CapabilityStatus.UNSUPPORTED
            available -> CapabilityStatus.AVAILABLE
            else -> otherwise
        }
        val ownerOrShell = shellReady || ownerCanManage()
        return ProfileCapabilities(
            listAllUsers = if (shellReady) CapabilityStatus.AVAILABLE else CapabilityStatus.REQUIRES_PRIVILEGED_PERMISSION,
            createFullUser = pick(ownerOrShell, CapabilityStatus.REQUIRES_DEVICE_OWNER),
            createManagedProfile = pick(shellReady, CapabilityStatus.REQUIRES_PRIVILEGED_PERMISSION),
            createCloneProfile = CapabilityStatus.REQUIRES_OEM_API,
            removeUser = pick(ownerOrShell, CapabilityStatus.REQUIRES_DEVICE_OWNER),
        )
    }

    override fun serialOf(userId: Int): Long = users.getSerialNumberForUser(handle(userId))

    override fun list(): ProfileListing {
        if (!hasShell()) return publicList(error = null)
        return try {
            val found = shell.list()
            val details = shell.details(found.map { it.id })
            oem.learn(found.associate { it.id to it.type })
            // Extra information: the list is still good without it.
            val parents = try {
                shell.parents()
            } catch (_: IOException) {
                emptyMap()
            }
            ProfileListing(
                profiles = found.map {
                    val more = details.getValue(it.id)
                    ProfileInfo(
                        it.id, serialOf(it.id), secondSpace.nameOf(serialOf(it.id)) ?: it.name, it.type, more.state, it.id == myId, more.apps, more.userApps,
                        parentId = parents[it.id],
                    )
                },
                complete = true,
            )
        } catch (e: IOException) {
            publicList(error = e.message)
        }
    }

    /** What an ordinary app (or a Device Owner) is allowed to see. Anything refused stays unknown. */
    @SuppressLint("MissingPermission")
    private fun publicList(error: String?): ProfileListing {
        val secondary = if (ownerCanManage()) {
            try {
                dpm.getSecondaryUsers(admin)
            } catch (_: SecurityException) {
                emptyList()
            }
        } else {
            emptyList()
        }
        val launcher = app.getSystemService(LauncherApps::class.java)
        val profiles = (users.userProfiles + secondary).distinct().mapNotNull { user ->
            val id = idOf(user) ?: return@mapNotNull null
            val state = try {
                when {
                    !users.isUserRunning(user) -> ProfileState.Stopped
                    users.isUserUnlocked(user) -> ProfileState.Unlocked
                    else -> ProfileState.Locked
                }
            } catch (_: SecurityException) {
                ProfileState.Unknown
            }
            val apps = try {
                launcher.getActivityList(null, user).map { it.applicationInfo.packageName }.distinct().size.takeIf { it > 0 }
            } catch (_: SecurityException) {
                null
            }
            val type = when {
                id == 0 -> ProfileType.Owner
                user in secondary -> ProfileType.FullUser
                oem.isCloneUser(id) -> ProfileType.Clone
                else -> ProfileType.Unknown
            }
            // Seen from the main user, every other handle in userProfiles is one of its profiles.
            val parent = if (myId == 0 && id != 0 && user in users.userProfiles) 0 else null
            val serial = users.getSerialNumberForUser(user)
            ProfileInfo(id, serial, secondSpace.nameOf(serial), type, state, id == myId, apps, parentId = parent)
        }
        return ProfileListing(profiles, complete = false, error = error)
    }

    override fun create(type: NewProfileType, name: String): CreateOutcome = try {
        if (type == NewProfileType.FullUser && ownerCanManage()) {
            val id = secondSpace.createUser(name)?.let(::idOf)
            if (id == null) CreateOutcome.Refused("No user was created") else CreateOutcome.Created(id)
        } else {
            CreateOutcome.Created(shell.create(type, name, myId))
        }
    } catch (e: IOException) {
        CreateOutcome.Refused(e.message ?: e.javaClass.simpleName)
    } catch (e: RuntimeException) {
        CreateOutcome.Refused(e.message ?: e.javaClass.simpleName)
    }

    override fun remove(profile: ProfileInfo): String? = try {
        if (profile.type == ProfileType.FullUser && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && isOwner()) {
            if (dpm.removeUser(admin, handle(profile.userId))) null else "The system refused"
        } else {
            shell.remove(profile.userId)
            null
        }
    } catch (e: IOException) {
        e.message ?: e.javaClass.simpleName
    } catch (e: RuntimeException) {
        e.message ?: e.javaClass.simpleName
    }

    /** Device Owner first (full users, Android 9+), otherwise the shell through Shizuku. */
    override fun stop(profile: ProfileInfo): String? = try {
        val byOwner = if (profile.type == ProfileType.FullUser && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && isOwner()) {
            dpm.stopUser(admin, handle(profile.userId))
        } else {
            null
        }
        when {
            byOwner == UserManager.USER_OPERATION_SUCCESS -> null
            hasShell() -> {
                shell.stop(profile.userId)
                null
            }
            byOwner != null -> "The system refused (code $byOwner)"
            else -> "Stopping this user needs Shizuku"
        }
    } catch (e: IOException) {
        e.message ?: e.javaClass.simpleName
    } catch (e: RuntimeException) {
        e.message ?: e.javaClass.simpleName
    }

    /** Profile broadcasts, plus the user events Android sends to a Device Owner. Collected while the screen is open. */
    override fun changes(): Flow<Unit> = merge(profileEvents(app, packages = false), ProfileEventBus.events.map { })
}
