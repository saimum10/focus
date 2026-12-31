package com.focus.app.device

import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import com.focus.app.domain.*
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val SHIZUKU = "moe.shizuku.privileged.api"
private const val ICON_PIXELS = 96
private const val UNINSTALL_SECONDS = 60L

internal fun Drawable.toPng(): ByteArray {
    val bitmap = Bitmap.createBitmap(ICON_PIXELS, ICON_PIXELS, Bitmap.Config.ARGB_8888)
    setBounds(0, 0, ICON_PIXELS, ICON_PIXELS)
    draw(Canvas(bitmap))
    return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
}

/** The apps of the user this process runs in. Changes need fOCUS to own that user. */
internal class LocalApps(context: Context) {
    private val app = context.applicationContext
    private val pm get() = app.packageManager
    private val dpm get() = app.getSystemService(DevicePolicyManager::class.java)
    private val admin = ComponentName(app, FocusDeviceAdminReceiver::class.java)

    private fun protectedPackages(): Set<String> {
        val essential = listOf(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            Intent(Settings.ACTION_SETTINGS),
            Intent(Intent.ACTION_DIAL),
        ).flatMap { intent -> pm.queryIntentActivities(intent, 0).map { it.activityInfo.packageName } }
        return essential.toSet() + setOf(app.packageName, SHIZUKU, "android", "com.android.systemui")
    }

    private fun hidden(packageName: String) = try {
        dpm.isApplicationHidden(admin, packageName)
    } catch (_: SecurityException) {
        false
    }

    /** Apps fOCUS may see (launcher apps and those in the manifest queries), disabled ones included. */
    @Suppress("DEPRECATION")
    fun list(): List<ProfileApp> {
        val guarded = protectedPackages()
        return pm.getInstalledApplications(PackageManager.MATCH_UNINSTALLED_PACKAGES)
            .filter { it.flags and ApplicationInfo.FLAG_INSTALLED != 0 }
            .map {
                ProfileApp(
                    packageName = it.packageName,
                    label = it.loadLabel(pm).toString(),
                    enabled = it.enabled && !hidden(it.packageName),
                    system = it.flags and ApplicationInfo.FLAG_SYSTEM != 0,
                    protected = it.packageName in guarded,
                )
            }
    }

    @Suppress("DEPRECATION")
    fun icon(packageName: String): ByteArray? = try {
        pm.getApplicationInfo(packageName, PackageManager.MATCH_UNINSTALLED_PACKAGES).loadIcon(pm).toPng()
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    fun act(packageName: String, action: ProfileAppAction): ActionResult {
        val users = app.getSystemService(UserManager::class.java)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || users.isSystemUser ||
            !dpm.isProfileOwnerApp(app.packageName)
        ) return ActionResult.NotConnected
        val removing = action == ProfileAppAction.Uninstall || action == ProfileAppAction.Disable
        if (removing && packageName in protectedPackages()) return ActionResult.Protected
        val done = try {
            when (action) {
                ProfileAppAction.Install -> dpm.installExistingPackage(admin, packageName)
                ProfileAppAction.Enable -> dpm.setApplicationHidden(admin, packageName, false)
                ProfileAppAction.Disable -> dpm.setApplicationHidden(admin, packageName, true)
                ProfileAppAction.Uninstall -> uninstall(packageName)
            }
        } catch (_: RuntimeException) {
            false
        }
        return if (done) ActionResult.Done else ActionResult.Failed
    }

    /** Silent for a profile owner. Waits for the system's answer. */
    private fun uninstall(packageName: String): Boolean {
        val action = "${app.packageName}.UNINSTALLED.${SystemClock.elapsedRealtimeNanos()}"
        val latch = CountDownLatch(1)
        var status = PackageInstaller.STATUS_FAILURE
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                latch.countDown()
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            app.registerReceiver(receiver, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
        } else {
            app.registerReceiver(receiver, IntentFilter(action))
        }
        try {
            val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val result = PendingIntent.getBroadcast(app, 0, Intent(action).setPackage(app.packageName), mutable)
            pm.packageInstaller.uninstall(packageName, result.intentSender)
            latch.await(UNINSTALL_SECONDS, TimeUnit.SECONDS)
        } finally {
            app.unregisterReceiver(receiver)
        }
        return status == PackageInstaller.STATUS_SUCCESS
    }
}
