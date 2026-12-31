package com.focus.app.domain

import kotlinx.coroutines.flow.Flow

private const val DISABLED = 1
private const val SYSTEM = 2
private const val PROTECTED = 4

/** One app in one user. The same package in another user is a different entry. */
data class ProfileApp(
    val packageName: String,
    val label: String,
    val enabled: Boolean,
    val system: Boolean,
    /** Never disabled or uninstalled by fOCUS. */
    val protected: Boolean,
    /** The launcher activity, where the list has one entry per activity. */
    val activity: String? = null,
    val hasLauncher: Boolean = true,
) {
    /** Unique within one user's list. */
    val key: String get() = "$packageName/${activity.orEmpty()}"

    /** One row of text, for passing between users. */
    fun encode(): String {
        val flags = (if (enabled) 0 else DISABLED) or (if (system) SYSTEM else 0) or (if (protected) PROTECTED else 0)
        return "$flags\t$packageName\t${label.replace('\t', ' ').replace('\n', ' ')}"
    }

    companion object {
        fun decode(row: String): ProfileApp? {
            val parts = row.split('\t', limit = 3)
            val flags = parts[0].toIntOrNull() ?: return null
            if (parts.size != 3 || parts[1].isEmpty()) return null
            return ProfileApp(parts[1], parts[2], flags and DISABLED == 0, flags and SYSTEM != 0, flags and PROTECTED != 0)
        }
    }
}

enum class AppFilter { All, User, System, Disabled }

fun List<ProfileApp>.matching(query: String, filter: AppFilter): List<ProfileApp> {
    val wanted = query.trim()
    return filter {
        when (filter) {
            AppFilter.All -> true
            AppFilter.User -> !it.system
            AppFilter.System -> it.system
            AppFilter.Disabled -> !it.enabled
        } && (it.label.contains(wanted, ignoreCase = true) || it.packageName.contains(wanted, ignoreCase = true))
    }.sortedBy { it.label.lowercase() }
}

enum class ProfileAppAction { Install, Uninstall, Enable, Disable }

enum class ActionResult { Done, SessionRunning, NotConnected, Protected, Failed }

enum class AppsProblem { NeedsDeviceOwner, NotConnected, Unreadable, ProfileStopped, ProfileLocked }

/**
 * [manageable] is true only where fOCUS is the profile owner of that user. [launchable] is true for
 * this user and its clone or work profiles: apps of a separate user cannot be shown from here.
 */
data class AppList(
    val apps: List<ProfileApp>,
    val manageable: Boolean,
    val problem: AppsProblem? = null,
    val launchable: Boolean = false,
    /** The user is the phone maker's clone profile. */
    val clone: Boolean = false,
    /** For a clone profile: packages the current user has too. */
    val alsoHere: Set<String> = emptySet(),
)

enum class LaunchResult {
    Started, SessionRunning, LimitReached, SeparateUser, ProfilePaused, ProfileStopped, ProfileLocked,
    NotInstalled, Disabled, NoActivity, NotAllowed, Failed,
}

/** What a launch needs from Android. Calls block and may throw [SecurityException]. */
interface LaunchPlatform {
    val ownUserId: Int
    /** A clone or work profile of this user. */
    fun isProfileOfOwnUser(userId: Int): Boolean
    /** A work profile the person has paused. */
    fun isPaused(userId: Int): Boolean
    fun state(userId: Int): ProfileState
    fun isInstalled(userId: Int, packageName: String): Boolean
    fun isEnabled(userId: Int, packageName: String): Boolean
    /** Class names of the enabled launcher activities. */
    fun activities(userId: Int, packageName: String): List<String>
    /** False when the activity is not there any more. */
    fun start(userId: Int, packageName: String, activity: String): Boolean
}

interface ProfileApps {
    suspend fun list(userId: Int): AppList
    /** Apps of this user that [userId] does not have. */
    suspend fun installable(userId: Int): List<ProfileApp>
    suspend fun act(userId: Int, packageName: String, action: ProfileAppAction): ActionResult
    /** Opens the app in [userId]. A null [activity] means its first launcher activity. */
    suspend fun launch(userId: Int, packageName: String, activity: String?): LaunchResult
    /** PNG bytes, or null. */
    suspend fun icon(userId: Int, packageName: String): ByteArray?
    /** Apps or profiles changed. Collect while a list is on screen. */
    fun changes(): Flow<Unit>
    /** Drops the connections to other users. */
    fun close()
}
