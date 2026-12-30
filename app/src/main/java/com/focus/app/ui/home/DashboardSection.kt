package com.focus.app.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.focus.app.R
import com.focus.app.domain.DeviceCapabilities
import com.focus.app.domain.OwnerBadge
import com.focus.app.domain.RestrictionStatus
import com.focus.app.domain.ShizukuState
import com.focus.app.domain.ownerBadge
import com.focus.app.ui.components.InfoRow
import com.focus.app.ui.components.SectionCard

/** Backend and restriction facts, as read from the device. Counts appear only while restrictions are reported. */
@Composable
fun DashboardSection(caps: DeviceCapabilities, status: RestrictionStatus, selectedCount: Int) {
    SectionCard(stringResource(R.string.dash_heading)) {
        val badge = when (ownerBadge(caps, status)) {
            OwnerBadge.Active -> R.string.dash_owner_active
            OwnerBadge.EnforcementFailed -> R.string.dash_owner_failed
            OwnerBadge.AdminOnly -> R.string.dash_owner_admin_only
            OwnerBadge.NotProvisioned -> R.string.dash_owner_none
        }
        InfoRow(stringResource(R.string.dash_owner), stringResource(badge))
        val shizuku = when (caps.shizuku) {
            ShizukuState.Granted -> R.string.dash_shizuku_allowed
            ShizukuState.NotInstalled -> R.string.dash_shizuku_missing
            else -> R.string.dash_shizuku_unavailable
        }
        InfoRow(stringResource(R.string.dash_shizuku), stringResource(shizuku))
        InfoRow(stringResource(R.string.dash_selected), selectedCount.toString())
        if (status.active) {
            InfoRow(stringResource(R.string.dash_restricted), status.suspendedCount.toString())
            InfoRow(stringResource(R.string.dash_failed), status.notRestrictedCount.toString())
            if (status.protectedStillBlocked > 0) {
                InfoRow(stringResource(R.string.dash_protected_blocked), status.protectedStillBlocked.toString())
            }
        }
    }
}
