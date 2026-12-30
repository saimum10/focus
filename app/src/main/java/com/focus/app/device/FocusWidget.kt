package com.focus.app.device

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import com.focus.app.R
import com.focus.app.domain.SessionControllerHolder
import com.focus.app.domain.SessionState

class FocusWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = update(context)

    companion object {
        fun update(context: Context) {
            val app = context.applicationContext
            val sessions = (app as? SessionControllerHolder)?.sessionController ?: return
            val session = when (val s = sessions.state.value) {
                is SessionState.Active -> s.session
                is SessionState.RecoveryPending -> s.session
                else -> null
            }
            val reels = AndroidReelsBlocker(app)
            val reelsLeft = reels.remainingMillis()
            val left = session?.let { sessions.remainingMillis(it) } ?: reelsLeft
            val active = listOfNotNull(
                app.getString(R.string.widget_focus).takeIf { session != null },
                app.getString(if (reels.serviceEnabled()) R.string.reels_title else R.string.reels_broken).takeIf { reelsLeft > 0 },
                app.getString(R.string.web_title)
                    .takeIf { app.getSharedPreferences("webfilter", Context.MODE_PRIVATE).getBoolean("enabled", false) },
            ).joinToString(" · ").ifEmpty { app.getString(R.string.widget_idle) }
            // KillActivity is the same path as the shortcut and tile, so "confirm before kill" still applies.
            val kill = PendingIntent.getActivity(
                app, 0,
                Intent().setClassName(app, "com.focus.app.ui.kill.KillActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val views = RemoteViews(app.packageName, R.layout.widget).apply {
                setTextViewText(R.id.widget_status, active)
                setViewVisibility(R.id.widget_time, if (left > 0) View.VISIBLE else View.GONE)
                setChronometerCountDown(R.id.widget_time, true)
                setChronometer(R.id.widget_time, SystemClock.elapsedRealtime() + left, null, left > 0)
                setOnClickPendingIntent(R.id.widget_kill, kill)
            }
            AppWidgetManager.getInstance(app).updateAppWidget(ComponentName(app, FocusWidget::class.java), views)
        }
    }
}
