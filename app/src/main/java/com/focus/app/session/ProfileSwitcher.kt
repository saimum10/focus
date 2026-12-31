package com.focus.app.session

import com.focus.app.domain.*
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val MAIN_USER = 0
private const val CHECKS = 8
private const val CHECK_PAUSE_MILLIS = 500L

/**
 * Switches to a user, or gets a profile ready, one request at a time.
 *
 * A focus session and the daily limit hold apps of this user only, so fOCUS must not be the way
 * round them. Going back to the main user is never held back: nobody may be stuck in another user.
 */
class ProfileSwitcher(
    private val profiles: Profiles,
    private val platform: SwitchPlatform,
    private val sessionIdle: () -> Boolean,
    private val limitReached: suspend () -> Boolean,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ProfileSwitching {
    private val lock = Mutex()

    override fun capability(profile: ProfileInfo): CapabilityStatus = when (profile.type.switchKind) {
        SwitchKind.User -> platform.userSwitchCapability(profile.userId)
        SwitchKind.WorkProfile, SwitchKind.CloneProfile ->
            if (platform.isProfileOfOwnUser(profile.userId)) CapabilityStatus.AVAILABLE else CapabilityStatus.UNSUPPORTED
        null -> CapabilityStatus.UNKNOWN
    }

    override fun canReturnToMain() = platform.canReturnToMain()

    override suspend fun switch(userId: Int, serial: Long): SwitchResult = guarded {
        when {
            userId == platform.ownUserId -> SwitchResult.AlreadyCurrent
            userId != MAIN_USER && !sessionIdle() -> SwitchResult.SessionRunning
            userId != MAIN_USER && limitReached() -> SwitchResult.LimitReached
            else -> {
                // Looked up again now: the user id on screen may belong to another profile by this time.
                val target = profiles.list().profiles.firstOrNull { it.userId == userId && it.serial == serial }
                when (target?.type?.switchKind) {
                    null -> if (target == null) SwitchResult.NotFound else SwitchResult.NotSupported
                    SwitchKind.User -> switchUser(userId)
                    SwitchKind.WorkProfile, SwitchKind.CloneProfile -> prepare(userId)
                }
            }
        }
    }

    override suspend fun returnToMain(): SwitchResult = guarded {
        if (platform.ownUserId == MAIN_USER) SwitchResult.AlreadyCurrent else switchUser(MAIN_USER)
    }

    private suspend fun switchUser(userId: Int): SwitchResult {
        val status = platform.userSwitchCapability(userId)
        if (status != CapabilityStatus.AVAILABLE) return SwitchResult.Unavailable(status)
        platform.switchTo(userId)?.let { return SwitchResult.Failed(it) }
        repeat(CHECKS) {
            when (platform.isOnScreen(userId)) {
                true -> return SwitchResult.Switched
                null -> return SwitchResult.Requested
                false -> delay(CHECK_PAUSE_MILLIS)
            }
        }
        return SwitchResult.Requested
    }

    private suspend fun prepare(userId: Int): SwitchResult {
        if (!platform.isProfileOfOwnUser(userId)) return SwitchResult.SeparateUser
        if (platform.isPaused(userId)) {
            val turnedOn = try {
                platform.turnOn(userId)
            } catch (_: SecurityException) {
                false
            }
            if (!turnedOn) return SwitchResult.NeedsSystemToggle
        } else if (platform.state(userId) == ProfileState.Stopped) {
            if (!platform.canStartProfile()) {
                return SwitchResult.Unavailable(CapabilityStatus.REQUIRES_PRIVILEGED_PERMISSION)
            }
            platform.startProfile(userId)?.let { return SwitchResult.Failed(it) }
        }
        var state = platform.state(userId)
        var checks = 1
        while ((state == ProfileState.Stopped || state == ProfileState.Locked) && checks < CHECKS) {
            delay(CHECK_PAUSE_MILLIS)
            state = platform.state(userId)
            checks++
        }
        return when (state) {
            // An unreadable state is left for the system to judge when an app is opened.
            ProfileState.Unlocked, ProfileState.Unknown -> SwitchResult.ProfileReady
            ProfileState.Locked -> SwitchResult.Locked
            ProfileState.Stopped -> SwitchResult.NotStarted
        }
    }

    private suspend fun guarded(work: suspend () -> SwitchResult): SwitchResult = lock.withLock {
        withContext(io) {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SwitchResult.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }
}
