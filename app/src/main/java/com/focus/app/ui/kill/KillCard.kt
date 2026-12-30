package com.focus.app.ui.kill

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.focus.app.R
import com.focus.app.domain.AppKiller
import com.focus.app.domain.KillAvailability
import com.focus.app.domain.KillRoute
import com.focus.app.domain.KillSettings
import com.focus.app.domain.KillSettingsRepository
import com.focus.app.domain.KillState
import com.focus.app.ui.components.NavRow
import com.focus.app.ui.components.NoteText
import com.focus.app.ui.components.SecondaryButton
import com.focus.app.ui.components.SectionCard
import com.focus.app.ui.theme.spacing
import kotlinx.coroutines.launch

/** The Device tab's Kill section. */
@Composable
fun KillCard(killer: AppKiller, settings: KillSettingsRepository, onOpenSettings: () -> Unit) {
    val scope = rememberCoroutineScope()
    val state by killer.state.collectAsStateWithLifecycle()
    val current by settings.settings.collectAsStateWithLifecycle(KillSettings())
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        resumes++
        onPauseOrDispose {}
    }
    val availability by produceState<KillAvailability?>(null, resumes, state, current) {
        value = killer.availability()
    }
    SectionCard(stringResource(R.string.kill_heading)) {
        Spacer(Modifier.height(MaterialTheme.spacing.m))
        KillButton(killer, settings)
        when (val route = availability?.route) {
            is KillRoute.Use -> NoteText(
                stringResource(R.string.kill_method_uses, stringResource(route.method.label())),
            )
            is KillRoute.Blocked -> NoteText(stringResource(route.reason.text()))
            null -> Unit
        }
        val stuck = availability?.stuck ?: 0
        if (stuck > 0 && state != KillState.Running) {
            NoteText(stringResource(R.string.kill_stuck, stuck))
            SecondaryButton(stringResource(R.string.kill_release), onClick = {
                scope.launch {
                    killer.recover()
                    resumes++
                }
            })
        }
        NavRow(stringResource(R.string.kill_settings), stringResource(R.string.kill_settings_sub), onOpenSettings)
    }
}
