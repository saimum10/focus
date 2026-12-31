package com.focus.app.ui.profiles

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.focus.app.FocusApplication
import com.focus.app.R
import com.focus.app.domain.*
import com.focus.app.ui.FocusDependencies
import com.focus.app.ui.ProfileRoute
import com.focus.app.ui.profileRouteIntent
import com.focus.app.ui.theme.FocusTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

private const val RESTORE_MILLIS = 10_000L
private const val MAIN_USER = 0

/**
 * Opened by a pinned profile or app shortcut. It checks that the profile is still the one the shortcut
 * was made for, then acts through the same guarded paths as the screens do, and says why when it cannot.
 */
class ProfileShortcutActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Recreated after the process died: the tap is old, so nothing is repeated.
        if (savedInstanceState != null) {
            finish()
            return
        }
        val dependencies = (application as FocusApplication).dependencies
        val target = shortcutTarget(
            intent.getStringExtra(ShortcutExtras.KIND),
            intent.getIntExtra(ShortcutExtras.USER, -1),
            intent.getLongExtra(ShortcutExtras.SERIAL, -1),
            intent.getStringExtra(ShortcutExtras.PACKAGE),
            intent.getStringExtra(ShortcutExtras.ACTIVITY),
        )
        setContent {
            val appearance by dependencies.appearance.appearance.collectAsStateWithLifecycle(Appearance())
            var working by remember { mutableStateOf(false) }
            var gone by remember { mutableStateOf(false) }
            var switched by remember { mutableStateOf<SwitchResult?>(null) }
            var launched by remember { mutableStateOf<LaunchResult?>(null) }
            var confirming by remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }

            LaunchedEffect(Unit) {
                if (target == null || !dependencies.shortcuts.isCurrent(target)) {
                    gone = true
                    return@LaunchedEffect
                }
                // On a cold start the stored session is not read yet, and would look like a running one.
                withTimeoutOrNull(RESTORE_MILLIS) { dependencies.sessions.state.first { it != SessionState.Restoring } }
                when (target.kind) {
                    ShortcutKind.App -> {
                        val result = dependencies.profileApps.launch(
                            target.userId,
                            target.packageName.orEmpty(),
                            target.activity,
                        )
                        if (result == LaunchResult.Started) finish() else launched = result
                    }
                    ShortcutKind.Switch -> {
                        val answer = CompletableDeferred<Boolean>()
                        confirming = answer
                        val confirmed = answer.await()
                        confirming = null
                        if (!confirmed) {
                            finish()
                            return@LaunchedEffect
                        }
                        working = true
                        val result = switch(dependencies, target)
                        working = false
                        when (result) {
                            SwitchResult.Switched, SwitchResult.AlreadyCurrent -> finish()
                            SwitchResult.ProfileReady -> open(ProfileRoute(target.userId, dashboard = false))
                            else -> switched = result
                        }
                    }
                    ShortcutKind.Apps -> open(ProfileRoute(target.userId, dashboard = false))
                    ShortcutKind.Dashboard -> open(ProfileRoute(target.userId, dashboard = true))
                }
            }

            val dark = when (appearance.theme) {
                ThemeMode.System -> isSystemInDarkTheme()
                ThemeMode.Light -> false
                ThemeMode.Dark -> true
            }
            FocusTheme(darkTheme = dark, accent = appearance.accent, compact = appearance.compact) {
                val message = when {
                    working -> stringResource(R.string.profiles_working)
                    gone -> stringResource(R.string.shortcut_profile_gone)
                    else -> switched?.let { switchText(it) } ?: launched?.let { stringResource(launchName(it)) }
                }
                confirming?.let { answer ->
                    SwitchConfirmDialog(
                        onConfirm = { answer.complete(true) },
                        onDismiss = { answer.complete(false) },
                    )
                }
                if (message != null) {
                    AlertDialog(
                        // A switch under way is not abandoned by a stray touch.
                        onDismissRequest = { if (!working) finish() },
                        title = { Text(stringResource(R.string.profiles_title)) },
                        text = { Text(message) },
                        confirmButton = {
                            if (!working) {
                                TextButton(onClick = { finish() }) { Text(stringResource(R.string.kill_close)) }
                            }
                        },
                    )
                }
            }
        }
    }

    private suspend fun switch(dependencies: FocusDependencies, target: ShortcutTarget): SwitchResult {
        val switching = dependencies.profileSwitching
        // Inside another user the main user is not listed, so it has its own way back.
        return if (target.userId == MAIN_USER && switching.canReturnToMain()) {
            switching.returnToMain()
        } else {
            switching.switch(target.userId, target.serial)
        }
    }

    private fun open(route: ProfileRoute) {
        startActivity(profileRouteIntent(this, route))
        finish()
    }
}
