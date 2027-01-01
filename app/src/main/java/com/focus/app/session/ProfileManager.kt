package com.focus.app.session

import com.focus.app.domain.*
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val MAX_NAME = 30
private const val CHECKS = 6
private const val CHECK_PAUSE_MILLIS = 500L

/** The one place that creates and deletes profiles, one operation at a time. */
class ProfileManager(
    private val platform: ProfilePlatform,
    private val store: CreatedProfilesStore,
    /** False while a focus session runs: a new user would have none of its restrictions. */
    private val sessionIdle: () -> Boolean,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Called with the serial number once a removal was confirmed. */
    private val onRemoved: suspend (Long) -> Unit = {},
) : Profiles {
    private val lock = Mutex()

    override fun capabilities() = platform.capabilities()

    override fun changes() = platform.changes()

    override suspend fun list(): ProfileListing = withContext(io) {
        val listing = platform.list()
        val mine = store.load()
        listing.copy(
            profiles = listing.profiles.map {
                val own = it.serial >= 0 && it.serial in mine
                it.copy(isManagedByFocus = own, name = it.name ?: if (own) mine[it.serial] else null)
            }.sortedBy { it.userId },
        )
    }

    // NonCancellable: leaving the screen must not lose the record of a user that was just made.
    override suspend fun create(type: NewProfileType, name: String): ProfileResult = withContext(NonCancellable) {
        lock.withLock {
            val clean = name.trim()
            val status = platform.capabilities().create(type)
            when {
                !sessionIdle() -> ProfileResult.SessionRunning
                !validName(clean) -> ProfileResult.InvalidName
                status != CapabilityStatus.AVAILABLE -> ProfileResult.Unavailable(status)
                else -> when (val outcome = withContext(io) { platform.create(type, clean) }) {
                    is CreateOutcome.Refused -> ProfileResult.Failed(outcome.reason)
                    is CreateOutcome.Created -> record(outcome.userId, clean)
                }
            }
        }
    }

    override suspend fun delete(serial: Long): ProfileResult = withContext(NonCancellable) {
        lock.withLock {
            if (!sessionIdle()) return@withLock ProfileResult.SessionRunning
            val status = platform.capabilities().removeUser
            if (status != CapabilityStatus.AVAILABLE) return@withLock ProfileResult.Unavailable(status)
            // Looked up again now: the user id on screen may belong to another profile by this time.
            val target = list().profiles.firstOrNull { it.serial == serial }
            if (target == null || !target.canDelete) return@withLock ProfileResult.NotAllowed
            val refusal = withContext(io) { platform.remove(target) }
            if (refusal != null) return@withLock ProfileResult.Failed(refusal)
            repeat(CHECKS) {
                val now = list()
                if (now.error == null && now.profiles.none { it.serial == serial }) {
                    store.save(store.load() - serial)
                    onRemoved(serial)
                    return@withLock ProfileResult.Done
                }
                delay(CHECK_PAUSE_MILLIS)
            }
            ProfileResult.Unconfirmed
        }
    }

    override suspend fun stop(serial: Long): ProfileResult = withContext(NonCancellable) {
        lock.withLock {
            // Looked up again now, for the same reason as in delete.
            val target = list().profiles.firstOrNull { it.serial == serial }
                ?: return@withLock ProfileResult.Failed("That user no longer exists")
            if (target.state == ProfileState.Stopped) return@withLock ProfileResult.Done
            if (!target.canStop) return@withLock ProfileResult.Failed("This user cannot be stopped")
            val refusal = withContext(io) { platform.stop(target) }
            if (refusal != null) return@withLock ProfileResult.Failed(refusal)
            repeat(CHECKS) {
                val seen = list().profiles.firstOrNull { it.serial == serial }
                if (seen?.state == ProfileState.Stopped) return@withLock ProfileResult.Done
                delay(CHECK_PAUSE_MILLIS)
            }
            ProfileResult.Unconfirmed
        }
    }

    private suspend fun record(userId: Int, name: String): ProfileResult {
        val serial = withContext(io) { platform.serialOf(userId) }
        if (serial < 0) return ProfileResult.Unconfirmed
        store.save(store.load() + (serial to name))
        val seen = list().profiles.any { it.serial == serial }
        return if (seen) ProfileResult.Done else ProfileResult.Unconfirmed
    }

    private fun validName(name: String) =
        name.length in 1..MAX_NAME && !name.startsWith("-") && name.none { it.isISOControl() }
}
