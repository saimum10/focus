package com.focus.app.device

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.focus.app.R
import com.focus.app.domain.AppKillerHolder
import com.focus.app.domain.ScreenOffKillControl

/**
 * Screen off is only delivered to a running process, so "kill on screen off" needs a foreground
 * service with its notification. It runs only while the setting is on.
 */
class ScreenOffKillService : Service() {
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (intent?.action != Intent.ACTION_SCREEN_OFF) return
            // Keeps the CPU awake while the commands run; released by the time limit.
            getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "focus:kill")
                ?.acquire(WAKE_MILLIS)
            (applicationContext as? AppKillerHolder)?.appKiller?.killOnScreenOff()
        }
    }

    override fun onCreate() {
        super.onCreate()
        ContextCompat.registerReceiver(
            this, receiver, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.kill_screen_off), NotificationManager.IMPORTANCE_MIN),
        )
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE)
        }
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_tab_device)
            .setContentTitle(getString(R.string.kill_screen_off))
            .setContentText(getString(R.string.kill_service_text))
            .setContentIntent(open)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(ID, notification)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        unregisterReceiver(receiver)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private companion object {
        const val CHANNEL = "screen_off_kill"
        const val ID = 42
        const val WAKE_MILLIS = 30_000L
    }
}

class AndroidScreenOffKillControl(context: Context) : ScreenOffKillControl {
    private val app = context.applicationContext

    override fun sync(enabled: Boolean): Boolean {
        val intent = Intent(app, ScreenOffKillService::class.java)
        if (!enabled) {
            app.stopService(intent)
            return true
        }
        return try {
            app.startForegroundService(intent) != null
        } catch (_: RuntimeException) {
            false // Android 12+ refuses some starts from the background.
        }
    }
}
