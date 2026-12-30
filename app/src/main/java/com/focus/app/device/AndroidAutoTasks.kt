package com.focus.app.device

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.focus.app.domain.*
import java.time.ZonedDateTime

class AndroidAutoPlatform(context: Context, private val action: suspend (AutoTask) -> Boolean) : AutoPlatform {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("auto", Context.MODE_PRIVATE)

    override fun load(): List<AutoTask> = prefs.getString("tasks", "").orEmpty().lines().mapNotNull { line ->
        runCatching {
            val p = line.split('|')
            AutoTask(
                p[0].toLong(), AutoTrigger.valueOf(p[1]), AutoAction.valueOf(p[2]),
                p[3].split(',').mapNotNull { it.toIntOrNull() }.toSet(), p[4].toInt(), p[5].toInt(),
                p[6].toBoolean(), p[7], p[8].toLong(), AutoResult.valueOf(p[9]),
            )
        }.getOrNull()
    }

    override fun save(tasks: List<AutoTask>) = prefs.edit().putString("tasks", tasks.joinToString("\n") {
        listOf(it.id, it.trigger, it.action, it.days.joinToString(","), it.minute, it.minutes, it.enabled,
            it.lastKey, it.lastRun, it.result).joinToString("|")
    }).commit()

    override fun now(): ZonedDateTime = ZonedDateTime.now()

    override fun bootCount() = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, 0)

    override suspend fun run(task: AutoTask) = action(task)

    override fun wakeAt(epochMillis: Long?) {
        val alarms = app.getSystemService(AlarmManager::class.java) ?: return
        val intent = PendingIntent.getBroadcast(
            app, 72, Intent(app, BootRecoveryReceiver::class.java).setAction(BootRecoveryReceiver.ACTION_WAKE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        if (epochMillis == null) alarms.cancel(intent)
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, epochMillis, intent)
    }
}
