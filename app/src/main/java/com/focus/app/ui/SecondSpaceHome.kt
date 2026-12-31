package com.focus.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.focus.app.R
import com.focus.app.ui.components.PrimaryButton
import com.focus.app.ui.components.TextAction
import com.focus.app.ui.profiles.SwitchConfirmDialog

/** What fOCUS opens to inside a user it made: the way back first, everything else one tap further. */
@Composable
internal fun SecondSpaceHome(onReturn: () -> Unit, onOpenAll: () -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, androidx.compose.ui.Alignment.CenterVertically),
    ) {
        PrimaryButton(stringResource(R.string.return_main), { confirming = true }, Modifier.heightIn(min = 96.dp))
        TextAction(stringResource(R.string.return_open_all), onOpenAll)
    }
    if (confirming) {
        SwitchConfirmDialog(
            onConfirm = {
                confirming = false
                onReturn()
            },
            onDismiss = { confirming = false },
        )
    }
}
