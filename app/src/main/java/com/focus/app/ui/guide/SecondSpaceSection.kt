package com.focus.app.ui.guide

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import com.focus.app.R
import com.focus.app.domain.SecondSpace
import com.focus.app.domain.SpaceState
import com.focus.app.ui.components.NoteText
import com.focus.app.ui.components.SecondaryButton
import com.focus.app.ui.components.SectionLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Make, enter and delete the second space. [idle] is false while a focus session runs. */
@Composable
internal fun SecondSpaceSection(space: SecondSpace, state: SpaceState, idle: Boolean, onChanged: () -> Unit) {
    if (!state.canManage && !state.insideSpace) return
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<Long?>(null) }
    val failed = stringResource(R.string.space_failed)

    SectionLabel(stringResource(R.string.space_heading))
    if (state.insideSpace) {
        SecondaryButton(stringResource(R.string.space_return), { if (!space.returnToMain()) error = failed })
    } else {
        NoteText(stringResource(if (idle) R.string.space_note else R.string.space_blocked))
        state.spaces.forEach { id ->
            SecondaryButton(stringResource(R.string.space_enter, id), { if (!space.enter(id)) error = failed }, enabled = idle && !busy)
            SecondaryButton(stringResource(R.string.space_delete, id), { deleting = id }, enabled = idle && !busy)
        }
        if (state.spaces.isEmpty()) {
            SecondaryButton(
                stringResource(R.string.space_create),
                {
                    busy = true
                    scope.launch {
                        error = withContext(Dispatchers.IO) { space.create() }
                        busy = false
                        onChanged()
                    }
                },
                enabled = idle && !busy,
            )
        }
    }
    error?.let { NoteText(it) }

    deleting?.let { id ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.space_delete, id)) },
            text = { Text(stringResource(R.string.space_delete_body)) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    if (!space.delete(id)) error = failed
                    onChanged()
                }) { Text(stringResource(R.string.space_delete_action)) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.kill_cancel)) } },
        )
    }
}
