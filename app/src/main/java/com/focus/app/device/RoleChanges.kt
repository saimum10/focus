package com.focus.app.device

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.telecom.TelecomManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/**
 * Emits when the default keyboard, the enabled accessibility services or the default dialer change: they
 * decide which apps are protected, and changing them sends no package broadcast. Best effort: a running
 * session also re-checks once a minute, and the app list reloads when its screen is resumed.
 * (Every installed home app is protected, so a new default launcher needs no signal.)
 */
internal fun roleChanges(context: Context): Flow<Unit> = callbackFlow {
    val app = context.applicationContext
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            trySend(Unit)
        }
    }
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            trySend(Unit)
        }
    }
    listOf(Settings.Secure.DEFAULT_INPUT_METHOD, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).forEach { key ->
        // A manufacturer may refuse the observer; the periodic check still covers the change.
        runCatching { app.contentResolver.registerContentObserver(Settings.Secure.getUriFor(key), false, observer) }
    }
    ContextCompat.registerReceiver(
        app,
        receiver,
        IntentFilter(TelecomManager.ACTION_DEFAULT_DIALER_CHANGED),
        ContextCompat.RECEIVER_NOT_EXPORTED,
    )
    awaitClose {
        app.contentResolver.unregisterContentObserver(observer)
        app.unregisterReceiver(receiver)
    }
}
