package com.focus.app.device

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import com.focus.app.domain.LaunchPlatform
import com.focus.app.domain.ProfileState

private const val UIDS_PER_USER = 100_000

/**
 * The public [LauncherApps] path that the launcher uses for another profile. It needs no permission,
 * and the system allows it only between a user and its own profiles.
 */
internal class AndroidLaunch(context: Context) : LaunchPlatform {
    private val app = context.applicationContext
    private val users get() = app.getSystemService(UserManager::class.java)
    private val launcher get() = app.getSystemService(LauncherApps::class.java)

    override val ownUserId = Process.myUid() / UIDS_PER_USER

    private fun handle(userId: Int): UserHandle = UserHandle.getUserHandleForUid(userId * UIDS_PER_USER)

    override fun isProfileOfOwnUser(userId: Int) = userId != ownUserId && handle(userId) in users.userProfiles

    override fun isPaused(userId: Int) = users.isQuietModeEnabled(handle(userId))

    override fun state(userId: Int): ProfileState = try {
        val user = handle(userId)
        when {
            !users.isUserRunning(user) -> ProfileState.Stopped
            users.isUserUnlocked(user) -> ProfileState.Unlocked
            else -> ProfileState.Locked
        }
    } catch (_: SecurityException) {
        ProfileState.Unknown
    }

    override fun isInstalled(userId: Int, packageName: String) = try {
        launcher.getApplicationInfo(packageName, 0, handle(userId))
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    override fun isEnabled(userId: Int, packageName: String) =
        launcher.isPackageEnabled(packageName, handle(userId))

    override fun activities(userId: Int, packageName: String) =
        launcher.getActivityList(packageName, handle(userId)).map { it.componentName.className }

    override fun start(userId: Int, packageName: String, activity: String): Boolean = try {
        val component = ComponentName(packageName, activity)
        if (userId == ownUserId) {
            app.startActivity(
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .setComponent(component)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
            )
        } else {
            launcher.startMainActivity(component, handle(userId), null, null)
        }
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}
