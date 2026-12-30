package com.focus.app.domain

/**
 * Packages found on this device for each protected role. Detected in `device` (the
 * device decides who the launcher or dialer is); the decision itself lives here.
 */
data class ProtectedRoles(
    val launchers: Set<String> = emptySet(),
    val phone: Set<String> = emptySet(),
    val emergency: Set<String> = emptySet(),
    val settings: Set<String> = emptySet(),
    val keyboard: Set<String> = emptySet(),
    val clock: Set<String> = emptySet(),
    val accessibility: Set<String> = emptySet(),
    /** Chosen by the person, not detected. */
    val alwaysAllowed: Set<String> = emptySet(),
) {
    /** Everything the device needs to stay usable, without the person's own choices. */
    val essential: Set<String> get() = launchers + phone + emergency + settings + keyboard + clock + accessibility
}

/**
 * Decides which apps can never be restricted: fOCUS itself, emergency functions, the
 * phone, the home screen, settings, keyboard, clock, core system components and the
 * apps the person put on the "Always allowed" list. Role detection on the
 * device is the primary signal; the small AOSP list is only a fallback because
 * manufacturers rename packages.
 */
object ProtectionPolicy {
    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

    private val aospBaseline: Map<String, ProtectionReason> = mapOf(
        "com.android.settings" to ProtectionReason.Settings,
        "com.android.systemui" to ProtectionReason.SystemCore,
        "com.android.phone" to ProtectionReason.Phone,
        "com.android.server.telecom" to ProtectionReason.Phone,
        "com.android.emergency" to ProtectionReason.Emergency,
        // Protected: once Shizuku stops, its manager must still open to start it again.
        SHIZUKU_PACKAGE to ProtectionReason.Shizuku,
    )

    fun classify(packageName: String, ownPackage: String, roles: ProtectedRoles): ProtectionReason? = when {
        packageName == ownPackage -> ProtectionReason.ThisApp
        packageName in roles.emergency -> ProtectionReason.Emergency
        packageName in roles.phone -> ProtectionReason.Phone
        packageName in roles.launchers -> ProtectionReason.Launcher
        packageName in roles.settings -> ProtectionReason.Settings
        packageName in roles.keyboard -> ProtectionReason.Keyboard
        packageName in roles.clock -> ProtectionReason.Clock
        packageName in roles.accessibility -> ProtectionReason.Accessibility
        else -> aospBaseline[packageName]
            ?: ProtectionReason.AlwaysAllowed.takeIf { packageName in roles.alwaysAllowed }
    }
}
