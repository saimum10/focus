package com.focus.app.ui.kill

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Build
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.focus.app.R
import com.focus.app.domain.AppKiller
import com.focus.app.domain.KillAvailability
import com.focus.app.domain.KillRoute
import com.focus.app.domain.KillSettings
import com.focus.app.domain.KillSettingsRepository
import com.focus.app.domain.KillState
import com.focus.app.ui.components.NavRow
import com.focus.app.ui.components.NoteText
import com.focus.app.ui.components.SecondaryButton
import com.focus.app.ui.components.SectionCard
import com.focus.app.ui.theme.spacing
import kotlinx.coroutines.launch

private const val SHORTCUT_ID = "kill_all"

/** False if the launcher cannot pin. True only means the launcher was asked. */
private fun pinShortcut(context: Context): Boolean {
    val manager = context.getSystemService(ShortcutManager::class.java) ?: return false
    if (!manager.isRequestPinShortcutSupported) return false
    val info = ShortcutInfo.Builder(context, SHORTCUT_ID)
        .setShortLabel(context.getString(R.string.quick_kill))
        .setIcon(Icon.createWithResource(context, R.mipmap.ic_launcher))
        .setIntent(Intent(context, KillActivity::class.java).setAction(Intent.ACTION_VIEW))
        .build()
    return try {
        manager.requestPinShortcut(info, null)
    } catch (_: RuntimeException) {
        false
    }
}

/** The Device tab's Kill section. */
@Composable
fun KillCard(killer: AppKiller, settings: KillSettingsRepository, onOpenSettings: () -> Unit) {
    val context = LocalContext.current
    val tileLabel = stringResource(R.string.quick_kill)
    val scope = rememberCoroutineScope()
    val state by killer.state.collectAsStateWithLifecycle()
    val current by settings.settings.collectAsStateWithLifecycle(KillSettings())
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        resumes++
        onPauseOrDispose {}
    }
    val availability by produceState<KillAvailability?>(null, resumes, state, current) {
        value = killer.availability()
    }
    var shortcutNote by remember { mutableStateOf<Int?>(null) }
    var tileNote by remember { mutableStateOf<Int?>(null) }

    SectionCard(stringResource(R.string.kill_heading)) {
        Spacer(Modifier.height(MaterialTheme.spacing.m))
        KillButton(killer, settings)
        when (val route = availability?.route) {
            is KillRoute.Use -> NoteText(
                stringResource(R.string.kill_method_uses, stringResource(route.method.label())),
            )
            is KillRoute.Blocked -> NoteText(stringResource(route.reason.text()))
            null -> Unit
        }
        val stuck = availability?.stuck ?: 0
        if (stuck > 0 && state != KillState.Running) {
            NoteText(stringResource(R.string.kill_stuck, stuck))
            SecondaryButton(stringResource(R.string.kill_release), onClick = {
                scope.launch {
                    killer.recover()
                    resumes++
                }
            })
        }
        if (availability?.canTestOwner == true) {
            SecondaryButton(
                stringResource(R.string.kill_test),
                onClick = killer::testOwnerMethod,
                enabled = state != KillState.Running,
            )
            NoteText(stringResource(R.string.kill_test_hint))
        }
        SecondaryButton(stringResource(R.string.kill_shortcut), onClick = {
            shortcutNote =
                if (pinShortcut(context)) R.string.kill_shortcut_asked else R.string.kill_shortcut_unsupported
        })
        shortcutNote?.let { NoteText(stringResource(it)) }
        SecondaryButton(stringResource(R.string.kill_tile_add), onClick = {
            if (Build.VERSION.SDK_INT >= 33) {
                context.getSystemService(StatusBarManager::class.java)?.requestAddTileService(
                    ComponentName(context, KillTileService::class.java),
                    tileLabel,
                    Icon.createWithResource(context, R.drawable.ic_tab_device),
                    context.mainExecutor,
                ) { }
            } else {
                tileNote = R.string.kill_tile_manual
            }
        })
        tileNote?.let { NoteText(stringResource(it)) }
        NavRow(stringResource(R.string.kill_settings), stringResource(R.string.kill_settings_sub), onOpenSettings)
    }
}
