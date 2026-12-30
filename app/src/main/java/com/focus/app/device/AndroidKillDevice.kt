package com.focus.app.device

import android.app.WallpaperManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import com.focus.app.domain.KillAppState
import com.focus.app.domain.KillDevice
import com.focus.app.domain.ShizukuState

/** Shares [control]'s Shizuku connection; a second one would compete for the same user service. */
class AndroidKillDevice(context: Context, private val control: AndroidDeviceControl) : KillDevice {
    private val app = context.applicationContext

    override val build: String = Build.FINGERPRINT

    override fun isOwner(): Boolean = control.isOwner()

    override fun shizukuReady(): Boolean = control.gateway.state() == ShizukuState.Granted

    override fun state(packageName: String): KillAppState? = try {
        val info = if (Build.VERSION.SDK_INT >= 33) {
            app.packageManager.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
        } else {
            app.packageManager.getApplicationInfo(packageName, 0)
        }
        KillAppState(
            system = info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0,
            stopped = info.flags and ApplicationInfo.FLAG_STOPPED != 0,
            suspended = info.flags and ApplicationInfo.FLAG_SUSPENDED != 0,
        )
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    override fun forceStop(packages: Set<String>) = control.shizuku.forceStop(packages)

    override fun setSuspended(packages: Set<String>, suspended: Boolean): Set<String> =
        // Never through Shizuku: this method is the Device Owner one.
        if (isOwner()) control.setSuspended(packages, suspended) else packages

    override fun processIds(packages: Set<String>): Map<String, Set<Int>> = control.shizuku.processIds(packages)

    override fun inCall(): Boolean {
        val mode = app.getSystemService(AudioManager::class.java)?.mode ?: return false
        return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE
    }

    override fun wallpaperPackage(): String? = try {
        WallpaperManager.getInstance(app).wallpaperInfo?.packageName
    } catch (_: RuntimeException) {
        null
    }
}
