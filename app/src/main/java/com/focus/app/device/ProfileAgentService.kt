package com.focus.app.device

import android.app.Service
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.UserManager
import com.focus.app.domain.ProfileAppAction

/**
 * Runs in a user that fOCUS owns. Only the system can bind it (BIND_DEVICE_ADMIN), on behalf of
 * fOCUS as Device Owner in the main user, and only between affiliated users.
 */
class ProfileAgentService : Service() {
    private val apps by lazy { LocalApps(this) }

    private val binder = object : IProfileAgent.Stub() {
        override fun listApps(): Array<String> = apps.list().map { it.encode() }.toTypedArray()

        override fun icon(packageName: String): ByteArray? = apps.icon(packageName)

        override fun act(packageName: String, action: Int): Int =
            apps.act(packageName, ProfileAppAction.entries[action]).ordinal
    }

    override fun onBind(intent: Intent?): IBinder = binder

    companion object {
        /** Inside a user fOCUS made, joins it to the main user. Does nothing anywhere else. */
        fun affiliate(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val dpm = context.getSystemService(DevicePolicyManager::class.java) ?: return
            val users = context.getSystemService(UserManager::class.java) ?: return
            try {
                if (users.isSystemUser || !dpm.isProfileOwnerApp(context.packageName)) return
                val admin = ComponentName(context, FocusDeviceAdminReceiver::class.java)
                dpm.setAffiliationIds(admin, setOf(AFFILIATION))
            } catch (_: SecurityException) {
                // Not ours to manage.
            }
        }
    }
}
