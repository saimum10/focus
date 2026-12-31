package com.focus.app.ui.profiles

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.focus.app.FocusApplication
import com.focus.app.device.ReturnToMain
import com.focus.app.domain.Appearance
import com.focus.app.domain.ThemeMode
import com.focus.app.ui.theme.FocusTheme

/** Opened by the "back to main" notification: it asks first, then switches. */
class ReturnConfirmActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dependencies = (application as FocusApplication).dependencies
        setContent {
            val appearance by dependencies.appearance.appearance.collectAsStateWithLifecycle(Appearance())
            val dark = when (appearance.theme) {
                ThemeMode.System -> isSystemInDarkTheme()
                ThemeMode.Light -> false
                ThemeMode.Dark -> true
            }
            FocusTheme(darkTheme = dark, accent = appearance.accent, compact = appearance.compact) {
                SwitchConfirmDialog(
                    onConfirm = {
                        ReturnToMain.go(this)
                        finish()
                    },
                    onDismiss = { finish() },
                )
            }
        }
    }
}
