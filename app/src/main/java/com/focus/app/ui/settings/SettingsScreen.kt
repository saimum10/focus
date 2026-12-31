package com.focus.app.ui.settings

import android.content.pm.PackageManager
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.focus.app.R
import com.focus.app.ui.components.FocusScreen
import com.focus.app.ui.components.InfoRow
import com.focus.app.ui.components.LearnMoreSheet
import com.focus.app.ui.components.NavRow
import com.focus.app.ui.components.SectionCard
import com.focus.app.ui.components.SwitchRow

/** Grouped settings: Setup, Appearance, Whitelist, Safety & Recovery, About. */
@Composable
fun SettingsScreen(
    onOpenAppearance: () -> Unit,
    onOpenGuide: () -> Unit,
    onOpenIntro: () -> Unit,
    onOpenEmergency: () -> Unit,
    onOpenTrusted: () -> Unit,
    onOpenAudit: () -> Unit,
    onOpenRecoveryStatus: () -> Unit,
    onOpenAllowed: () -> Unit,
    onOpenRoute: (String) -> Unit,
    protectionEnabled: Boolean,
    onToggleProtection: () -> Unit,
) {
    val context = LocalContext.current
    val versionName = remember(context) {
        val info = try {
            context.packageManager.getPackageInfo(context.packageName, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
        info?.versionName ?: "—"
    }
    var confirming by rememberSaveable { mutableStateOf(false) }
    // Title and body string ids of the open "Learn more" sheet.
    var learn by remember { mutableStateOf<Pair<Int, Int>?>(null) }

    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(stringResource(R.string.session_protect_title)) },
            text = { Text(stringResource(R.string.session_protect_confirm)) },
            confirmButton = {
                TextButton(onClick = { confirming = false; onToggleProtection() }) {
                    Text(stringResource(R.string.session_protect_enable))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirming = false }) { Text(stringResource(R.string.session_protect_cancel)) }
            },
        )
    }
    learn?.let { (title, body) ->
        LearnMoreSheet(stringResource(title), stringResource(body)) { learn = null }
    }

    FocusScreen(title = stringResource(R.string.settings_title), onBack = null) {
        SectionCard(stringResource(R.string.settings_setup)) {
            NavRow(stringResource(R.string.guide_title), stringResource(R.string.settings_guide_sub), onOpenGuide)
            NavRow(stringResource(R.string.settings_intro), stringResource(R.string.settings_intro_sub), onOpenIntro)
        }

        SectionCard(stringResource(R.string.settings_appearance)) {
            NavRow(
                stringResource(R.string.settings_appearance),
                stringResource(R.string.settings_appearance_sub),
                onOpenAppearance,
            )
        }

        SectionCard(stringResource(R.string.settings_whitelist)) {
            NavRow(stringResource(R.string.allowed_title), stringResource(R.string.settings_allowed_sub), onOpenAllowed)
        }

        SectionCard(stringResource(R.string.pm_title)) {
            NavRow(stringResource(R.string.pm_profile_settings), null) { onOpenRoute("profiles") }
            NavRow(stringResource(R.string.pm_app_management), null) { onOpenRoute("app_manager") }
            NavRow(stringResource(R.string.oem_title), null) { onOpenRoute("oem") }
            NavRow(stringResource(R.string.pm_caps), null) { onOpenRoute("capabilities") }
        }

        SectionCard(stringResource(R.string.settings_safety)) {
            NavRow(stringResource(R.string.emergency_title), stringResource(R.string.settings_emergency_sub), onOpenEmergency)
            NavRow(stringResource(R.string.trusted_title), stringResource(R.string.settings_trusted_sub), onOpenTrusted)
            NavRow(stringResource(R.string.audit_title), stringResource(R.string.settings_audit_sub), onOpenAudit)
            NavRow(stringResource(R.string.status_title), stringResource(R.string.settings_status_sub), onOpenRecoveryStatus)
            SwitchRow(
                title = stringResource(R.string.session_protect_title),
                supporting = stringResource(R.string.session_protect_sub),
                checked = protectionEnabled,
                onCheckedChange = { if (it) confirming = true else onToggleProtection() },
                onLearnMore = { learn = R.string.session_protect_title to R.string.session_protect_learn },
            )
        }

        SectionCard(stringResource(R.string.settings_about)) {
            NavRow(stringResource(R.string.settings_privacy), stringResource(R.string.settings_privacy_sub)) {
                learn = R.string.settings_privacy to R.string.settings_privacy_body
            }
            NavRow(stringResource(R.string.settings_about), stringResource(R.string.settings_about_sub)) {
                learn = R.string.settings_about to R.string.settings_about_body
            }
            InfoRow(stringResource(R.string.settings_version), versionName)
            InfoRow(stringResource(R.string.settings_package), context.packageName)
        }
    }
}
