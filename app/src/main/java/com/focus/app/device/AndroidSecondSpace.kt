package com.focus.app.device

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.UserHandle
import android.os.UserManager
import androidx.annotation.RequiresApi
import com.focus.app.domain.SecondSpace
import com.focus.app.domain.SpaceState

/** Both users share this id, which lets the space switch back to the main user. */
internal const val AFFILIATION = "focus-second-space"

class AndroidSecondSpace(private val context: Context) : SecondSpace {
    private val dpm get() = context.getSystemService(DevicePolicyManager::class.java)
    private val users get() = context.getSystemService(UserManager::class.java)
    private val admin = ComponentName(context, FocusDeviceAdminReceiver::class.java)

    override fun state(): SpaceState {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return SpaceState()
        return try {
            when {
                dpm.isDeviceOwnerApp(context.packageName) -> SpaceState(
                    canManage = true,
                    spaces = dpm.getSecondaryUsers(admin).map { users.getSerialNumberForUser(it) },
                )
                dpm.isProfileOwnerApp(context.packageName) && !users.isSystemUser -> {
                    // Set here because this is the first code sure to run inside the new user.
                    dpm.setAffiliationIds(admin, setOf(AFFILIATION))
                    SpaceState(insideSpace = true)
                }
                else -> SpaceState()
            }
        } catch (_: SecurityException) {
            SpaceState()
        }
    }

    override fun create(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return "Android 9+"
        return try {
            if (createUser("fOCUS space") == null) "No user was created" else null
        } catch (e: RuntimeException) {
            e.message ?: e.javaClass.simpleName
        }
    }

    /** A secondary user made as Device Owner. Throws what the system throws. */
    @RequiresApi(Build.VERSION_CODES.P)
    internal fun createUser(name: String): UserHandle? {
        dpm.setAffiliationIds(admin, setOf(AFFILIATION))
        val flags = DevicePolicyManager.SKIP_SETUP_WIZARD or DevicePolicyManager.LEAVE_ALL_SYSTEM_APPS_ENABLED
        return dpm.createAndManageUser(admin, name, admin, null, flags)
    }

    override fun enter(id: Long): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && onSpace(id) { dpm.switchUser(admin, it) }

    override fun delete(id: Long): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && onSpace(id) { dpm.removeUser(admin, it) }

    override fun returnToMain(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        return try {
            dpm.logoutUser(admin) == UserManager.USER_OPERATION_SUCCESS
        } catch (_: SecurityException) {
            false
        }
    }

    override fun lockSwitching(locked: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        try {
            if (!dpm.isDeviceOwnerApp(context.packageName)) return
            if (locked) {
                dpm.addUserRestriction(admin, UserManager.DISALLOW_USER_SWITCH)
            } else {
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_USER_SWITCH)
            }
        } catch (_: SecurityException) {
            // Ownership just changed, or the system refused: the session itself goes on.
        }
    }

    private fun onSpace(id: Long, work: (UserHandle) -> Boolean): Boolean {
        val user = users.getUserForSerialNumber(id) ?: return false
        return try {
            work(user)
        } catch (_: SecurityException) {
            false
        }
    }
}
