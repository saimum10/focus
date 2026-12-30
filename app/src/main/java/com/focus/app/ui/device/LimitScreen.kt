package com.focus.app.ui.device

import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import com.focus.app.R
import com.focus.app.domain.*
import com.focus.app.ui.components.*
import com.focus.app.ui.format.formatDurationMillis
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.format.TextStyle

@Composable
private fun status(limit: DailyLimit, saves: Int) = produceState<LimitStatus?>(null, saves) {
    while (true) {
        value = runCatching { limit.tick() }.getOrNull()
        delay(30_000)
    }
}

@Composable
fun LimitStatusRow(limit: DailyLimit) {
    val s = status(limit, 0).value
    val used = s?.usedMillis
    val value = when {
        s == null -> stringResource(R.string.home_loading)
        s.minutes <= 0 -> stringResource(R.string.state_not_set)
        used == null -> stringResource(R.string.limit_no_access)
        s.blocked -> stringResource(R.string.limit_reached)
        else -> stringResource(R.string.state_used_of, formatDurationMillis(used), formatDurationMillis(s.minutes * 60_000L))
    }
    InfoRow(stringResource(R.string.limit_title), value)
}

@Composable
fun LimitScreen(limit: DailyLimit, onSaved: () -> Unit, onBack: () -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saves by remember { mutableIntStateOf(0) }
    var day by remember { mutableIntStateOf(java.time.LocalDate.now().dayOfWeek.value - 1) }
    var text by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val s = status(limit, saves).value

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.limit_title)) },
            text = { Text(stringResource(R.string.limit_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    if (Build.VERSION.SDK_INT >= 33) notify.launch(Manifest.permission.POST_NOTIFICATIONS)
                    scope.launch {
                        limit.set(day, text.toIntOrNull() ?: 0)
                        onSaved()
                        saves++
                    }
                }) { Text(stringResource(R.string.limit_save)) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.kill_cancel)) } },
        )
    }

    FocusScreen(title = stringResource(R.string.limit_title), onBack = onBack) {
        if (s != null) {
            if (!s.canBlock) NoteText(stringResource(R.string.limit_unsupported))
            if (s.usedMillis == null) {
                NoteText(stringResource(R.string.limit_no_access))
                SecondaryButton(stringResource(R.string.screen_time_allow), {
                    runCatching { context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
                })
            } else {
                InfoRow(stringResource(R.string.limit_used), formatDurationMillis(s.usedMillis!!))
            }
            if (s.blocked) NoteText(stringResource(R.string.limit_reached))
        }
        ChipFlow {
            DayOfWeek.entries.forEachIndexed { i, d ->
                val set = s?.next?.get(i) ?: 0
                val name = d.getDisplayName(TextStyle.SHORT, locale)
                FocusChip(if (set > 0) "$name $set" else name, day == i) {
                    day = i
                    text = ""
                }
            }
        }
        OutlinedTextField(text, { text = it.filter(Char::isDigit).take(4) },
            label = { Text(stringResource(R.string.limit_minutes)) }, singleLine = true)
        PrimaryButton(stringResource(R.string.limit_save), { confirm = true },
            enabled = text.isNotEmpty() && s != null && s.canBlock && s.usedMillis != null)
    }
}
