package com.focus.app.session

import com.focus.app.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val SECOND = 10
private const val WORK = 11
private const val CLONE = 999

private fun info(id: Int, type: ProfileType) =
    ProfileInfo(id, id + 100L, null, type, ProfileState.Unlocked, isCurrent = id == 0)

private class FakeProfiles : Profiles {
    var all = listOf(
        info(0, ProfileType.Owner),
        info(SECOND, ProfileType.FullUser),
        info(WORK, ProfileType.Managed),
        info(CLONE, ProfileType.Clone),
    )

    override fun capabilities() = error("not used")
    override suspend fun list() = ProfileListing(all, complete = true)
    override suspend fun create(type: NewProfileType, name: String) = error("not used")
    override suspend fun delete(serial: Long) = error("not used")
    override fun changes() = emptyFlow<Unit>()
}

private class FakeSwitch : SwitchPlatform {
    override var ownUserId = 0
    var capability = CapabilityStatus.AVAILABLE
    var refusal: String? = null
    var onScreen: Boolean? = true
    var paused = false
    var allowTurnOn = false
    var state = ProfileState.Unlocked
    var shell = true
    val switched = mutableListOf<Int>()
    val started = mutableListOf<Int>()

    override fun userSwitchCapability(userId: Int) = capability
    override fun switchTo(userId: Int): String? {
        if (refusal == null) switched += userId
        return refusal
    }
    override fun isOnScreen(userId: Int) = onScreen
    override fun isProfileOfOwnUser(userId: Int) = userId == WORK || userId == CLONE
    override fun isPaused(userId: Int) = paused
    override fun turnOn(userId: Int): Boolean {
        if (!allowTurnOn) throw SecurityException()
        paused = false
        return true
    }
    override fun state(userId: Int) = state
    override fun canStartProfile() = shell
    override fun startProfile(userId: Int): String? {
        started += userId
        state = ProfileState.Unlocked
        return null
    }
    override fun canReturnToMain() = ownUserId != 0
}

class ProfileSwitcherTest {
    private val profiles = FakeProfiles()
    private val platform = FakeSwitch()
    private var idle = true
    private var limit = false
    private val switcher = ProfileSwitcher(profiles, platform, { idle }, { limit }, Dispatchers.Unconfined)

    private fun switch(id: Int, serial: Long = id + 100L) = runBlocking { switcher.switch(id, serial) }

    @Test
    fun aFullUserIsSwitchedTo() {
        assertEquals(SwitchResult.Switched, switch(SECOND))
        assertEquals(listOf(SECOND), platform.switched)
    }

    @Test
    fun anUnseenSwitchIsNotCalledSuccess() {
        platform.onScreen = null
        assertEquals(SwitchResult.Requested, switch(SECOND))
        platform.onScreen = false
        assertEquals(SwitchResult.Requested, switch(SECOND))
    }

    @Test
    fun refusalsAreReported() {
        platform.capability = CapabilityStatus.REQUIRES_DEVICE_OWNER
        assertEquals(SwitchResult.Unavailable(CapabilityStatus.REQUIRES_DEVICE_OWNER), switch(SECOND))
        platform.capability = CapabilityStatus.AVAILABLE
        platform.refusal = "no"
        assertEquals(SwitchResult.Failed("no"), switch(SECOND))
        assertTrue(platform.switched.isEmpty())
    }

    @Test
    fun theTargetMustStillBeTheSameProfile() {
        assertEquals(SwitchResult.NotFound, switch(SECOND, serial = 5))
        profiles.all = listOf(info(SECOND, ProfileType.Unknown))
        assertEquals(SwitchResult.NotSupported, switch(SECOND))
        assertEquals(SwitchResult.AlreadyCurrent, switch(0))
        assertTrue(platform.switched.isEmpty())
    }

    @Test
    fun sessionAndLimitBlockLeavingTheMainUser() {
        limit = true
        assertEquals(SwitchResult.LimitReached, switch(CLONE))
        idle = false
        assertEquals(SwitchResult.SessionRunning, switch(SECOND))
        assertTrue(platform.switched.isEmpty() && platform.started.isEmpty())
    }

    @Test
    fun theWayBackIsNeverHeld() {
        platform.ownUserId = SECOND
        idle = false
        limit = true
        assertEquals(SwitchResult.Switched, runBlocking { switcher.returnToMain() })
        assertEquals(listOf(0), platform.switched)
    }

    @Test
    fun aCloneIsStartedNotSwitchedTo() {
        assertEquals(SwitchResult.ProfileReady, switch(CLONE))
        assertTrue(platform.started.isEmpty())
        platform.state = ProfileState.Stopped
        assertEquals(SwitchResult.ProfileReady, switch(CLONE))
        assertEquals(listOf(CLONE), platform.started)
        assertTrue(platform.switched.isEmpty())
    }

    @Test
    fun aStoppedProfileNeedsShizuku() {
        platform.state = ProfileState.Stopped
        platform.shell = false
        assertEquals(SwitchResult.Unavailable(CapabilityStatus.REQUIRES_PRIVILEGED_PERMISSION), switch(CLONE))
    }

    @Test
    fun aPausedWorkProfile() {
        platform.paused = true
        assertEquals(SwitchResult.NeedsSystemToggle, switch(WORK))
        platform.allowTurnOn = true
        assertEquals(SwitchResult.ProfileReady, switch(WORK))
    }

    @Test
    fun aLockedProfileIsSaidSo() {
        platform.state = ProfileState.Locked
        assertEquals(SwitchResult.Locked, switch(WORK))
    }
}
