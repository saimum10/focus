package com.focus.app.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.focus.app.R
import com.focus.app.ui.components.FocusScreen
import com.focus.app.ui.components.NavRow
import com.focus.app.ui.components.PrimaryButton
import com.focus.app.ui.components.SectionCard

/** Root of the Focus tab: start or view a session, and past activity. */
@Composable
fun FocusTabScreen(
    sessionRunning: Boolean,
    canStart: Boolean,
    onNewSession: () -> Unit,
    onViewSession: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenStats: () -> Unit,
) {
    FocusScreen(
        title = stringResource(R.string.tab_focus),
        onBack = null,
        actions = {
            if (sessionRunning) {
                PrimaryButton(stringResource(R.string.home_view_session), onViewSession)
            } else if (canStart) {
                PrimaryButton(stringResource(R.string.home_new_session), onNewSession)
            }
        },
    ) {
        SectionCard(stringResource(R.string.settings_activity)) {
            NavRow(stringResource(R.string.history_title), stringResource(R.string.settings_history_sub), onOpenHistory)
            NavRow(stringResource(R.string.stats_title), stringResource(R.string.settings_stats_sub), onOpenStats)
        }
    }
}

/** Root of the Device tab: backend facts and setup. */
@Composable
fun DeviceTabScreen(
    onOpenGuide: () -> Unit,
    kill: @Composable () -> Unit,
    status: @Composable () -> Unit,
) {
    FocusScreen(title = stringResource(R.string.tab_device), onBack = null) {
        kill()
        status()
        SectionCard(stringResource(R.string.settings_setup)) {
            NavRow(stringResource(R.string.guide_title), stringResource(R.string.settings_guide_sub), onOpenGuide)
        }
    }
}
