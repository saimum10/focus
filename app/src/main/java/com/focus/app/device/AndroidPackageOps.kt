package com.focus.app.device

import android.app.ActivityManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.*
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.*
import com.focus.app.domain.*

class AndroidPackageOps(context: Context, private val control: AndroidDeviceControl) : PackageOps {
    private val app = context.applicationContext
    private val admin = ComponentName(app, FocusDeviceAdminReceiver::class.java)
    private val dpm get() = app.getSystemService(DevicePolicyManager::class.java)!!

    private fun info(p: String): ApplicationInfo? = try {
        app.packageManager.getApplicationInfo(p, 0)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    override fun isSystem(packageName: String) =
        (info(packageName)?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM != 0

    override fun remove(packageName: String, method: RemoveMethod): Boolean = try {
        when (method) {
            RemoveMethod.Uninstall -> {
                val result = PendingIntent.getBroadcast(
                    app, packageName.hashCode(),
                    Intent("com.focus.app.UNINSTALL_RESULT").setPackage(app.packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0),
                )
                app.packageManager.packageInstaller.uninstall(packageName, result.intentSender)
                var tries = 0
                while (info(packageName) != null && tries++ < 20) Thread.sleep(500)
                info(packageName) == null
            }
            RemoveMethod.ShizukuUninstall -> {
                control.shizuku.systemPackage(packageName, restore = false)
                info(packageName) == null
            }
            RemoveMethod.OwnerDisable ->
                dpm.setApplicationHidden(admin, packageName, true) && dpm.isApplicationHidden(admin, packageName)
        }
    } catch (_: Exception) {
        false
    }

    override fun restore(packageName: String, method: RemoveMethod): Boolean = try {
        when (method) {
            RemoveMethod.OwnerDisable -> {
                dpm.setApplicationHidden(admin, packageName, false)
                !dpm.isApplicationHidden(admin, packageName)
            }
            RemoveMethod.ShizukuUninstall -> {
                control.shizuku.systemPackage(packageName, restore = true)
                info(packageName) != null
            }
            RemoveMethod.Uninstall -> false
        }
    } catch (_: Exception) {
        false
    }

    override fun health(): DeviceHealth {
        val disk = StatFs(Environment.getDataDirectory().path)
        val ram = ActivityManager.MemoryInfo()
        app.getSystemService(ActivityManager::class.java)?.getMemoryInfo(ram)
        val battery = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        fun extra(key: String) = battery?.getIntExtra(key, 0) ?: 0
        return DeviceHealth(
            disk.availableBytes, disk.totalBytes, ram.availMem, ram.totalMem,
            extra(BatteryManager.EXTRA_LEVEL) * 100 / extra(BatteryManager.EXTRA_SCALE).coerceAtLeast(1),
            extra(BatteryManager.EXTRA_TEMPERATURE) / 10f,
            extra(BatteryManager.EXTRA_HEALTH) == BatteryManager.BATTERY_HEALTH_GOOD,
            extra(BatteryManager.EXTRA_PLUGGED) != 0,
            Build.VERSION.RELEASE, Build.VERSION.SECURITY_PATCH,
            control.isOwner(), control.gateway.state() == ShizukuState.Granted,
        )
    }
}
