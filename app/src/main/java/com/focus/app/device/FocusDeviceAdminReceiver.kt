package com.focus.app.device

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import android.os.UserHandle
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/**
 * The component Android needs to make fOCUS a Device Owner. It declares no policies and
 * does nothing by itself: fOCUS cannot promote itself, ownership is only granted by the
 * system during provisioning (see the in-app guide). It only reports ownership changes so
 * the restriction engine can re-check right away.
 */
class FocusDeviceAdminReceiver : DeviceAdminReceiver() {
    override fun onEnabled(context: Context, intent: Intent) = DeviceChangeBus.notifyChanged()

    override fun onDisabled(context: Context, intent: Intent) = DeviceChangeBus.notifyChanged()

    override fun onUserAdded(context: Context, intent: Intent, newUser: UserHandle) = ProfileEventBus.notifyChanged()

    override fun onUserRemoved(context: Context, intent: Intent, removedUser: UserHandle) = ProfileEventBus.notifyChanged()

    override fun onUserStarted(context: Context, intent: Intent, startedUser: UserHandle) = ProfileEventBus.notifyChanged()

    override fun onUserStopped(context: Context, intent: Intent, stoppedUser: UserHandle) = ProfileEventBus.notifyChanged()
}

/** In-process signal that device ownership changed. Carries no data. */
object DeviceChangeBus {
    private val mutableEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<Unit> = mutableEvents

    fun notifyChanged() {
        mutableEvents.tryEmit(Unit)
    }
}

/** In-process signal that a user was added, removed, started or stopped. Carries no data. */
object ProfileEventBus {
    private val mutableEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<Unit> = mutableEvents

    fun notifyChanged() {
        mutableEvents.tryEmit(Unit)
    }
}
