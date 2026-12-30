package com.focus.app.device

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import com.focus.app.domain.ScreenTime
import com.focus.app.domain.ScreenTimeReading
import com.focus.app.domain.ScreenTimeSource
import com.focus.app.domain.UsageEvent
import com.focus.app.domain.UsageEventKind
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Today's foreground time from Android's usage events. Needs "Usage access". */
class UsageStatsScreenTimeSource(context: Context) : ScreenTimeSource {
    private val appContext = context.applicationContext

    override suspend fun today(): ScreenTimeReading = withContext(Dispatchers.IO) {
        try {
            if (allowed()) read() else ScreenTimeReading.NoPermission
        } catch (_: RuntimeException) {
            ScreenTimeReading.Unavailable
        }
    }

    private fun read(): ScreenTimeReading {
        val manager = appContext.getSystemService(UsageStatsManager::class.java)
            ?: return ScreenTimeReading.Unavailable
        val now = System.currentTimeMillis()
        val midnight = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        // Null while the user has not unlocked the device yet.
        val raw: UsageEvents = manager.queryEvents(midnight - LOOKBACK_MILLIS, now)
            ?: return ScreenTimeReading.Unavailable
        val events = ArrayList<UsageEvent>()
        val event = UsageEvents.Event()
        while (raw.getNextEvent(event)) {
            val kind = when (event.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> UsageEventKind.Resumed
                UsageEvents.Event.ACTIVITY_PAUSED -> UsageEventKind.Paused
                UsageEvents.Event.SCREEN_NON_INTERACTIVE,
                UsageEvents.Event.KEYGUARD_SHOWN,
                UsageEvents.Event.DEVICE_SHUTDOWN,
                -> UsageEventKind.ScreenOff
                else -> continue
            }
            events += UsageEvent(event.timeStamp, "${event.packageName}/${event.className}", kind)
        }
        return ScreenTimeReading.Today(ScreenTime.total(events, midnight, now))
    }

    private fun allowed(): Boolean {
        val ops = appContext.getSystemService(AppOpsManager::class.java) ?: return false
        val op = AppOpsManager.OPSTR_GET_USAGE_STATS
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(op, Process.myUid(), appContext.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(op, Process.myUid(), appContext.packageName)
        }
        return if (mode == AppOpsManager.MODE_DEFAULT) {
            appContext.checkSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            mode == AppOpsManager.MODE_ALLOWED
        }
    }

    private companion object {
        const val LOOKBACK_MILLIS = 24L * 60 * 60 * 1000
    }
}
