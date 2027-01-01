package com.focus.app.domain

import kotlinx.coroutines.flow.Flow

/** Android users and profiles as fOCUS can see them. Plain Kotlin: nothing here is guessed. */
enum class ProfileType { Owner, FullUser, Managed, Clone, Other, Unknown }

/** [Locked] and [Unlocked] are both running. */
enum class ProfileState { Unlocked, Locked, Stopped, Unknown }

enum class NewProfileType { FullUser, Managed, Clone }

enum class CapabilityStatus {
    AVAILABLE,
    REQUIRES_DEVICE_OWNER,
    REQUIRES_PRIVILEGED_PERMISSION,
    REQUIRES_OEM_API,
    UNSUPPORTED,
    UNKNOWN,
}

data class ProfileCapabilities(
    val listAllUsers: CapabilityStatus,
    val createFullUser: CapabilityStatus,
    val createManagedProfile: CapabilityStatus,
    val createCloneProfile: CapabilityStatus,
    val removeUser: CapabilityStatus,
) {
    fun create(type: NewProfileType): CapabilityStatus = when (type) {
        NewProfileType.FullUser -> createFullUser
        NewProfileType.Managed -> createManagedProfile
        NewProfileType.Clone -> createCloneProfile
    }
}

data class ProfileInfo(
    val userId: Int,
    /** Never reused by Android, unlike [userId]. Negative when the system does not tell. */
    val serial: Long,
    val name: String?,
    val type: ProfileType,
    val state: ProfileState,
    val isCurrent: Boolean,
    val appCount: Int? = null,
    /** Apps that are not part of the system. Null when only launcher entries could be counted. */
    val userAppCount: Int? = null,
    val isManagedByFocus: Boolean = false,
    /** The user a profile belongs to. Null for a full user, or when the system does not tell. */
    val parentId: Int? = null,
)

/** Any full or work profile, whoever made it. Never the main user, the current one, or an OEM clone profile. */
val ProfileInfo.canDelete: Boolean
    get() = serial >= 0 && !isCurrent && userId != 0 &&
        (type == ProfileType.FullUser || type == ProfileType.Managed)

/** Any running (or not known to be stopped) user except the main and the current one. */
val ProfileInfo.canStop: Boolean
    get() = serial >= 0 && !isCurrent && userId != 0 && state != ProfileState.Stopped

/** [complete] is false when there may be users this app is not allowed to see. */
data class ProfileListing(val profiles: List<ProfileInfo>, val complete: Boolean, val error: String? = null)

sealed interface CreateOutcome {
    data class Created(val userId: Int) : CreateOutcome
    data class Refused(val reason: String) : CreateOutcome
}

sealed interface ProfileResult {
    data object Done : ProfileResult
    /** The system accepted the request, but the result could not be seen yet. */
    data object Unconfirmed : ProfileResult
    data object SessionRunning : ProfileResult
    data object InvalidName : ProfileResult
    data object NotAllowed : ProfileResult
    data class Unavailable(val status: CapabilityStatus) : ProfileResult
    data class Failed(val reason: String) : ProfileResult
}

/** What the device can do. Every call except [capabilities] and [changes] blocks. */
interface ProfilePlatform {
    fun capabilities(): ProfileCapabilities
    fun list(): ProfileListing
    fun create(type: NewProfileType, name: String): CreateOutcome
    /** Null when the system accepted the removal, otherwise what it said. */
    fun remove(profile: ProfileInfo): String?
    fun serialOf(userId: Int): Long
    /** Ends every process of that user. Null when the system accepted it, otherwise what it said. */
    fun stop(profile: ProfileInfo): String? = "Stopping is not supported here"
    fun changes(): Flow<Unit>
}

/** Serial number to name, for the profiles fOCUS created. */
interface CreatedProfilesStore {
    suspend fun load(): Map<Long, String>
    suspend fun save(profiles: Map<Long, String>)
}

/** What the screen uses. */
interface Profiles {
    fun capabilities(): ProfileCapabilities
    suspend fun list(): ProfileListing
    suspend fun create(type: NewProfileType, name: String): ProfileResult
    suspend fun delete(serial: Long): ProfileResult
    suspend fun stop(serial: Long): ProfileResult = ProfileResult.Failed("Stopping is not supported here")
    fun changes(): Flow<Unit>
}
