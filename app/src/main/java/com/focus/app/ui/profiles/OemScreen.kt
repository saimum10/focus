package com.focus.app.ui.profiles

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import com.focus.app.R
import com.focus.app.domain.OemIntegration
import com.focus.app.domain.OemReport
import com.focus.app.ui.components.*
import kotlinx.coroutines.launch

/** The phone maker's app cloner: what is there, a way to its screen, and a report for further study. */
@Composable
fun OemScreen(oem: OemIntegration, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val status = remember { oem.status() }
    var report by remember { mutableStateOf<OemReport?>(null) }
    var busy by remember { mutableStateOf(false) }
    var openFailed by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }

    FocusScreen(title = stringResource(R.string.oem_title), onBack = onBack) {
        InfoRow(
            stringResource(R.string.oem_maker),
            stringResource(if (status.oplusDevice) R.string.oem_maker_oplus else R.string.oem_maker_other),
        )
        InfoRow(stringResource(R.string.oem_cloner), status.clonerVersion ?: stringResource(R.string.oem_cloner_missing))
        NoteText(stringResource(R.string.oem_note))
        SecondaryButton(stringResource(R.string.oem_open_settings), { openFailed = !oem.openClonerSettings() })
        if (openFailed) NoteText(stringResource(R.string.oem_open_failed))

        PrimaryButton(
            stringResource(R.string.oem_inspect),
            {
                busy = true
                copied = false
                scope.launch {
                    report = guarded({ OemReport.Failed(it) }) { oem.inspect() }
                    busy = false
                }
            },
            enabled = !busy,
        )
        if (busy) NoteText(stringResource(R.string.profiles_working))
        when (val current = report) {
            null -> Unit
            OemReport.NeedsShizuku -> NoteText(stringResource(R.string.profiles_cap_shizuku))
            is OemReport.Failed -> NoteText(stringResource(R.string.profiles_failed, current.reason))
            is OemReport.Ready -> {
                val label = stringResource(R.string.oem_title)
                SecondaryButton(stringResource(R.string.oem_copy), {
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText(label, current.text()))
                    copied = true
                })
                if (copied) NoteText(stringResource(R.string.oem_copied))
                current.sections.forEach { section ->
                    SectionLabel(section.title)
                    SelectionContainer {
                        Text(
                            section.body,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }
    }
}
