package com.focus.app.ui.recovery

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.focus.app.R
import com.focus.app.domain.DeploymentLevel
import com.focus.app.domain.RecoveryReport
import com.focus.app.domain.RestrictionStatus
import com.focus.app.domain.SessionState
import com.focus.app.ui.components.FocusScreen
import com.focus.app.ui.components.InfoRow
import com.focus.app.ui.components.NoteText
import com.focus.app.ui.components.Paragraphs
import com.focus.app.ui.components.PrimaryButton
import com.focus.app.ui.components.SecondaryButton
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** What is still restricted, why, and what the person can do. Shows diagnostic codes, never package names. */
@Composable
fun RecoveryStatusScreen(
    state: SessionState,
    report: RecoveryReport,
    status: RestrictionStatus,
    level: DeploymentLevel,
    releaseFailed: Boolean,
    onRetry: () -> Unit,
    onReleaseManually: () -> Unit,
    onEmergency: () -> Unit,
    onBack: () -> Unit,
) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    val running = state is SessionState.Active || state is SessionState.RecoveryPending
    val releaseOffered = report.manualReleaseAllowed && (!running || report.restorePending)

    FocusScreen(
        title = stringResource(R.string.status_title),
        onBack = onBack,
        actions = {
            PrimaryButton(stringResource(R.string.status_retry), onRetry)
            if (releaseOffered) {
                if (confirming) {
                    SecondaryButton(stringResource(R.string.status_release_confirm), {
                        confirming = false
                        onReleaseManually()
                    })
                } else {
                    SecondaryButton(stringResource(R.string.status_release), { confirming = true })
                }
            }
            SecondaryButton(stringResource(R.string.home_emergency), onEmergency)
        },
    ) {
        NoteText(stringResource(if (report.needsAttention) R.string.status_attention else R.string.status_ok))
        if (confirming && releaseOffered) NoteText(stringResource(R.string.status_release_warning))
        if (releaseFailed) NoteText(stringResource(R.string.status_release_failed))
        InfoRow(
            stringResource(R.string.status_session),
            stringResource(
                when {
                    report.stateUnreadable -> R.string.status_session_unreadable
                    state == SessionState.Restoring -> R.string.status_session_loading
                    running -> R.string.status_session_running
                    else -> R.string.status_session_none
                },
            ),
        )
        InfoRow(stringResource(R.string.status_backend_now), stringResource(level.labelRes()))
        report.cleanup.backend?.let {
            InfoRow(stringResource(R.string.status_backend_used), stringResource(it.labelRes()))
        }
        val blocked = if (status.active) status.suspendedCount else report.cleanup.blockedCount
        InfoRow(stringResource(R.string.status_blocked), blocked.toString())
        report.cleanup.lastAttemptWallMillis?.let {
            InfoRow(stringResource(R.string.status_last_attempt), formatTimestamp(it))
        }
        if (report.codes.isNotEmpty()) {
            InfoRow(stringResource(R.string.status_codes), report.codes.joinToString { it.code })
        }
        Paragraphs(stringResource(R.string.status_help))
    }
}

private fun formatTimestamp(millis: Long): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

private fun DeploymentLevel.labelRes(): Int = when (this) {
    DeploymentLevel.DeviceOwner -> R.string.status_level_owner
    DeploymentLevel.Shizuku -> R.string.status_level_shizuku
    DeploymentLevel.Regular -> R.string.status_level_regular
}
