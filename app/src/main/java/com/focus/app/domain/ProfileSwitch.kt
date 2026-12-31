package com.focus.app.domain

/** What "Switch" means for one kind of profile. These are not the same operation. */
enum class SwitchKind {
    /** A full user: the screen changes to it. */
    User,
    /** A work profile: it has no screen of its own, so it is turned on and its apps are shown. */
    WorkProfile,
    /** An OEM clone: it runs beside its parent, so it is started if needed and its apps are shown. */
    CloneProfile,
}

/** Null when the type is not known: nothing is guessed. */
val ProfileType.switchKind: SwitchKind?
    get() = when (this) {
        ProfileType.Owner, ProfileType.FullUser -> SwitchKind.User
        ProfileType.Managed -> SwitchKind.WorkProfile
        ProfileType.Clone -> SwitchKind.CloneProfile
        ProfileType.Other, ProfileType.Unknown -> null
    }

sealed interface SwitchResult {
    /** The other user is on screen. */
    data object Switched : SwitchResult
    /** The system accepted the request, but the change could not be seen. */
    data object Requested : SwitchResult
    /** The profile is running: show its apps. */
    data object ProfileReady : SwitchResult
    data object AlreadyCurrent : SwitchResult
    data object SessionRunning : SwitchResult
    data object LimitReached : SwitchResult
    data object NotFound : SwitchResult
    data object NotSupported : SwitchResult
    /** A profile that belongs to a different user. */
    data object SeparateUser : SwitchResult
    /** A paused work profile that only the person (or the default launcher) can turn on. */
    data object NeedsSystemToggle : SwitchResult
    data object NotStarted : SwitchResult
    data object Locked : SwitchResult
    data class Unavailable(val status: CapabilityStatus) : SwitchResult
    data class Failed(val reason: String) : SwitchResult
}

/** What switching needs from Android. Calls block. */
interface SwitchPlatform {
    val ownUserId: Int
    fun userSwitchCapability(userId: Int): CapabilityStatus
    /** Null when the system accepted the request, otherwise what it said. */
    fun switchTo(userId: Int): String?
    /** Null when it cannot be told. */
    fun isOnScreen(userId: Int): Boolean?
    fun isProfileOfOwnUser(userId: Int): Boolean
    fun isPaused(userId: Int): Boolean
    /** False when the system did not turn the work profile on. */
    fun turnOn(userId: Int): Boolean
    fun state(userId: Int): ProfileState
    fun canStartProfile(): Boolean
    /** Null when the system accepted the request, otherwise what it said. */
    fun startProfile(userId: Int): String?
    /** True inside a user that fOCUS made, where the main user is not listed. */
    fun canReturnToMain(): Boolean
}

/** What the screen uses. */
interface ProfileSwitching {
    fun capability(profile: ProfileInfo): CapabilityStatus
    suspend fun switch(userId: Int, serial: Long): SwitchResult
    fun canReturnToMain(): Boolean
    suspend fun returnToMain(): SwitchResult
}
