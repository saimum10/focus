package com.focus.app.ui.guide

import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import com.focus.app.R
import com.focus.app.domain.SecondSpace
import com.focus.app.domain.SpaceState
import com.focus.app.ui.components.NoteText
import com.focus.app.ui.components.SecondaryButton
import com.focus.app.ui.components.SectionLabel
import com.focus.app.ui.profiles.SwitchConfirmDialog

/** The way back from a second space. Users are made and managed on the Users and profiles page only. */
@Composable
internal fun SecondSpaceSection(space: SecondSpace, state: SpaceState, onOpenProfiles: () -> Unit) {
    if (!state.canManage && !state.insideSpace) return
    var confirming by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    SectionLabel(stringResource(R.string.space_heading))
    if (state.insideSpace) {
        SecondaryButton(stringResource(R.string.space_return), { confirming = true })
    } else {
        NoteText(stringResource(R.string.space_note))
        SecondaryButton(stringResource(R.string.profiles_title), onOpenProfiles)
    }
    if (failed) NoteText(stringResource(R.string.space_failed))

    if (confirming) {
        SwitchConfirmDialog(
            onConfirm = {
                confirming = false
                failed = !space.returnToMain()
            },
            onDismiss = { confirming = false },
        )
    }
}
