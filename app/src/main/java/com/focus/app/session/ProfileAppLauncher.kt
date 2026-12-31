package com.focus.app.session

import com.focus.app.domain.*
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Opens an app in this user or in one of its profiles, and says why when it cannot.
 *
 * A focus session and the daily limit suspend apps of this user only. The copy in a profile stays
 * usable, so fOCUS must not be the way to it while either one is blocking.
 */
class ProfileAppLauncher(
    private val platform: LaunchPlatform,
    private val sessionIdle: () -> Boolean,
    private val limitReached: suspend () -> Boolean,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun launch(userId: Int, packageName: String, activity: String?): LaunchResult = withContext(io) {
        try {
            refusal(userId, packageName) ?: open(userId, packageName, activity)
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecurityException) {
            LaunchResult.NotAllowed
        } catch (_: Exception) {
            LaunchResult.Failed
        }
    }

    private suspend fun refusal(userId: Int, packageName: String): LaunchResult? {
        // In this user the system itself refuses a suspended app.
        if (userId != platform.ownUserId) {
            if (!sessionIdle()) return LaunchResult.SessionRunning
            if (!platform.isProfileOfOwnUser(userId)) return LaunchResult.SeparateUser
            if (limitReached()) return LaunchResult.LimitReached
            if (platform.isPaused(userId)) return LaunchResult.ProfilePaused
            when (platform.state(userId)) {
                ProfileState.Stopped -> return LaunchResult.ProfileStopped
                ProfileState.Locked -> return LaunchResult.ProfileLocked
                // An unreadable state is left for the system to judge.
                ProfileState.Unlocked, ProfileState.Unknown -> Unit
            }
        }
        if (!platform.isInstalled(userId, packageName)) return LaunchResult.NotInstalled
        if (!platform.isEnabled(userId, packageName)) return LaunchResult.Disabled
        return null
    }

    private fun open(userId: Int, packageName: String, wanted: String?): LaunchResult {
        val found = platform.activities(userId, packageName)
        // A named activity is never swapped for another one.
        val activity = (if (wanted == null) found.firstOrNull() else wanted.takeIf { it in found })
            ?: return LaunchResult.NoActivity
        return if (platform.start(userId, packageName, activity)) LaunchResult.Started else LaunchResult.NoActivity
    }
}
