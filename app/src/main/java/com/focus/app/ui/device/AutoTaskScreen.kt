package com.focus.app.ui.device

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import com.focus.app.R
import com.focus.app.domain.*
import com.focus.app.ui.components.*
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Date
import kotlinx.coroutines.launch

private fun AutoAction.label() = when (this) {
    AutoAction.KillAll -> R.string.quick_kill
    AutoAction.StartFocus -> R.string.auto_focus
    AutoAction.BlockReels -> R.string.reels_title
}

@Composable
fun AutoTaskScreen(tasks: AutoTasks, onBack: () -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf(tasks.list()) }
    var trigger by remember { mutableStateOf(AutoTrigger.Time) }
    var action by remember { mutableStateOf(AutoAction.KillAll) }
    var days by remember { mutableStateOf((1..7).toSet()) }
    var time by remember { mutableStateOf("22:00") }
    var minutes by remember { mutableStateOf("30") }
    var confirm by remember { mutableStateOf(false) }
    fun change(block: suspend () -> Unit) {
        scope.launch { block(); list = tasks.list() }
    }
    val parts = time.split(':').mapNotNull { it.toIntOrNull() }
    val minute = if (parts.size == 2 && parts[0] in 0..23 && parts[1] in 0..59) parts[0] * 60 + parts[1] else null
    val length = minutes.toIntOrNull()?.takeIf { it in 1..720 }

    FocusScreen(title = stringResource(R.string.auto_title), onBack = onBack) {
        list.forEach { t ->
            val at = if (t.trigger == AutoTrigger.Boot) stringResource(R.string.auto_boot)
            else "%02d:%02d".format(t.minute / 60, t.minute % 60)
            val last = if (t.lastRun == 0L) "" else " · ${t.result.name} ${Date(t.lastRun)}"
            NavRow("$at → ${stringResource(t.action.label())}",
                stringResource(if (t.enabled) R.string.auto_on else R.string.auto_off) + last) { change { tasks.toggle(t.id) } }
            TextAction(stringResource(R.string.auto_delete), { change { tasks.delete(t.id) } })
        }
        SectionLabel(stringResource(R.string.auto_new))
        ChipFlow {
            FocusChip(stringResource(R.string.auto_time), trigger == AutoTrigger.Time) { trigger = AutoTrigger.Time }
            FocusChip(stringResource(R.string.auto_boot), trigger == AutoTrigger.Boot) { trigger = AutoTrigger.Boot }
        }
        if (trigger == AutoTrigger.Time) {
            OutlinedTextField(time, { time = it.take(5) }, label = { Text("HH:MM") }, singleLine = true)
            ChipFlow {
                DayOfWeek.entries.forEach { d ->
                    FocusChip(d.getDisplayName(TextStyle.SHORT, locale), d.value in days) {
                        days = if (d.value in days) days - d.value else days + d.value
                    }
                }
            }
        }
        ChipFlow { AutoAction.entries.forEach { a -> FocusChip(stringResource(a.label()), action == a) { action = a } } }
        if (action != AutoAction.KillAll) {
            OutlinedTextField(minutes, { minutes = it.filter(Char::isDigit).take(3) },
                label = { Text(stringResource(R.string.auto_minutes)) }, singleLine = true)
        }
        PrimaryButton(stringResource(R.string.auto_add), { confirm = true },
            enabled = (trigger == AutoTrigger.Boot || (minute != null && days.isNotEmpty())) && length != null)
        NoteText(stringResource(R.string.auto_late))
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.auto_title)) },
        text = { Text(stringResource(R.string.auto_confirm)) },
        confirmButton = {
            TextButton(onClick = {
                confirm = false
                change { tasks.add(AutoTask(System.currentTimeMillis(), trigger, action, days, minute ?: 0, length ?: 30)) }
            }) { Text(stringResource(R.string.auto_add)) }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.kill_cancel)) } },
    )
}
