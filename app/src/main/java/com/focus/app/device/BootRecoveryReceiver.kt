package com.focus.app.device

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.focus.app.domain.AppKillerHolder
import com.focus.app.domain.SessionControllerHolder
import com.focus.app.domain.WebFilterHolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Brings a session up to date without waiting for the person to open fOCUS.
 *
 * Listened for: BOOT_COMPLETED (after the first unlock, when fOCUS's storage can be read), MY_PACKAGE_REPLACED
 * (an update clears timers and alarms), TIME_SET and TIMEZONE_CHANGED (the displayed end time and schedules move),
 * and fOCUS's own wake-up alarm. Every case runs `SessionController.reconcile()` now, and also enqueues a
 * WorkManager job so the work does not depend on how long this process lives. The receiver is not exported.
 */
class BootRecoveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            ACTION_WAKE,
            -> {
                WorkManagerWakeScheduler.enqueueRecoveryNow(context)
                reconcileNow(context, intent.action == Intent.ACTION_BOOT_COMPLETED)
            }
        }
    }

    private fun reconcileNow(context: Context, booted: Boolean) {
        val holder = context.applicationContext as? SessionControllerHolder ?: return
        val pending = goAsync()
        val scope = CoroutineScope(Dispatchers.Default)
        val work: Job = scope.launch {
            try {
                (holder as? AppKillerHolder)?.restoreKill()
                holder.sessionController.reconcile()
                (holder as? com.focus.app.domain.AutoHolder)?.autoTasks?.tick(booted)
                (holder as? WebFilterHolder)?.webFilter?.reconcile()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The WorkManager job retries.
            }
        }
        scope.launch {
            // Give the broadcast back in time, without cancelling a release that is half way.
            withTimeoutOrNull(BROADCAST_BUDGET_MILLIS) { work.join() }
            pending.finish()
        }
    }

    internal companion object {
        const val ACTION_WAKE = "com.focus.app.action.WAKE"
        private const val BROADCAST_BUDGET_MILLIS = 8_000L
    }
}
