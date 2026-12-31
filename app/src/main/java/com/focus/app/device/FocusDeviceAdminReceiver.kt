package com.focus.app.device

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlin.concurrent.thread

/**
 * The component Android needs to make fOCUS a Device Owner. It declares no policies and
 * does nothing by itself: fOCUS cannot promote itself, ownership is only granted by the
 * system during provisioning (see the in-app guide). It only reports ownership changes so
 * the restriction engine can re-check right away.
 */
class FocusDeviceAdminReceiver : DeviceAdminReceiver() {
    override fun onEnabled(context: Context, intent: Intent) {
        DeviceChangeBus.notifyChanged()
        // Android records the owner and adds its default restrictions just after this
        // broadcast, so keep clearing them for a few seconds.
        val app = context.applicationContext
        val pending = goAsync()
        thread {
            try {
                repeat(12) {
                    Thread.sleep(500)
                    clearOwnerDefaultRestrictions(app)
                }
            } finally {
                pending?.finish()
            }
        }
    }

    override fun onDisabled(context: Context, intent: Intent) = DeviceChangeBus.notifyChanged()
}

/** Android turns these on by itself for a Device Owner. fOCUS lifts them. */
internal fun clearOwnerDefaultRestrictions(context: Context) {
    val dpm = context.getSystemService(DevicePolicyManager::class.java) ?: return
    if (!dpm.isDeviceOwnerApp(context.packageName)) return
    val admin = ComponentName(context, FocusDeviceAdminReceiver::class.java)
    // Literal keys: the clone and private profile constants do not exist on older Android versions.
    listOf("no_add_managed_profile", "no_add_clone_profile", "no_add_private_profile").forEach {
        runCatching { dpm.clearUserRestriction(admin, it) }
    }
}

/** In-process signal that device ownership changed. Carries no data. */
object DeviceChangeBus {
    private val mutableEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<Unit> = mutableEvents

    fun notifyChanged() {
        mutableEvents.tryEmit(Unit)
    }
}
