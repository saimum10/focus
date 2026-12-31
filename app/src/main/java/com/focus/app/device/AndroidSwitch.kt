package com.focus.app.device

import android.annotation.SuppressLint
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.UserHandle
import android.os.UserManager
import com.focus.app.domain.CapabilityStatus
import com.focus.app.domain.ShizukuState
import com.focus.app.domain.SwitchPlatform
import java.io.IOException

private const val UIDS_PER_USER = 100_000
private const val MAIN_USER = 0

/**
 * User switching through the Device Owner API or, where the person allowed it, Shizuku.
 * No hidden API and no reflection.
 */
internal class AndroidSwitch(
    context: Context,
    private val gateway: ShizukuGateway,
    private val secondSpace: AndroidSecondSpace,
) : SwitchPlatform {
    private val app = context.applicationContext
    private val dpm get() = app.getSystemService(DevicePolicyManager::class.java)
    private val users get() = app.getSystemService(UserManager::class.java)
    private val admin = ComponentName(app, FocusDeviceAdminReceiver::class.java)
    private val shell = ProfileShell(gateway.transport)
    private val profile = AndroidLaunch(app)

    override val ownUserId = profile.ownUserId

    private fun handle(userId: Int): UserHandle = UserHandle.getUserHandleForUid(userId * UIDS_PER_USER)

    private fun hasShell() = gateway.state() == ShizukuState.Granted

    private fun isOwner() = dpm.isDeviceOwnerApp(app.packageName)

    override fun canReturnToMain(): Boolean =
        ownUserId != MAIN_USER &&
            !(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && users.isManagedProfile) &&
            secondSpace.state().insideSpace

    override fun userSwitchCapability(userId: Int): CapabilityStatus = when {
        userId == MAIN_USER && canReturnToMain() -> CapabilityStatus.AVAILABLE
        hasShell() -> CapabilityStatus.AVAILABLE
        ownUserId != MAIN_USER -> CapabilityStatus.UNSUPPORTED
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && isOwner() -> CapabilityStatus.AVAILABLE
        else -> CapabilityStatus.REQUIRES_DEVICE_OWNER
    }

    override fun switchTo(userId: Int): String? = attempt {
        when {
            userId == MAIN_USER && canReturnToMain() -> {
                if (!secondSpace.returnToMain()) return "The system refused"
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && isOwner() -> {
                if (!dpm.switchUser(admin, handle(userId))) return "The system refused"
            }
            else -> shell.switchUser(userId)
        }
    }

    override fun isOnScreen(userId: Int): Boolean? {
        if (hasShell()) {
            try {
                shell.currentUser()?.let { return it == userId }
            } catch (_: IOException) {
                // Fall through to what the public API can tell.
            }
        }
        // Without the shell only "this user left the screen" can be seen.
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && userId != ownUserId) {
            !users.isUserForeground
        } else {
            null
        }
    }

    override fun isProfileOfOwnUser(userId: Int) = profile.isProfileOfOwnUser(userId)

    override fun isPaused(userId: Int) = profile.isPaused(userId)

    override fun state(userId: Int) = profile.state(userId)

    /** Android lets the default launcher do this; anything else gets a SecurityException. */
    @SuppressLint("MissingPermission")
    override fun turnOn(userId: Int): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && users.requestQuietModeEnabled(false, handle(userId))

    override fun canStartProfile() = hasShell()

    override fun startProfile(userId: Int): String? = attempt { shell.startUser(userId) }

    private inline fun attempt(work: () -> Unit): String? = try {
        work()
        null
    } catch (e: IOException) {
        e.message ?: e.javaClass.simpleName
    } catch (e: RuntimeException) {
        e.message ?: e.javaClass.simpleName
    }
}
