package com.focus.app.domain

/** Short codes a person can quote. They carry no package names or other details. */
enum class CleanupCode(val code: String) {
    StateUnreadable("FC-S01"),
    JournalUnreadable("FC-J01"),
    JournalWriteFailed("FC-J02"),
    AppsStillBlocked("FC-R01"),
    LockTaskNotCleared("FC-R02"),
    UninstallBlockNotCleared("FC-R03"),
    DndNotRestored("FC-R04"),
    DeviceOwnerLost("FC-B01"),
}

/** What the enforcer still has to undo, and why it has not been able to. */
data class CleanupInfo(
    /** Something fOCUS changed is not confirmed undone, and no session is applied. */
    val pending: Boolean = false,
    val journalUnreadable: Boolean = false,
    /** Apps recorded as possibly still suspended. */
    val blockedCount: Int = 0,
    /** The backend that made the changes, if recorded. */
    val backend: DeploymentLevel? = null,
    val lastAttemptWallMillis: Long? = null,
    val sessionEndWallMillis: Long? = null,
    val codes: Set<CleanupCode> = emptySet(),
)

/** The engine's account of anything that needs recovery, for the screens. */
data class RecoveryReport(
    val stateUnreadable: Boolean = false,
    /** A running session whose restrictions could not be re-established yet. */
    val restorePending: Boolean = false,
    val cleanup: CleanupInfo = CleanupInfo(),
) {
    val needsAttention: Boolean
        get() = stateUnreadable || restorePending || cleanup.pending || cleanup.journalUnreadable

    /** Manual release is offered only when fOCUS cannot recover by itself, never to end a healthy session early. */
    val manualReleaseAllowed: Boolean get() = stateUnreadable || cleanup.journalUnreadable

    val codes: Set<CleanupCode>
        get() = if (stateUnreadable) cleanup.codes + CleanupCode.StateUnreadable else cleanup.codes
}
