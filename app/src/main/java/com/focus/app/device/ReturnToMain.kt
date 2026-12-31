package com.focus.app.device

import android.Manifest
import android.app.AlertDialog
import android.app.NotificationManager
import android.app.StatusBarManager
import android.app.admin.DeviceAdminService
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.UserManager
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.focus.app.R

private const val CHANNEL = "return_to_main"

/**
 * The way back from a user that fOCUS made: a Quick Settings tile.
 * Everything here does nothing in the main user or in a user fOCUS does not own.
 */
object ReturnToMain {
    fun inSecondSpace(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        val users = context.getSystemService(UserManager::class.java) ?: return false
        if (users.isSystemUser) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && users.isManagedProfile) return false
        return AndroidSecondSpace(context).state().insideSpace
    }

    fun refresh(context: Context) {
        AndroidSecondSpace(context).allowLogout()
        if (!inSecondSpace(context)) return
        try {
            // Off in the manifest, so the main user never sees a tile that could do nothing.
            context.packageManager.setComponentEnabledSetting(
                ComponentName(context, ReturnTileService::class.java),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )
            allowNotifications(context)
            removeOldNotification(context)
        } catch (_: RuntimeException) {
            // The buttons inside fOCUS still work; the next start tries again.
        }
    }

    /**
     * Android 13+ asks the person once and stays quiet if the tile is already there. Needs a visible
     * activity. Older versions have no such request: the tile is added from the Quick Settings editor.
     */
    fun askForTile(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !inSecondSpace(context)) return
        context.getSystemService(StatusBarManager::class.java)?.requestAddTileService(
            ComponentName(context, ReturnTileService::class.java),
            context.getString(R.string.return_main),
            Icon.createWithResource(context, R.drawable.ic_back),
            context.mainExecutor,
        ) { }
    }

    /** As Profile Owner of this user, so nobody has to answer a permission dialog here. */
    private fun allowNotifications(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val dpm = context.getSystemService(DevicePolicyManager::class.java) ?: return
        dpm.setPermissionGrantState(
            ComponentName(context, FocusDeviceAdminReceiver::class.java),
            context.packageName,
            Manifest.permission.POST_NOTIFICATIONS,
            DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED,
        )
    }

    /** Removes the standing notification an older version posted: deleting its channel cancels it. */
    private fun removeOldNotification(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.deleteNotificationChannel(CHANNEL)
    }

    fun go(context: Context) {
        if (!AndroidSecondSpace(context).returnToMain()) {
            Toast.makeText(context, R.string.space_failed, Toast.LENGTH_LONG).show()
        }
    }
}

class ReturnTileService : TileService() {
    override fun onStartListening() {
        qsTile?.apply {
            state = Tile.STATE_ACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        if (isLocked) unlockAndRun { confirm() } else confirm()
    }

    private fun confirm() {
        showDialog(
            AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage(R.string.switch_confirm_message)
                .setPositiveButton(R.string.profile_switch) { _, _ -> ReturnToMain.go(this) }
                .setNegativeButton(R.string.action_cancel, null)
                .create(),
        )
    }
}

/** Android binds this while a user fOCUS owns is running, so the way back is there without opening fOCUS. */
class ReturnAdminService : DeviceAdminService() {
    override fun onCreate() {
        super.onCreate()
        ProfileAgentService.affiliate(this)
        ReturnToMain.refresh(this)
    }
}
