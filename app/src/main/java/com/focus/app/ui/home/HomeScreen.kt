package com.focus.app.ui.home

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.focus.app.domain.DeviceCapabilities
import com.focus.app.domain.OwnerBadge
import com.focus.app.domain.RestrictionStatus
import com.focus.app.domain.ScreenTimeReading
import com.focus.app.domain.allowsNewSession
import com.focus.app.domain.ownerBadge
import com.focus.app.ui.components.LoadingSkeleton
import com.focus.app.ui.components.NavRow
import com.focus.app.ui.components.SectionCard
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.focus.app.R
import com.focus.app.domain.FinishedSession
import com.focus.app.domain.RecoveryReport
import com.focus.app.domain.RunningSession
import com.focus.app.domain.SessionOutcome
import com.focus.app.domain.SessionState
import com.focus.app.ui.components.FocusScreen
import com.focus.app.ui.components.Hairline
import com.focus.app.ui.components.InfoRow
import com.focus.app.ui.components.NoteText
import com.focus.app.ui.components.PrimaryButton
import com.focus.app.ui.components.SecondaryButton
import com.focus.app.ui.components.TextAction
import com.focus.app.ui.format.endTimeLabel
import com.focus.app.ui.format.formatDurationMillis
import com.focus.app.ui.format.formatRemaining
import com.focus.app.ui.format.rememberNowMillis
import com.focus.app.ui.textRes
import com.focus.app.ui.theme.spacing
import com.focus.app.ui.titleRes

/** Dashboard. Every value comes from real state; what does not exist yet says so. */
@Composable
fun HomeScreen(
    state: SessionState,
    recovery: RecoveryReport,
    caps: DeviceCapabilities?,
    status: RestrictionStatus,
    screenTime: ScreenTimeReading?,
    onRecoveryStatus: () -> Unit,
    remainingMillis: (RunningSession) -> Long,
    onNewSession: () -> Unit,
    onViewSession: () -> Unit,
    onDismiss: () -> Unit,
    onEmergency: () -> Unit,
    blockingStatus: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    FocusScreen(
        title = stringResource(R.string.app_name),
        onBack = null,
        modifier = modifier,
    ) {
        if (recovery.needsAttention) NoteText(stringResource(R.string.home_needs_recovery))
        SectionCard(stringResource(R.string.home_session)) {
            Spacer(Modifier.height(MaterialTheme.spacing.m))
            when (state) {
                SessionState.Restoring -> LoadingSkeleton(2)
                SessionState.Idle, SessionState.Configuring -> {
                    Headline(stringResource(R.string.home_status_idle))
                    NoteText(stringResource(R.string.home_idle_note))
                }
                is SessionState.Starting -> Headline(stringResource(R.string.home_status_starting))
                is SessionState.Active -> {
                    RunningContent(stringResource(R.string.home_status_active), state.session, remainingMillis)
                    TextAction(stringResource(R.string.home_view_session), onViewSession)
                }
                is SessionState.RecoveryPending -> {
                    RunningContent(stringResource(R.string.home_status_recovery), state.session, remainingMillis)
                    NoteText(stringResource(R.string.home_recovery_note))
                    TextAction(stringResource(R.string.home_view_session), onViewSession)
                }
                is SessionState.Finished -> {
                    val headline = when (state.result.outcome) {
                        SessionOutcome.Completed -> R.string.home_status_completed
                        SessionOutcome.Interrupted -> R.string.home_status_interrupted
                        SessionOutcome.Failed -> R.string.home_status_failed
                    }
                    // Never call it finished while the release is not confirmed.
                    Headline(
                        stringResource(if (recovery.cleanup.pending) R.string.home_status_release_pending else headline),
                    )
                    FinishedDetails(state.result)
                    TextAction(stringResource(R.string.home_dismiss), onDismiss)
                }
            }
            Spacer(Modifier.height(MaterialTheme.spacing.m))
        }

        SectionCard(stringResource(R.string.quick_controls)) {
            Spacer(Modifier.height(MaterialTheme.spacing.m))
            PrimaryButton(stringResource(R.string.quick_start), onNewSession, enabled = state.allowsNewSession)
            Spacer(Modifier.height(MaterialTheme.spacing.m))
        }

        SectionCard(stringResource(R.string.home_protection)) {
            blockingStatus()
            Hairline()
            val badge = when (caps?.let { ownerBadge(it, status) }) {
                null -> R.string.home_loading
                OwnerBadge.Active -> R.string.dash_owner_active
                OwnerBadge.EnforcementFailed -> R.string.dash_owner_failed
                OwnerBadge.AdminOnly -> R.string.dash_owner_admin_only
                OwnerBadge.NotProvisioned -> R.string.dash_owner_none
            }
            InfoRow(stringResource(R.string.dash_owner), stringResource(badge))
        }

        ScreenTimeCard(screenTime)

        // Part of the page, so these scroll with it instead of staying pinned at the bottom.
        Spacer(Modifier.height(MaterialTheme.spacing.m))
        if (recovery.needsAttention) {
            SecondaryButton(stringResource(R.string.status_title), onRecoveryStatus)
            Spacer(Modifier.height(MaterialTheme.spacing.s))
        }
        SecondaryButton(stringResource(R.string.home_emergency), onEmergency)
    }
}

@Composable
private fun ScreenTimeCard(reading: ScreenTimeReading?) {
    val context = LocalContext.current
    var noSettings by remember { mutableStateOf(false) }
    SectionCard(stringResource(R.string.screen_time)) {
        Spacer(Modifier.height(MaterialTheme.spacing.m))
        when (reading) {
            null -> LoadingSkeleton(1)
            is ScreenTimeReading.Today -> Headline(formatDurationMillis(reading.millis))
            ScreenTimeReading.Unavailable -> NoteText(stringResource(R.string.screen_time_unavailable))
            ScreenTimeReading.NoPermission -> {
                NoteText(stringResource(R.string.screen_time_permission))
                SecondaryButton(stringResource(R.string.screen_time_allow), onClick = {
                    try {
                        context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                    } catch (_: ActivityNotFoundException) {
                        noSettings = true
                    }
                })
                if (noSettings) NoteText(stringResource(R.string.screen_time_no_settings))
            }
        }
        Spacer(Modifier.height(MaterialTheme.spacing.m))
    }
}

@Composable
private fun Headline(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.semantics { heading() },
    )
}

@Composable
private fun RunningContent(
    heading: String,
    session: RunningSession,
    remainingMillis: (RunningSession) -> Long,
) {
    val spacing = MaterialTheme.spacing
    val now by rememberNowMillis(1_000L)
    // Reading `now` makes this recompute every second; the remaining time itself comes
    // from the session engine's monotonic clock.
    val remaining = remainingMillis(session)
    val left by animateFloatAsState(
        targetValue = (remaining.toFloat() / session.durationMillis.coerceAtLeast(1L)).coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 900, easing = LinearEasing),
        label = "remaining",
    )
    Headline(heading)
    InfoRow(stringResource(R.string.result_mode), stringResource(session.plan.mode.titleRes()))
    Text(
        formatRemaining(remaining),
        style = MaterialTheme.typography.displayMedium,
        color = MaterialTheme.colorScheme.primary,
    )
    LinearProgressIndicator(
        progress = { left },
        modifier = Modifier.fillMaxWidth().padding(vertical = spacing.s),
    )
    InfoRow(stringResource(R.string.home_total), formatDurationMillis(session.durationMillis))
    Text(
        endTimeLabel(now + remaining, now),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun FinishedDetails(result: FinishedSession) {
    InfoRow(stringResource(R.string.result_mode), stringResource(result.mode.titleRes()))
    if (result.outcome != SessionOutcome.Failed) {
        InfoRow(stringResource(R.string.result_active), formatDurationMillis(result.activeMillis))
    }
    result.reason?.let { InfoRow(stringResource(R.string.result_reason), stringResource(it.textRes())) }
}
