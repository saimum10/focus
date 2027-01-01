package com.focus.app.ui.kill

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.focus.app.R
import com.focus.app.domain.AppKiller
import com.focus.app.domain.KillAvailability
import com.focus.app.domain.KillState
import com.focus.app.domain.KillMethod
import com.focus.app.domain.KillSettings
import com.focus.app.domain.KillSettingsRepository
import com.focus.app.domain.ScreenOffKillControl
import com.focus.app.ui.components.ActionRow
import com.focus.app.ui.components.FocusScreen
import com.focus.app.ui.components.Hairline
import com.focus.app.ui.components.LearnMoreSheet
import com.focus.app.ui.components.NavRow
import com.focus.app.ui.components.NoteText
import com.focus.app.ui.components.SectionCard
import com.focus.app.ui.components.SelectableRow
import com.focus.app.ui.components.SwitchRow
import kotlinx.coroutines.launch
import java.io.IOException

@Composable
private fun RiskDialog(title: Int, body: Int, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = { Text(stringResource(body)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.kill_turn_on)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.kill_cancel)) } },
    )
}

private fun KillMethod.note() = if (this == KillMethod.Auto) R.string.kill_method_note else null

/** The kill methods as a single choice, with the Device Owner check under them. */
@Composable
private fun MethodDialog(
    selected: KillMethod,
    onSelect: (KillMethod) -> Unit,
    onDismiss: () -> Unit,
    check: @Composable () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.kill_method)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                KillMethod.entries.forEach { method ->
                    SelectableRow(
                        title = stringResource(method.label()),
                        supporting = method.note()?.let { stringResource(it) },
                        selected = method == selected,
                        onClick = { onSelect(method) },
                    )
                }
                check()
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.kill_cancel)) } },
    )
}

@Composable
fun KillSettingsScreen(
    killer: AppKiller,
    settings: KillSettingsRepository,
    screenOff: ScreenOffKillControl,
    onOpenWhitelist: () -> Unit,
    onBack: () -> Unit,
) {
    val current by settings.settings.collectAsStateWithLifecycle(KillSettings())
    val scope = rememberCoroutineScope()
    var askSystem by rememberSaveable { mutableStateOf(false) }
    var askScreenOff by rememberSaveable { mutableStateOf(false) }
    var watcherFailed by rememberSaveable { mutableStateOf(false) }
    var learn by remember { mutableStateOf(false) }
    var pickMethod by rememberSaveable { mutableStateOf(false) }
    val state by killer.state.collectAsStateWithLifecycle()
    // Shizuku is started outside the app, so ask again on every return.
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        resumes++
        onPauseOrDispose {}
    }
    val availability by produceState<KillAvailability?>(null, resumes, state, current) {
        value = killer.availability()
    }

    // A failed write leaves the old value showing, which is the truth.
    fun save(change: (KillSettings) -> KillSettings, after: () -> Unit = {}) {
        scope.launch {
            try {
                settings.update(change)
                after()
            } catch (_: IOException) {
            }
        }
    }

    fun setScreenOff(on: Boolean) = save({ it.copy(autoOnScreenOff = on) }) {
        watcherFailed = !screenOff.sync(on)
    }

    if (askSystem) {
        RiskDialog(
            R.string.kill_system,
            R.string.kill_system_confirm,
            onConfirm = { askSystem = false; save({ it.copy(includeSystem = true) }) },
            onDismiss = { askSystem = false },
        )
    }
    if (askScreenOff) {
        RiskDialog(
            R.string.kill_screen_off,
            R.string.kill_screen_off_confirm,
            onConfirm = { askScreenOff = false; setScreenOff(true) },
            onDismiss = { askScreenOff = false },
        )
    }
    if (pickMethod) {
        MethodDialog(
            selected = current.method,
            onSelect = { method -> pickMethod = false; save({ it.copy(method = method) }) },
            onDismiss = { pickMethod = false },
        ) {
            if (availability?.canTestOwner == true) {
                Hairline()
                ActionRow(
                    title = stringResource(R.string.kill_test),
                    supporting = stringResource(R.string.kill_test_hint),
                    action = stringResource(R.string.kill_test_run),
                    onAction = killer::testOwnerMethod,
                    enabled = state != KillState.Running,
                )
                if (state !is KillState.Done) KillOutcome(state)
            }
        }
    }
    if (learn) {
        LearnMoreSheet(stringResource(R.string.kill_settings), stringResource(R.string.kill_learn)) { learn = false }
    }

    FocusScreen(title = stringResource(R.string.kill_settings), onBack = onBack) {
        SectionCard(stringResource(R.string.kill_method)) {
            NavRow(stringResource(current.method.label()), current.method.note()?.let { stringResource(it) }) {
                pickMethod = true
            }
            if (current.method == KillMethod.OwnerHide) {
                Hairline()
                ActionRow(
                    title = stringResource(R.string.kill_try),
                    supporting = stringResource(R.string.kill_try_hint),
                    action = stringResource(R.string.kill_try_run),
                    onAction = killer::tryOwnerHide,
                    enabled = state != KillState.Running,
                )
                if (state is KillState.Tried) KillOutcome(state)
            }
        }
        SectionCard(stringResource(R.string.settings_whitelist)) {
            NavRow(stringResource(R.string.allowed_title), stringResource(R.string.kill_whitelist_sub), onOpenWhitelist)
        }
        KillQuickAccess()
        SectionCard(stringResource(R.string.kill_heading)) {
            SwitchRow(
                title = stringResource(R.string.kill_system),
                supporting = stringResource(R.string.kill_system_sub),
                checked = current.includeSystem,
                onCheckedChange = { on -> if (on) askSystem = true else save({ it.copy(includeSystem = false) }) },
                onLearnMore = { learn = true },
            )
            SwitchRow(
                title = stringResource(R.string.kill_confirm_setting),
                supporting = stringResource(R.string.kill_confirm_setting_sub),
                checked = current.confirm,
                onCheckedChange = { on -> save({ it.copy(confirm = on) }) },
                onLearnMore = { learn = true },
            )
            SwitchRow(
                title = stringResource(R.string.kill_screen_off),
                supporting = stringResource(R.string.kill_screen_off_sub),
                checked = current.autoOnScreenOff,
                onCheckedChange = { if (it) askScreenOff = true else setScreenOff(false) },
                onLearnMore = { learn = true },
            )
            if (watcherFailed) NoteText(stringResource(R.string.kill_screen_off_failed))
        }
    }
}
