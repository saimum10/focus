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

    /** Android tells no app another user's name, so fOCUS keeps its own, by serial number. */
    private val labels get() = context.getSharedPreferences("space_names", Context.MODE_PRIVATE)

    fun nameOf(serial: Long): String? = labels.getString(serial.toString(), null)

    override fun rename(id: Long, name: String) {
        if (name.isNotBlank()) labels.edit().putString(id.toString(), name.trim()).apply()
    }

    override fun state(): SpaceState {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return SpaceState()
        return try {
            when {
                dpm.isDeviceOwnerApp(context.packageName) -> {
                    val found = dpm.getSecondaryUsers(admin).map { users.getSerialNumberForUser(it) }
                    SpaceState(
                        canManage = true,
                        spaces = found,
                        names = found.mapNotNull { id -> nameOf(id)?.let { id to it } }.toMap(),
                    )
                }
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

    /** A secondary user made as Device Owner. Throws what the system throws. */
    @RequiresApi(Build.VERSION_CODES.P)
    internal fun createUser(name: String): UserHandle? {
        dpm.setAffiliationIds(admin, setOf(AFFILIATION))
        // Android's own "End session" in users like this one, beside what fOCUS shows there.
        dpm.setLogoutEnabled(admin, true)
        val flags = DevicePolicyManager.SKIP_SETUP_WIZARD or DevicePolicyManager.LEAVE_ALL_SYSTEM_APPS_ENABLED
        val user = dpm.createAndManageUser(admin, name, admin, null, flags)
        if (user != null) rename(users.getSerialNumberForUser(user), name)
        return user
    }

    /** For users made before this was switched on at creation. Does nothing without Device Owner. */
    fun allowLogout() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        try {
            if (dpm.isDeviceOwnerApp(context.packageName)) dpm.setLogoutEnabled(admin, true)
        } catch (_: SecurityException) {
            // Ownership just changed: the next start tries again.
        }
    }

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
}
