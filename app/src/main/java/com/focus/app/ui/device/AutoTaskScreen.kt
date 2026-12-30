package com.focus.app.ui.device

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.focus.app.R
import com.focus.app.domain.*
import com.focus.app.ui.components.*
import com.focus.app.ui.format.formatDateTime
import com.focus.app.ui.format.formatMinuteOfDay
import com.focus.app.ui.schedule.StartTimeDialog
import com.focus.app.ui.theme.spacing
import java.time.DayOfWeek
import java.time.format.TextStyle
import kotlinx.coroutines.launch

private fun AutoAction.label() = when (this) {
    AutoAction.KillAll -> R.string.quick_kill
    AutoAction.StartFocus -> R.string.auto_focus
    AutoAction.BlockReels -> R.string.reels_title
}

private fun AutoResult.label() = when (this) {
    AutoResult.Never -> R.string.auto_never
    AutoResult.Running -> R.string.auto_running
    AutoResult.Done -> R.string.auto_done
    AutoResult.Failed -> R.string.auto_failed
}

@Composable
private fun TaskCard(task: AutoTask, onToggle: () -> Unit, onDelete: () -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val spacing = MaterialTheme.spacing
    val at = if (task.trigger == AutoTrigger.Boot) stringResource(R.string.auto_boot) else formatMinuteOfDay(task.minute)
    val repeat = when {
        task.trigger == AutoTrigger.Boot -> null
        task.days.size == 7 -> stringResource(R.string.auto_every_day)
        else -> task.days.sorted().joinToString { DayOfWeek.of(it).getDisplayName(TextStyle.SHORT, locale) }
    }
    val last = stringResource(task.result.label()) +
        if (task.lastRun == 0L) "" else ", " + formatDateTime(task.lastRun)
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().padding(bottom = spacing.s),
    ) {
        Column(Modifier.padding(horizontal = spacing.m)) {
            Row(
                Modifier.fillMaxWidth()
                    .toggleable(value = task.enabled, role = Role.Switch, onValueChange = { onToggle() })
                    .padding(vertical = spacing.m),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = spacing.m)) {
                    Text(stringResource(task.action.label()), style = MaterialTheme.typography.titleMedium)
                    Text(listOfNotNull(at, repeat).joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
                    Text(last, style = MaterialTheme.typography.bodySmall,
                        color = if (task.result == AutoResult.Failed) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = task.enabled, onCheckedChange = null)
            }
            TextButton(onClick = onDelete) { Text(stringResource(R.string.auto_delete)) }
        }
    }
}

@Composable
fun AutoTaskScreen(tasks: AutoTasks, onBack: () -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf(tasks.list()) }
    var trigger by remember { mutableStateOf(AutoTrigger.Time) }
    var action by remember { mutableStateOf(AutoAction.KillAll) }
    var days by remember { mutableStateOf((1..7).toSet()) }
    var minute by remember { mutableIntStateOf(22 * 60) }
    var pickTime by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<AutoTask?>(null) }
    var minutes by remember { mutableStateOf("30") }
    var confirm by remember { mutableStateOf(false) }
    fun change(block: suspend () -> Unit) {
        scope.launch { block(); list = tasks.list() }
    }
    val length = minutes.toIntOrNull()?.takeIf { it in 1..720 }

    FocusScreen(title = stringResource(R.string.auto_title), onBack = onBack) {
        list.forEach { t ->
            TaskCard(t, onToggle = { change { tasks.toggle(t.id) } }, onDelete = { deleting = t })
        }
        SectionLabel(stringResource(R.string.auto_new))
        ChipFlow {
            FocusChip(stringResource(R.string.auto_time), trigger == AutoTrigger.Time) { trigger = AutoTrigger.Time }
            FocusChip(stringResource(R.string.auto_boot), trigger == AutoTrigger.Boot) { trigger = AutoTrigger.Boot }
        }
        if (trigger == AutoTrigger.Time) {
            NavRow(stringResource(R.string.auto_pick_time), formatMinuteOfDay(minute)) { pickTime = true }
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
            enabled = (trigger == AutoTrigger.Boot || days.isNotEmpty()) && length != null)
        NoteText(stringResource(R.string.auto_late))
    }
    if (pickTime) StartTimeDialog(minute, { minute = it; pickTime = false }) { pickTime = false }
    deleting?.let { task ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.auto_delete_title)) },
            text = { Text(stringResource(task.action.label())) },
            confirmButton = {
                TextButton(onClick = { deleting = null; change { tasks.delete(task.id) } }) {
                    Text(stringResource(R.string.auto_delete))
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.kill_cancel)) } },
        )
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.auto_title)) },
        text = { Text(stringResource(R.string.auto_confirm)) },
        confirmButton = {
            TextButton(onClick = {
                confirm = false
                change { tasks.add(AutoTask(System.currentTimeMillis(), trigger, action, days, minute, length ?: 30)) }
            }) { Text(stringResource(R.string.auto_add)) }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.kill_cancel)) } },
    )
}
