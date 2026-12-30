package com.focus.app.ui.kill

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.focus.app.FocusApplication
import com.focus.app.R
import com.focus.app.domain.Appearance
import com.focus.app.domain.KillState
import com.focus.app.domain.ThemeMode
import com.focus.app.ui.theme.FocusTheme
import kotlinx.coroutines.flow.first

/** Opened by the pinned shortcut and the tile: confirm if wanted, run, show the result. */
class KillActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dependencies = (application as FocusApplication).dependencies
        val killer = dependencies.killer
        if (savedInstanceState == null) killer.dismiss()
        setContent {
            val appearance by dependencies.appearance.appearance.collectAsStateWithLifecycle(Appearance())
            val state by killer.state.collectAsStateWithLifecycle()
            var confirming by rememberSaveable { mutableStateOf(false) }
            var started by rememberSaveable { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                if (!started && !confirming) {
                    if (dependencies.killSettings.settings.first().confirm) {
                        confirming = true
                    } else {
                        started = true
                        killer.killAll()
                    }
                }
            }
            val dark = when (appearance.theme) {
                ThemeMode.System -> isSystemInDarkTheme()
                ThemeMode.Light -> false
                ThemeMode.Dark -> true
            }
            FocusTheme(darkTheme = dark, accent = appearance.accent, compact = appearance.compact) {
                if (confirming) {
                    KillConfirmDialog(
                        onConfirm = { confirming = false; started = true; killer.killAll() },
                        onDismiss = { finish() },
                    )
                } else if (started) {
                    AlertDialog(
                        onDismissRequest = { finish() },
                        title = { Text(stringResource(R.string.kill_heading)) },
                        text = { Column { KillOutcome(state) } },
                        confirmButton = {
                            TextButton(onClick = { finish() }) { Text(stringResource(R.string.kill_close)) }
                        },
                    )
                }
            }
        }
    }
}

class KillTileService : TileService() {
    override fun onStartListening() {
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            updateTile()
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        val intent = Intent(this, KillActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
