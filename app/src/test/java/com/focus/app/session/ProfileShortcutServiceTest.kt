package com.focus.app.session

import com.focus.app.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileShortcutServiceTest {
    private class FakeShortcuts : ShortcutPlatform {
        override var supported = true
        val serials = mutableMapOf(0 to 0L, 10 to 12L, 999 to 14L)
        val pinned = mutableSetOf<String>()
        val disabled = mutableListOf<String>()
        var accept = true
        var updates = 0

        override fun serialOf(userId: Int) = serials[userId] ?: -1L
        override fun pinnedIds(): Set<String> = pinned
        override fun request(target: ShortcutTarget, label: String, longLabel: String, icon: ByteArray?): Boolean {
            if (accept) pinned += target.id
            return accept
        }
        override fun update(target: ShortcutTarget, label: String, longLabel: String, icon: ByteArray?) {
            updates++
        }
        override fun disable(ids: List<String>) {
            disabled += ids
        }
    }

    private val platform = FakeShortcuts()
    private val service = ProfileShortcutService(platform, Dispatchers.Unconfined)

    private suspend fun pinApp(userId: Int, activity: String? = "a.Main") =
        service.pin(ShortcutKind.App, userId, null, "label", "long", "a.pkg", activity)

    @Test
    fun theSamePackageInTwoUsersGetsTwoShortcuts() = runBlocking {
        assertEquals(PinResult.Requested, pinApp(0))
        assertEquals(PinResult.Requested, pinApp(999))
        assertEquals(2, platform.pinned.size)
    }

    @Test
    fun eachKindOfAProfileHasItsOwnId() {
        val ids = ShortcutKind.entries.map { ShortcutTarget(it, 10, 12, "a.pkg").id }
        assertEquals(ids.size, ids.toSet().size)
        ids.forEach { assertEquals(12L, ShortcutTarget.serialOf(it)) }
        assertNull(ShortcutTarget.serialOf("kill_all"))
    }

    @Test
    fun aPinnedShortcutIsUpdatedNotPinnedAgain() = runBlocking {
        pinApp(10)
        assertEquals(PinResult.AlreadyPinned, pinApp(10))
        assertEquals(1, platform.updates)
    }

    @Test
    fun refusalsAreNotReportedAsSuccess() = runBlocking {
        platform.accept = false
        assertEquals(PinResult.Failed, pinApp(10))
        platform.supported = false
        assertEquals(PinResult.Unsupported, pinApp(10))
    }

    @Test
    fun aReusedUserIdIsNotTheSameProfile() = runBlocking {
        val old = ShortcutTarget(ShortcutKind.Switch, 10, 12)
        assertTrue(service.isCurrent(old))
        platform.serials[10] = 20L
        assertFalse(service.isCurrent(old))
        assertEquals(PinResult.UnknownProfile, service.pin(ShortcutKind.Switch, 10, 12L, "l", "long"))
        assertEquals(PinResult.UnknownProfile, service.pin(ShortcutKind.Switch, 11, null, "l", "long"))
    }

    @Test
    fun onlyTheShortcutsOfTheDeletedProfileAreDisabled() = runBlocking {
        pinApp(10)
        pinApp(999)
        service.pin(ShortcutKind.Dashboard, 10, 12L, "l", "long")
        platform.pinned += "kill_all"
        service.disableFor(12)
        assertEquals(2, platform.disabled.size)
        assertTrue(platform.disabled.all { ShortcutTarget.serialOf(it) == 12L })
    }

    @Test
    fun brokenExtrasAreRefused() {
        assertNull(shortcutTarget(null, 10, 12, null, null))
        assertNull(shortcutTarget("Switch", -1, 12, null, null))
        assertNull(shortcutTarget("Switch", 10, -1, null, null))
        assertNull(shortcutTarget("App", 10, 12, null, null))
    }
}
