package com.focus.app.ui.kill

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.focus.app.R
import com.focus.app.ui.components.ActionRow
import com.focus.app.ui.components.NoteText
import com.focus.app.ui.components.SectionCard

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

/** Home screen shortcut and Quick Settings tile for "Kill all". */
@Composable
internal fun KillQuickAccess() {
    val context = LocalContext.current
    val tileLabel = stringResource(R.string.quick_kill)
    var shortcutNote by remember { mutableStateOf<Int?>(null) }
    var tileNote by remember { mutableStateOf<Int?>(null) }

    SectionCard(stringResource(R.string.kill_quick_access)) {
        ActionRow(stringResource(R.string.kill_shortcut), null, stringResource(R.string.kill_add), onAction = {
            shortcutNote =
                if (pinShortcut(context)) R.string.kill_shortcut_asked else R.string.kill_shortcut_unsupported
        })
        shortcutNote?.let { NoteText(stringResource(it)) }
        ActionRow(stringResource(R.string.kill_tile_add), null, stringResource(R.string.kill_add), onAction = {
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
    }
}
