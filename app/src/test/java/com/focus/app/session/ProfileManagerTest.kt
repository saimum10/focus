package com.focus.app.session

import com.focus.app.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileManagerTest {
    private class Platform : ProfilePlatform {
        val profiles = mutableListOf(info(0, ProfileType.Owner, current = true), info(999, ProfileType.Clone))
        val removed = mutableListOf<Int>()
        var keepOnRemove = false

        fun info(id: Int, type: ProfileType, current: Boolean = false) =
            ProfileInfo(id, id + 100L, null, type, ProfileState.Unlocked, current)

        override fun capabilities() = CapabilityStatus.AVAILABLE.let {
            ProfileCapabilities(it, it, it, CapabilityStatus.REQUIRES_OEM_API, it)
        }

        override fun list() = ProfileListing(profiles.toList(), complete = true)

        override fun create(type: NewProfileType, name: String): CreateOutcome {
            profiles += info(10, ProfileType.FullUser)
            return CreateOutcome.Created(10)
        }

        override fun remove(profile: ProfileInfo): String? {
            removed += profile.userId
            if (!keepOnRemove) profiles.removeAll { it.userId == profile.userId }
            return null
        }

        override fun serialOf(userId: Int) = userId + 100L
        override fun changes() = emptyFlow<Unit>()
    }

    private class Store : CreatedProfilesStore {
        var saved = emptyMap<Long, String>()
        override suspend fun load() = saved
        override suspend fun save(profiles: Map<Long, String>) {
            saved = profiles
        }
    }

    private val platform = Platform()
    private val store = Store()
    private var idle = true
    private val manager = ProfileManager(platform, store, { idle }, Dispatchers.Unconfined)

    @Test fun createdProfileIsRecordedAndCanBeDeleted() = runBlocking {
        assertEquals(ProfileResult.Done, manager.create(NewProfileType.FullUser, " Work "))
        val made = manager.list().profiles.first { it.userId == 10 }
        assertEquals("Work", made.name)
        assertTrue(made.canDelete)
        assertEquals(ProfileResult.Done, manager.delete(made.serial))
        assertTrue(store.saved.isEmpty())
    }

    @Test fun othersAreNeverDeleted() = runBlocking {
        store.saved = mapOf(1099L to "clone", 100L to "owner")
        assertEquals(ProfileResult.NotAllowed, manager.delete(1099))
        assertEquals(ProfileResult.NotAllowed, manager.delete(100))
        assertTrue(platform.removed.isEmpty())
    }

    @Test fun aProfileMadeElsewhereCanBeDeleted() = runBlocking {
        platform.profiles += platform.info(11, ProfileType.FullUser)
        assertEquals(ProfileResult.Done, manager.delete(111))
    }

    @Test fun aRunningSessionBlocksChanges() = runBlocking {
        idle = false
        assertEquals(ProfileResult.SessionRunning, manager.create(NewProfileType.FullUser, "a"))
        assertEquals(ProfileResult.SessionRunning, manager.delete(110))
    }

    @Test fun removalThatCannotBeSeenIsNotSuccess() = runBlocking {
        manager.create(NewProfileType.FullUser, "a")
        platform.keepOnRemove = true
        assertEquals(ProfileResult.Unconfirmed, manager.delete(110))
        assertEquals(setOf(110L), store.saved.keys)
    }

    @Test fun cloneCreationStaysUnavailable() = runBlocking {
        assertEquals(
            ProfileResult.Unavailable(CapabilityStatus.REQUIRES_OEM_API),
            manager.create(NewProfileType.Clone, "c"),
        )
    }
}
