package com.focus.app.device

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.focus.app.domain.WakeScheduler

/**
 * A second wake-up next to WorkManager. `setAndAllowWhileIdle` needs no permission and can fire in Doze, but it is
 * NOT exact: the system may delay it, and it is dropped by a restart or a force stop. The end of a session is
 * always decided from the stored end time.
 */
class AlarmWakeScheduler(context: Context) : WakeScheduler {
    private val app = context.applicationContext
    private val alarms: AlarmManager? = app.getSystemService(AlarmManager::class.java)

    override fun scheduleReconcile(delayMillis: Long) {
        alarms?.setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + delayMillis,
            pendingIntent(),
        )
    }

    override fun cancelReconcile() {
        alarms?.cancel(pendingIntent())
    }

    private fun pendingIntent(): PendingIntent = PendingIntent.getBroadcast(
        app,
        0,
        Intent(app, BootRecoveryReceiver::class.java).setAction(BootRecoveryReceiver.ACTION_WAKE),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}
