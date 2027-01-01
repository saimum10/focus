package com.focus.app.ui.kill

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.focus.app.R
import com.focus.app.domain.AppKiller
import com.focus.app.domain.KillBlocker
import com.focus.app.domain.KillMethod
import com.focus.app.domain.KillSettings
import com.focus.app.domain.KillSettingsRepository
import com.focus.app.domain.KillState
import com.focus.app.domain.OwnerTestResult
import com.focus.app.ui.components.NoteText
import com.focus.app.ui.components.PrimaryButton

internal fun KillMethod.label() = when (this) {
    KillMethod.Auto -> R.string.kill_method_auto
    KillMethod.Shizuku -> R.string.kill_method_shizuku
    KillMethod.DeviceOwner -> R.string.kill_method_owner
    KillMethod.OwnerHide -> R.string.kill_method_hide
}

internal fun KillBlocker.text() = when (this) {
    KillBlocker.NoBackend -> R.string.kill_blocked_none
    KillBlocker.ShizukuNeeded -> R.string.kill_blocked_shizuku
    KillBlocker.OwnerNeeded -> R.string.kill_blocked_owner
    KillBlocker.OwnerUntested -> R.string.kill_blocked_untested
    KillBlocker.OwnerCannotKill -> R.string.kill_blocked_cannot
}

private fun OwnerTestResult.text() = when (this) {
    OwnerTestResult.Kills -> R.string.kill_test_kills
    OwnerTestResult.DoesNotKill -> R.string.kill_test_not
    OwnerTestResult.NothingRunning -> R.string.kill_test_nothing
    OwnerTestResult.NeedsOwnerAndShizuku -> R.string.kill_test_needs
    OwnerTestResult.Failed -> R.string.kill_test_failed
}

/** What the last run or test really did. Empty while idle. */
@Composable
internal fun KillOutcome(state: KillState) {
    when (state) {
        KillState.Idle -> Unit
        KillState.Running -> NoteText(stringResource(R.string.kill_running))
        is KillState.Done -> {
            val report = state.report
            val summary = when (report.method) {
                KillMethod.Shizuku -> R.string.kill_done_shizuku
                KillMethod.OwnerHide -> R.string.kill_done_hide
                else -> R.string.kill_done_owner
            }
            NoteText(stringResource(summary, report.done, report.skipped, report.failed))
            NoteText(stringResource(R.string.kill_method_uses, stringResource(report.method.label())))
            if (report.alreadyStopped > 0) {
                NoteText(stringResource(R.string.kill_already_stopped, report.alreadyStopped))
            }
            NoteText(stringResource(R.string.kill_may_restart))
        }
        is KillState.Blocked -> NoteText(stringResource(state.reason.text()))
        is KillState.Tested -> NoteText(stringResource(state.result.text()))
        KillState.Failed -> NoteText(stringResource(R.string.kill_failed))
        is KillState.Tried -> {
            if (state.names.isEmpty()) {
                NoteText(stringResource(R.string.kill_try_none))
            } else {
                NoteText(stringResource(R.string.kill_tried, state.names.joinToString()))
            }
            if (state.failed > 0) NoteText(stringResource(R.string.kill_try_failed, state.failed))
        }
    }
}

@Composable
internal fun KillConfirmDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.kill_confirm_title)) },
        text = { Text(stringResource(R.string.kill_confirm_body)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.kill_confirm_yes)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.kill_cancel)) } },
    )
}

/** The "Kill all" button with its confirmation and result, used on Home and Device. */
@Composable
fun KillButton(killer: AppKiller, settings: KillSettingsRepository) {
    val state by killer.state.collectAsStateWithLifecycle()
    val current by settings.settings.collectAsStateWithLifecycle<KillSettings?>(null)
    var confirming by rememberSaveable { mutableStateOf(false) }
    if (confirming) {
        KillConfirmDialog(
            onConfirm = { confirming = false; killer.killAll() },
            onDismiss = { confirming = false },
        )
    }
    PrimaryButton(
        stringResource(R.string.quick_kill),
        onClick = { if (current?.confirm == false) killer.killAll() else confirming = true },
        enabled = current != null && state != KillState.Running,
    )
    // The Device Owner check reports in Kill settings, not under this button.
    if (state !is KillState.Tested) KillOutcome(state)
}
