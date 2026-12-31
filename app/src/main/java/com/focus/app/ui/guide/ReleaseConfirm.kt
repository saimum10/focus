package com.focus.app.ui.guide

import android.app.Activity
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.focus.app.R
import com.focus.app.ui.components.NoteText
import com.focus.app.ui.components.SecondaryButton

private const val CONFIRM_WORD = "FOCUS"

/**
 * The "Stop managing" button, behind two confirmations so that one stray tap cannot give up
 * Device Owner: the person types [CONFIRM_WORD], then unlocks with the phone's own screen lock.
 * [onConfirmed] runs only after both. fOCUS never sees the phone's PIN.
 */
@Composable
internal fun ConfirmedReleaseButton(onConfirmed: () -> Unit) {
    val context = LocalContext.current
    val keyguard = remember(context) { context.getSystemService(KeyguardManager::class.java) }
    val confirmed by rememberUpdatedState(onConfirmed)
    var asking by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf("") }
    var noScreenLock by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<CancellationSignal?>(null) }
    DisposableEffect(Unit) { onDispose { pending?.cancel() } }

    // Android 8 to 10 use the system's "confirm your screen lock" screen instead of the prompt.
    val oldConfirm = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) confirmed()
    }
    val title = stringResource(R.string.guide_release_action)
    val hint = stringResource(R.string.guide_release_lock_prompt)

    fun askScreenLock() {
        if (keyguard?.isDeviceSecure != true) {
            noScreenLock = true
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val signal = CancellationSignal()
            pending = signal
            promptForScreenLock(context, title, hint, signal) { confirmed() }
        } else {
            @Suppress("DEPRECATION")
            val intent = keyguard.createConfirmDeviceCredentialIntent(title, hint) ?: return
            try {
                oldConfirm.launch(intent)
            } catch (_: ActivityNotFoundException) {
                // No screen to confirm with: nothing is removed.
            }
        }
    }

    SecondaryButton(
        title,
        {
            typed = ""
            noScreenLock = false
            asking = true
        },
    )
    if (noScreenLock) NoteText(stringResource(R.string.guide_release_no_lock))

    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(stringResource(R.string.guide_release_confirm_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.guide_release_confirm_body, CONFIRM_WORD))
                    OutlinedTextField(
                        value = typed,
                        onValueChange = { typed = it },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Characters,
                            autoCorrectEnabled = false,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = typed.trim().equals(CONFIRM_WORD, ignoreCase = true),
                    onClick = {
                        asking = false
                        askScreenLock()
                    },
                ) { Text(stringResource(R.string.guide_release_continue)) }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text(stringResource(R.string.kill_cancel)) } },
        )
    }
}

/** PIN, pattern or password only. A wrong entry or a cancel simply never calls [onSuccess]. */
@RequiresApi(Build.VERSION_CODES.R)
private fun promptForScreenLock(
    context: Context,
    title: String,
    hint: String,
    cancel: CancellationSignal,
    onSuccess: () -> Unit,
) {
    BiometricPrompt.Builder(context)
        .setTitle(title)
        .setDescription(hint)
        .setAllowedAuthenticators(BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        .build()
        .authenticate(
            cancel,
            context.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onSuccess()
            },
        )
}
