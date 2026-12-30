package com.focus.app.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class OwnerBadgeTest {
    private fun caps(level: DeploymentLevel, admin: Boolean = false) =
        DeviceCapabilities(level, false, false, false, false, adminActive = admin)

    @Test fun adminAloneIsNotOwner() =
        assertEquals(OwnerBadge.AdminOnly, ownerBadge(caps(DeploymentLevel.Regular, true), RestrictionStatus()))

    @Test fun shizukuIsNotOwner() =
        assertEquals(OwnerBadge.NotProvisioned, ownerBadge(caps(DeploymentLevel.Shizuku), RestrictionStatus()))

    @Test fun partialEnforcementIsNotReportedAsActive() = assertEquals(
        OwnerBadge.EnforcementFailed,
        ownerBadge(caps(DeploymentLevel.DeviceOwner), RestrictionStatus(active = true, notRestrictedCount = 1)),
    )
}
