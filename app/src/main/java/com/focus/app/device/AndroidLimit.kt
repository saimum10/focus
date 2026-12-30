package com.focus.app.device

import android.app.*
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.*
import android.provider.Settings
import com.focus.app.R
import com.focus.app.domain.*
import kotlinx.coroutines.*
import java.time.Instant
import java.time.ZoneId

private const val INFO = "limit"
private const val ALERT = "limit_warning"

private fun Context.channel(id: String, importance: Int) = getSystemService(NotificationManager::class.java)
    ?.createNotificationChannel(NotificationChannel(id, getString(R.string.limit_title), importance))

private fun Context.note(id: String, text: String) = Notification.Builder(this, id)
    .setSmallIcon(R.drawable.ic_tab_device).setContentTitle(getString(R.string.limit_title)).setContentText(text).build()

class AndroidLimitPlatform(context: Context, private val control: AndroidDeviceControl) : LimitPlatform {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("limit", Context.MODE_PRIVATE)

    override fun time(): TrustedTime {
        val elapsed = SystemClock.elapsedRealtime()
        val boot = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, 0)
        val wall = if (prefs.getInt("boot", -1) == boot) {
            prefs.getLong("anchor", 0) + elapsed
        } else {
            maxOf(System.currentTimeMillis(), prefs.getLong("seen", 0))
        }
        prefs.edit().putInt("boot", boot).putLong("anchor", wall - elapsed).putLong("seen", wall).commit()
        val zone = ZoneId.systemDefault()
        val date = Instant.ofEpochMilli(wall).atZone(zone).toLocalDate()
        return TrustedTime(wall, date.toEpochDay(), date.atStartOfDay(zone).toInstant().toEpochMilli())
    }

    private fun list(key: String, fallback: List<Int>) =
        prefs.getString(key, null)?.split(',')?.map { it.toInt() }?.takeIf { it.size == 7 } ?: fallback

    override fun load(): LimitState {
        val now = list("now", List(7) { 0 })
        return LimitState(now, list("next", now), prefs.getLong("day", 0))
    }

    override fun save(state: LimitState) = prefs.edit().putString("now", state.now.joinToString(","))
        .putString("next", state.next.joinToString(",")).putLong("day", state.day).commit()

    override fun owned(): Set<String> = prefs.getStringSet("owned", null).orEmpty().toSet()

    override fun saveOwned(packages: Set<String>) = prefs.edit().putStringSet("owned", packages).commit()

    override fun events(from: Long, to: Long): List<LimitEvent>? {
        val ops = app.getSystemService(AppOpsManager::class.java) ?: return null
        @Suppress("DEPRECATION")
        val mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), app.packageName)
        if (mode != AppOpsManager.MODE_ALLOWED) return null
        val events = app.getSystemService(UsageStatsManager::class.java)?.queryEvents(from, to) ?: return null
        val result = ArrayList<LimitEvent>()
        val e = UsageEvents.Event()
        while (events.getNextEvent(e)) {
            val resumed = when (e.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> true
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> false
                UsageEvents.Event.SCREEN_NON_INTERACTIVE, UsageEvents.Event.DEVICE_SHUTDOWN -> null
                else -> continue
            }
            result += LimitEvent(e.timeStamp, "${e.packageName}/${e.className}", e.packageName.orEmpty(), resumed)
        }
        return result
    }

    override fun canBlock() = control.current().canSuspendApps

    override fun setSuspended(packages: Set<String>, suspended: Boolean) {
        runCatching { control.setSuspended(packages, suspended) }
    }

    override fun isSuspended(packageName: String): Boolean? = runCatching {
        app.packageManager.getApplicationInfo(packageName, 0).flags and
            android.content.pm.ApplicationInfo.FLAG_SUSPENDED != 0
    }.getOrNull()

    override fun warn(day: Long, minutesLeft: Int) {
        val key = "$day:$minutesLeft"
        if (prefs.getString("warned", null) == key) return
        prefs.edit().putString("warned", key).apply()
        app.channel(ALERT, NotificationManager.IMPORTANCE_HIGH)
        app.getSystemService(NotificationManager::class.java)
            ?.notify(44, app.note(ALERT, app.getString(R.string.limit_warning, minutesLeft)))
    }
}

/** Checks every 30 seconds while any limit is set or anything is still blocked. */
class LimitService : Service() {
    private val scope = CoroutineScope(Dispatchers.Default)
    private var loop: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        channel(INFO, NotificationManager.IMPORTANCE_MIN)
        val note = note(INFO, getString(R.string.limit_running))
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(43, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(43, note)
        }
        if (loop == null) {
            loop = scope.launch {
                val limit = (applicationContext as LimitHolder).dailyLimit
                while (isActive) {
                    val status = runCatching { limit.tick() }.getOrNull()
                    val owned = getSharedPreferences("limit", MODE_PRIVATE).getStringSet("owned", null).orEmpty()
                    if (status != null && !status.configured && owned.isEmpty()) stopSelf()
                    delay(30_000)
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        fun start(context: Context) {
            runCatching { context.startForegroundService(Intent(context, LimitService::class.java)) }
        }
    }
}
