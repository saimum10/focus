package com.focus.app.device

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.util.Log

private const val TAG = "DPM_TEST"
private const val OWNER_NAME = "SAIMUM"

/** Shows the owner's name in Android's "This device belongs to …" notice and on the lock screen. */
object OwnerName {
    fun apply(context: Context) {
        try {
            val dpm = context.getSystemService(DevicePolicyManager::class.java) ?: return
            if (!dpm.isDeviceOwnerApp(context.packageName)) return
            val admin = ComponentName(context, FocusDeviceAdminReceiver::class.java)
            dpm.setOrganizationName(admin, OWNER_NAME)
            dpm.setDeviceOwnerLockScreenInfo(admin, OWNER_NAME)
            Log.i(TAG, "Owner name set to $OWNER_NAME")
        } catch (e: SecurityException) {
            Log.e(TAG, "Owner name: SecurityException: ${e.message}", e)
        } catch (e: Exception) {
            Log.e(TAG, "Owner name: ${e.javaClass.name}: ${e.message}", e)
        }
    }
}
