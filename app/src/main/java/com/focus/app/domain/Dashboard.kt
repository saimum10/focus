package com.focus.app.domain

/** Device Owner is the primary backend, so this always describes it, even when Shizuku is in use. */
enum class OwnerBadge { Active, EnforcementFailed, AdminOnly, NotProvisioned }

fun ownerBadge(caps: DeviceCapabilities, status: RestrictionStatus): OwnerBadge = when {
    caps.level == DeploymentLevel.DeviceOwner ->
        if (status.active && (status.notRestrictedCount > 0 || status.protectedStillBlocked > 0 || status.recoveryPending))
            OwnerBadge.EnforcementFailed else OwnerBadge.Active
    caps.adminActive -> OwnerBadge.AdminOnly
    else -> OwnerBadge.NotProvisioned
}
