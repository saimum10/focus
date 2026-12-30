package com.focus.app.ui.device

import kotlinx.coroutines.delay
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import android.content.Intent
import android.provider.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.focus.app.R
import com.focus.app.domain.*
import com.focus.app.ui.components.*
import com.focus.app.ui.format.formatDurationMillis
import java.time.LocalTime

@Composable
private fun Ask(title: Int, body: Int, onYes: () -> Unit, onNo: () -> Unit) = AlertDialog(
    onDismissRequest = onNo,
    title = { Text(stringResource(title)) },
    text = { Text(stringResource(body)) },
    confirmButton = { TextButton(onClick = onYes) { Text(stringResource(R.string.kill_turn_on)) } },
    dismissButton = { TextButton(onClick = onNo) { Text(stringResource(R.string.kill_cancel)) } },
)

/** Re-reads on every return and after [tick] changes. */
@Composable
private fun resumes(): Int {
    var count by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        count++
        onPauseOrDispose {}
    }
    return count
}

/** Home: the entry row, and a warning when a block runs without its service. */
@Composable
fun ReelsStatusRow(blocker: ReelsBlocker) {
    val tick = resumes()
    val now by produceState(0L) { while (true) { value++; delay(30_000) } }
    val left = remember(tick, now) { blocker.remainingMillis() }
    val value = when {
        left <= 0 -> stringResource(R.string.state_off)
        !blocker.serviceEnabled() -> stringResource(R.string.reels_broken)
        else -> stringResource(R.string.state_on_left, formatDurationMillis(left))
    }
    InfoRow(stringResource(R.string.quick_reels), value)
}

@Composable
fun ReelsScreen(blocker: ReelsBlocker, onBack: () -> Unit) {
    val context = LocalContext.current
    val tick = resumes()
    var saves by remember { mutableIntStateOf(0) }
    val enabled = remember(tick) { blocker.serviceEnabled() }
    val active = remember(tick, saves) { blocker.active() }
    val left = remember(tick, saves) { blocker.remainingMillis() }
    var picked by remember { mutableStateOf(emptySet<ReelsPlatform>()) }
    var minutes by rememberSaveable { mutableIntStateOf(30) }
    var custom by rememberSaveable { mutableStateOf("") }
    var consent by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }

    if (consent) Ask(R.string.reels_title, R.string.reels_consent, {
        consent = false
        runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    }) { consent = false }
    if (confirm) Ask(R.string.reels_title, R.string.reels_strict, {
        confirm = false
        blocker.start(picked, custom.toIntOrNull()?.coerceIn(1, 720)?.times(60) ?: minutes)
        saves++
    }) { confirm = false }

    FocusScreen(title = stringResource(R.string.reels_title), onBack = onBack) {
        if (!enabled) {
            NoteText(stringResource(R.string.reels_off))
            SecondaryButton(stringResource(R.string.reels_enable), { consent = true })
        }
        if (left > 0) InfoRow(stringResource(R.string.reels_left), formatDurationMillis(left))
        ChipFlow {
            ReelsPlatform.entries.forEach { p ->
                FocusChip(p.label, p in active || p in picked) { picked = if (p in picked) picked - p else picked + p }
            }
        }
        val today = (24 * 60 - LocalTime.now().toSecondOfDay() / 60).coerceAtLeast(1)
        ChipFlow {
            listOf(30 to "30m", 60 to "1h", 240 to "4h", today to stringResource(R.string.reels_today)).forEach { (m, label) ->
                FocusChip(label, custom.isEmpty() && minutes == m) { minutes = m; custom = "" }
            }
        }
        OutlinedTextField(custom, { custom = it.filter(Char::isDigit).take(3) },
            label = { Text(stringResource(R.string.reels_custom)) }, singleLine = true)
        PrimaryButton(stringResource(R.string.reels_start), { confirm = true },
            enabled = enabled && (picked + active).isNotEmpty())
        val seen = blocker.detected()
        ReelsPlatform.entries.forEach {
            InfoRow(it.label, stringResource(if (it in seen) R.string.reels_seen else R.string.reels_unseen))
        }
        NoteText(stringResource(R.string.reels_unsupported))
    }
}
