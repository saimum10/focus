package com.focus.app.ui

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.focus.app.FocusApplication
import com.focus.app.R
import kotlinx.coroutines.launch
import java.io.IOException

private const val EXTRA_PROFILE = "com.focus.app.open.PROFILE"
private const val EXTRA_DASHBOARD = "com.focus.app.open.DASHBOARD"

/** A profile screen a home screen shortcut asked for. Only ever leads to a screen, never to an action. */
data class ProfileRoute(val userId: Int, val dashboard: Boolean)

internal fun profileRouteIntent(context: Context, route: ProfileRoute): Intent =
    Intent(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(EXTRA_PROFILE, route.userId)
        .putExtra(EXTRA_DASHBOARD, route.dashboard)

private fun Intent.profileRoute(): ProfileRoute? {
    // Reopened from Recents: the old request is not repeated.
    if (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
    val userId = getIntExtra(EXTRA_PROFILE, -1)
    return if (userId < 0) null else ProfileRoute(userId, getBooleanExtra(EXTRA_DASHBOARD, false))
}

class MainActivity : ComponentActivity() {
    private var route by mutableStateOf<ProfileRoute?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.profileRoute()?.let { route = it }
    }

    override fun onStop() {
        super.onStop()
        com.focus.app.device.FocusWidget.update(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            route = intent.profileRoute()
            com.focus.app.device.OwnerName.apply(applicationContext)
            // TEMPORARY test hook (logcat tag DPM_TEST). Remove after testing.
            com.focus.app.device.ProfileRestrictionTest.run(applicationContext)
            // Only does something inside a user fOCUS made. Posted, so the activity is on screen.
            window.decorView.post { com.focus.app.device.ReturnToMain.askForTile(this) }
        }
        val app = application as FocusApplication
        val dependencies = app.dependencies
        // Lock Task can only be started from a visible activity, so it is followed only while
        // fOCUS is on screen. The Device Owner allowlist (see AndroidDeviceControl) keeps phone,
        // home and emergency apps reachable; removing the allowlist ends it at any time.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                dependencies.lockTask.wanted.collect { wanted -> followLockTask(wanted) }
            }
        }
        // A visible activity may always start the screen-off watcher, if the system refused it earlier.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    if (!app.restoreKill()) {
                        Toast.makeText(this@MainActivity, R.string.kill_screen_off_failed, Toast.LENGTH_LONG).show()
                    }
                } catch (_: IOException) {
                }
            }
        }
        val returnToMain: (() -> Unit)? =
            if (com.focus.app.device.ReturnToMain.inSecondSpace(this)) {
                { com.focus.app.device.ReturnToMain.go(this) }
            } else {
                null
            }
        setContent {
            FocusApp(
                dependencies = dependencies,
                openProfile = route,
                onProfileOpened = { route = null },
                returnToMain = returnToMain,
            )
        }
    }

    private fun followLockTask(wanted: Boolean) {
        val manager = getSystemService(ActivityManager::class.java) ?: return
        val locked = manager.lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE
        try {
            if (wanted && !locked) startLockTask() else if (!wanted && locked) stopLockTask()
        } catch (_: RuntimeException) {
            // Not permitted right now (not on the allowlist, or ownership is gone): nothing is shown as locked.
        }
    }
}

/** Starts the limit watcher through the composition root, so screens need no device import. */
internal fun startLimitWatch(context: android.content.Context) {
    (context.applicationContext as FocusApplication).startLimit()
}
