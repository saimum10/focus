package com.focus.app.session

import com.focus.app.domain.DeviceGuard
import com.focus.app.domain.DiscoveredApp
import com.focus.app.domain.InstalledAppsSource
import com.focus.app.domain.KillAppState
import com.focus.app.domain.KillBlocker
import com.focus.app.domain.KillDevice
import com.focus.app.domain.KillJournal
import com.focus.app.domain.KillMethod
import com.focus.app.domain.KillReport
import com.focus.app.domain.KillSettings
import com.focus.app.domain.KillSettingsRepository
import com.focus.app.domain.KillState
import com.focus.app.domain.OwnerKillVerdict
import com.focus.app.domain.OwnerTestResult
import com.focus.app.domain.ProtectionReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

private class FakeKillDevice : KillDevice {
    var owner = false
    var shizuku = true
    var suspendEndsProcess = true
    var releaseWorks = true
    var call = false
    val apps = linkedMapOf<String, KillAppState>()
    val pids = HashMap<String, Set<Int>>()
    val stopped = mutableListOf<String>()
    val suspendCalls = mutableListOf<Set<String>>()

    override val build = "build-1"
    override fun isOwner() = owner
    override fun shizukuReady() = shizuku
    override fun state(packageName: String) = apps[packageName]
    override fun forceStop(packages: Set<String>) {
        stopped += packages
        packages.forEach { apps[it] = apps.getValue(it).copy(stopped = true) }
    }
    override fun setSuspended(packages: Set<String>, suspended: Boolean): Set<String> {
        if (suspended) suspendCalls += packages
        if (!suspended && !releaseWorks) return packages
        packages.forEach {
            apps[it] = apps.getValue(it).copy(suspended = suspended)
            if (suspended && suspendEndsProcess) pids.remove(it)
        }
        return emptySet()
    }
    override fun processIds(packages: Set<String>) = packages.associateWith { pids[it].orEmpty() }
    override fun inCall() = call
    override fun wallpaperPackage(): String? = "a.wallpaper"
}

private class FakeKillStore : KillSettingsRepository, KillJournal {
    override val settings = MutableStateFlow(KillSettings())
    var verdict = OwnerKillVerdict.Untested
    var pending = emptySet<String>()
    var journalBroken = false
    override suspend fun update(change: (KillSettings) -> KillSettings) {
        settings.value = change(settings.value)
    }
    override suspend fun ownerVerdict(build: String) = verdict
    override suspend fun saveOwnerVerdict(build: String, verdict: OwnerKillVerdict) {
        this.verdict = verdict
    }
    override suspend fun load(): Set<String> = if (journalBroken) throw IOException() else pending
    override suspend fun save(packages: Set<String>) {
        if (journalBroken) throw IOException()
        pending = packages
    }
}

class KillEngineTest {
    private val device = FakeKillDevice()
    private val store = FakeKillStore()
    private var owned: Set<String>? = emptySet()
    private val listed = mutableListOf<DiscoveredApp>()

    private val engine = KillEngine(
        apps = object : InstalledAppsSource {
            override suspend fun loadApps() = listed
            override fun changes(): Flow<Unit> = emptyFlow()
        },
        device = device,
        settings = store,
        journal = store,
        guard = object : DeviceGuard {
            override suspend fun <T> withOwnedSuspensions(block: suspend (Set<String>?) -> T) = block(owned)
        },
        // Unconfined: a run finishes before killAll() returns.
        scope = CoroutineScope(Dispatchers.Unconfined),
        io = Dispatchers.Unconfined,
        settleMillis = 0L,
    )

    private fun add(
        name: String,
        protection: ProtectionReason? = null,
        system: Boolean = false,
        stopped: Boolean = false,
        suspended: Boolean = false,
    ) {
        listed += DiscoveredApp(name, name, protection)
        device.apps[name] = KillAppState(system, stopped, suspended)
    }

    private fun report() = (engine.state.value as KillState.Done).report

    @Test
    fun protectedWhitelistedSuspendedAndWallpaperAreNeverTouched() {
        add("a.user")
        add("a.dialer", ProtectionReason.Phone)
        add("a.allowed", ProtectionReason.AlwaysAllowed)
        add("a.self", ProtectionReason.ThisApp)
        add("a.wallpaper")
        add("a.suspended", suspended = true)
        add("a.system", system = true)
        add("a.stopped", stopped = true)
        engine.killAll()
        assertEquals(listOf("a.user"), device.stopped)
        assertEquals(KillReport(KillMethod.Shizuku, done = 1, alreadyStopped = 1, skipped = 4, failed = 0), report())
    }

    @Test
    fun systemAppsOnlyWhenIncluded() {
        add("a.system", system = true)
        store.settings.value = KillSettings(includeSystem = true)
        engine.killAll()
        assertEquals(listOf("a.system"), device.stopped)
    }

    @Test
    fun ownerMethodNeedsATestFirst() {
        add("a.user")
        device.owner = true
        device.shizuku = false
        engine.killAll()
        assertEquals(KillState.Blocked(KillBlocker.OwnerUntested), engine.state.value)
        assertTrue(device.suspendCalls.isEmpty())
    }

    @Test
    fun testedOwnerMethodSuspendsThenReleasesAndClearsTheRecord() {
        add("a.user")
        add("a.owned")
        device.owner = true
        device.shizuku = false
        owned = setOf("a.owned")
        store.verdict = OwnerKillVerdict.Kills
        engine.killAll()
        assertEquals(listOf(setOf("a.user")), device.suspendCalls)
        assertFalse(device.apps.getValue("a.user").suspended)
        assertEquals(emptySet<String>(), store.pending)
        assertEquals(1, report().done)
    }

    @Test
    fun nothingIsSuspendedWhenTheRecordCannotBeWritten() {
        add("a.user")
        device.owner = true
        device.shizuku = false
        store.verdict = OwnerKillVerdict.Kills
        store.journalBroken = true
        engine.killAll()
        assertEquals(KillState.Failed, engine.state.value)
        assertTrue(device.suspendCalls.isEmpty())
    }

    @Test
    fun aFailedReleaseIsRecordedAndRecoveredLater() = runBlocking {
        add("a.user")
        device.owner = true
        device.shizuku = false
        store.verdict = OwnerKillVerdict.Kills
        device.releaseWorks = false
        engine.killAll()
        assertEquals(1, report().failed)
        assertEquals(setOf("a.user"), store.pending)
        device.releaseWorks = true
        assertTrue(engine.recover())
        assertFalse(device.apps.getValue("a.user").suspended)
        assertEquals(emptySet<String>(), store.pending)
    }

    @Test
    fun recoverLeavesWhatTheSessionOwns() = runBlocking {
        add("a.user", suspended = true)
        device.owner = true
        store.pending = setOf("a.user")
        owned = setOf("a.user")
        assertTrue(engine.recover())
        assertTrue(device.apps.getValue("a.user").suspended)
    }

    @Test
    fun ownerTestSavesWhatItSaw() {
        add("a.user")
        device.owner = true
        device.pids["a.user"] = setOf(10)
        engine.testOwnerMethod()
        assertEquals(KillState.Tested(OwnerTestResult.Kills), engine.state.value)
        assertEquals(OwnerKillVerdict.Kills, store.verdict)

        device.suspendEndsProcess = false
        device.pids["a.user"] = setOf(11)
        engine.testOwnerMethod()
        assertEquals(KillState.Tested(OwnerTestResult.DoesNotKill), engine.state.value)
        assertEquals(OwnerKillVerdict.DoesNotKill, store.verdict)
    }

    @Test
    fun ownerTestWithoutARunningAppDecidesNothing() {
        add("a.user")
        device.owner = true
        engine.testOwnerMethod()
        assertEquals(KillState.Tested(OwnerTestResult.NothingRunning), engine.state.value)
        assertEquals(OwnerKillVerdict.Untested, store.verdict)
    }

    @Test
    fun screenOffDoesNothingDuringACall() {
        add("a.user")
        device.call = true
        engine.killOnScreenOff()
        assertEquals(KillState.Idle, engine.state.value)
        assertTrue(device.stopped.isEmpty())
    }

    @Test
    fun killNowReportsSuccessAfterTheRunFinished() = runBlocking {
        add("a.user")
        assertTrue(engine.killNow())
        assertEquals(listOf("a.user"), device.stopped)
        assertEquals(1, report().done)
    }

    @Test
    fun killNowFailsWithoutShizuku() = runBlocking {
        add("a.user")
        device.shizuku = false
        assertFalse(engine.killNow())
        assertTrue(device.stopped.isEmpty())
    }

    @Test
    fun killNowDoesNothingDuringACall() = runBlocking {
        add("a.user")
        device.call = true
        assertFalse(engine.killNow())
        assertTrue(device.stopped.isEmpty())
    }
}
