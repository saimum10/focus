package com.focus.app.session

import com.focus.app.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val CLONE = 999

private class FakeLaunch : LaunchPlatform {
    override val ownUserId = 0
    var profiles = setOf(CLONE)
    var paused = false
    var state = ProfileState.Unlocked
    var installed = true
    var enabled = true
    var activities = listOf("a.Main", "a.Second")
    var found = true
    var error: RuntimeException? = null
    val started = mutableListOf<Triple<Int, String, String>>()

    override fun isProfileOfOwnUser(userId: Int) = userId in profiles
    override fun isPaused(userId: Int) = paused
    override fun state(userId: Int) = state
    override fun isInstalled(userId: Int, packageName: String) = installed
    override fun isEnabled(userId: Int, packageName: String) = enabled
    override fun activities(userId: Int, packageName: String) = activities
    override fun start(userId: Int, packageName: String, activity: String): Boolean {
        error?.let { throw it }
        if (found) started += Triple(userId, packageName, activity)
        return found
    }
}

class ProfileAppLauncherTest {
    private val platform = FakeLaunch()
    private var idle = true
    private var limit = false
    private val launcher = ProfileAppLauncher(platform, { idle }, { limit }, Dispatchers.Unconfined)

    private fun launch(userId: Int = CLONE, activity: String? = null) =
        runBlocking { launcher.launch(userId, "org.chat", activity) }

    @Test
    fun opensInTheAskedUser() {
        assertEquals(LaunchResult.Started, launch())
        assertEquals(LaunchResult.Started, launch(0, "a.Second"))
        assertEquals(listOf(Triple(CLONE, "org.chat", "a.Main"), Triple(0, "org.chat", "a.Second")), platform.started)
    }

    @Test
    fun aMissingActivityIsNotSwapped() {
        assertEquals(LaunchResult.NoActivity, launch(activity = "a.Gone"))
        platform.activities = emptyList()
        assertEquals(LaunchResult.NoActivity, launch())
        platform.activities = listOf("a.Main")
        platform.found = false
        assertEquals(LaunchResult.NoActivity, launch())
        assertTrue(platform.started.isEmpty())
    }

    @Test
    fun refusesWithTheReason() {
        fun expect(result: LaunchResult, change: () -> Unit) {
            change()
            assertEquals(result, launch())
        }
        // Each step is checked before the ones set earlier.
        expect(LaunchResult.Disabled) { platform.enabled = false }
        expect(LaunchResult.NotInstalled) { platform.installed = false }
        expect(LaunchResult.ProfileLocked) { platform.state = ProfileState.Locked }
        expect(LaunchResult.ProfileStopped) { platform.state = ProfileState.Stopped }
        expect(LaunchResult.ProfilePaused) { platform.paused = true }
        expect(LaunchResult.LimitReached) { limit = true }
        expect(LaunchResult.SeparateUser) { platform.profiles = emptySet() }
        expect(LaunchResult.SessionRunning) { idle = false }
        assertTrue(platform.started.isEmpty())
    }

    @Test
    fun sessionAndLimitLeaveThisUserToTheSystem() {
        idle = false
        limit = true
        assertEquals(LaunchResult.Started, launch(0))
    }

    @Test
    fun aRefusalByTheSystemIsNotSuccess() {
        platform.error = SecurityException()
        assertEquals(LaunchResult.NotAllowed, launch())
        platform.error = IllegalStateException()
        assertEquals(LaunchResult.Failed, launch())
    }

    @Test
    fun anUnreadableStateIsLeftToTheSystem() {
        platform.state = ProfileState.Unknown
        assertEquals(LaunchResult.Started, launch())
    }
}
