package com.focus.app.session

import com.focus.app.domain.DebugLog
import com.focus.app.domain.WakeScheduler

/** Arms every scheduler; one that fails never stops the others, so recovery does not depend on a single one. */
class CompositeWakeScheduler(private val schedulers: List<WakeScheduler>) : WakeScheduler {
    override fun scheduleReconcile(delayMillis: Long) = each { it.scheduleReconcile(delayMillis) }

    override fun cancelReconcile() = each { it.cancelReconcile() }

    private inline fun each(action: (WakeScheduler) -> Unit) {
        schedulers.forEach {
            try {
                action(it)
            } catch (e: Exception) {
                DebugLog.add("wake", "scheduler failed: ${e.javaClass.simpleName}")
            }
        }
    }
}
