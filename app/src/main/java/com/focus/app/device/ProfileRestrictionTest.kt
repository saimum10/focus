package com.focus.app.device

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.UserManager
import android.util.Log

private const val TAG = "DPM_TEST"

/**
 * Temporary test: tries to clear the "no managed profile" and "no clone profile" restrictions
 * while fOCUS stays Device Owner. `clearUserRestriction` removes only what this admin set, so a
 * call that returns normally proves nothing: each result is read back and logged.
 */
object ProfileRestrictionTest {
    fun run(context: Context) {
        try {
            val dpm = context.getSystemService(DevicePolicyManager::class.java)
            val users = context.getSystemService(UserManager::class.java)
            if (dpm == null || users == null) {
                Log.e(TAG, "Skipped: DevicePolicyManager or UserManager is unavailable")
                return
            }
            if (!dpm.isDeviceOwnerApp(context.packageName)) {
                Log.w(TAG, "Skipped: ${context.packageName} is not Device Owner")
                return
            }
            val admin = ComponentName(context, FocusDeviceAdminReceiver::class.java)
            val cloneKey = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                UserManager.DISALLOW_ADD_CLONE_PROFILE
            } else {
                "no_add_clone_profile"
            }
            Log.i(TAG, "Device Owner confirmed, SDK ${Build.VERSION.SDK_INT}")
            clear(dpm, users, admin, UserManager.DISALLOW_ADD_MANAGED_PROFILE)
            clear(dpm, users, admin, cloneKey)
        } catch (e: SecurityException) {
            Log.e(TAG, "SecurityException: ${e.message}", e)
        } catch (e: Exception) {
            Log.e(TAG, "Error: ${e.javaClass.name}: ${e.message}", e)
        }
    }

    /** One try block per restriction, so a failure on the first does not skip the second. */
    private fun clear(dpm: DevicePolicyManager, users: UserManager, admin: ComponentName, key: String) {
        try {
            val before = users.hasUserRestriction(key)
            dpm.clearUserRestriction(admin, key)
            val after = users.hasUserRestriction(key)
            val setByUs = dpm.getUserRestrictions(admin).getBoolean(key)
            val state = "before=$before after=$after setByThisAdmin=$setByUs"
            if (after) {
                Log.w(TAG, "$key: call returned, but STILL RESTRICTED ($state)")
            } else {
                Log.i(TAG, "$key: SUCCESS, not restricted ($state)")
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "$key: SecurityException: ${e.message}", e)
        } catch (e: Exception) {
            Log.e(TAG, "$key: ${e.javaClass.name}: ${e.message}", e)
        }
    }
}
