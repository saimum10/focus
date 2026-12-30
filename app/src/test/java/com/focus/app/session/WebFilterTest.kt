package com.focus.app.session

import com.focus.app.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeWeb : WebPlatform {
    var clock = WebClock(wall = 1_000, elapsed = 1_000, boot = 1)
    var state = WebState()
    var setting = DnsSetting(DnsMode.Automatic)
    var result = DnsResult.Ok
    val restrictions = HashSet<WebRestriction>()
    var sites: Set<String>? = null
    var owned = emptySet<String>()
    val suspended = HashSet<String>()

    override fun supported() = true
    override fun now() = clock
    override fun load() = state
    override fun save(state: WebState) = true.also { this.state = state }
    override fun dns() = setting
    override fun setDnsHost(host: String) = result.also { if (it == DnsResult.Ok) setting = DnsSetting(DnsMode.Hostname, host) }
    override fun setDnsAutomatic() = DnsResult.Ok.also { setting = DnsSetting(DnsMode.Automatic) }
    override fun setRestriction(restriction: WebRestriction, on: Boolean) = true.also {
        if (on) restrictions.add(restriction) else restrictions.remove(restriction)
    }
    override fun applyChrome(sites: Set<String>?) = ChromeResult.Applied.also { this.sites = sites }
    override fun browsers() = setOf("browser.a", "browser.b")
    override fun ownedBrowsers() = owned
    override fun saveOwnedBrowsers(packages: Set<String>) = true.also { owned = packages }
    override fun setSuspended(packages: Set<String>, suspended: Boolean) {
        if (suspended) this.suspended.addAll(packages) else this.suspended.removeAll(packages)
    }
    override fun isSuspended(packageName: String) = packageName in suspended
    override fun wakeAfter(millis: Long) = Unit

    fun advance(millis: Long) {
        clock = clock.copy(wall = clock.wall + millis, elapsed = clock.elapsed + millis)
    }
}

class WebFilterTest {
    private val web = FakeWeb()
    private var session: Set<String> = emptySet()
    private val apps = object : InstalledAppsSource {
        override suspend fun loadApps() = emptyList<DiscoveredApp>()
        override suspend fun essentialPackages() = emptySet<String>()
        override fun changes(): Flow<Unit> = emptyFlow()
    }
    private val guard = object : DeviceGuard {
        override suspend fun <T> withOwnedSuspensions(block: suspend (Set<String>?) -> T): T = block(session)
    }
    private val engine = WebFilterEngine(
        apps, web, guard, { if (it == "135790") RecoveryResult.Done else RecoveryResult.WrongPin(2) }, Dispatchers.Unconfined,
    )
    private val cloudflare = DnsSetting(DnsMode.Hostname, "family.cloudflare-dns.com")

    @Test fun offRestoresTheEarlierServer() = runBlocking {
        web.setting = DnsSetting(DnsMode.Hostname, "dns.mine.example")
        engine.apply(WebConfig(sites = setOf("bad.example")), 0)
        assertEquals(cloudflare, web.setting)
        assertEquals(setOf("bad.example"), web.sites)
        assertEquals(WebResult.Done, engine.disable())
        assertEquals(DnsSetting(DnsMode.Hostname, "dns.mine.example"), web.setting)
        assertNull(web.sites)
        assertNull(web.state.previousDns)
    }

    @Test fun strictRefusesWeakerChangesAndTurningOff() = runBlocking {
        val config = WebConfig(sites = setOf("bad.example"))
        engine.apply(config, 60)
        assertEquals(WebResult.Locked, engine.disable())
        assertEquals(WebResult.Locked, engine.apply(config.copy(sites = emptySet()), 0))
        assertEquals(WebResult.Locked, engine.apply(config.copy(preset = DnsPreset.AdGuard), 0))
        assertEquals(WebResult.Done, engine.apply(config.copy(sites = config.sites + "worse.example"), 0))
        assertEquals(setOf(WebRestriction.PrivateDns, WebRestriction.DateTime), web.restrictions)
        web.advance(60 * 60_000L)
        assertEquals(WebResult.Done, engine.disable())
        assertTrue(web.restrictions.isEmpty())
    }

    @Test fun changingTheWallClockDoesNotEndStrict() = runBlocking {
        engine.apply(WebConfig(), 60)
        web.clock = web.clock.copy(wall = web.clock.wall + 10 * 24 * 3_600_000L)
        assertEquals(WebResult.Locked, engine.disable())
    }

    @Test fun pauseNeedsThePinWhileLockedAndComesBack() = runBlocking {
        engine.apply(WebConfig(), 60)
        assertEquals(WebResult.NeedsPin, engine.pause(null))
        assertEquals(WebResult.PinRejected, engine.pause("000000"))
        assertEquals(cloudflare, web.setting)
        assertEquals(WebResult.Done, engine.pause("135790"))
        assertEquals(DnsSetting(DnsMode.Automatic), web.setting)
        assertTrue(WebRestriction.PrivateDns !in web.restrictions)
        web.advance(WEB_PAUSE_MINUTES * 60_000L)
        engine.reconcile()
        assertEquals(cloudflare, web.setting)
        assertEquals(DnsSetting(DnsMode.Automatic), web.state.previousDns)
    }

    @Test fun unlockedOutsideChangeIsReportedAndKept() = runBlocking {
        engine.apply(WebConfig(), 0)
        web.setting = DnsSetting(DnsMode.Off)
        assertTrue(WebProblem.DnsChangedOutside in engine.reconcile().problems)
        assertEquals(DnsSetting(DnsMode.Off), web.setting)
        engine.disable()
        assertEquals(DnsSetting(DnsMode.Off), web.setting)
    }

    @Test fun serverFailureIsNotReportedAsActive() = runBlocking {
        web.result = DnsResult.HostNotServing
        engine.apply(WebConfig(), 0)
        val status = engine.reconcile()
        assertTrue(!status.dnsActive && WebProblem.DnsHostNotServing in status.problems)
    }

    @Test fun browsersAreNeverAdoptedAndWaitForTheSession() = runBlocking {
        web.suspended.add("browser.b")
        engine.apply(WebConfig(blockBrowsers = true), 0)
        assertEquals(setOf("browser.a"), web.owned)
        session = setOf("some.app")
        engine.disable()
        assertEquals(setOf("browser.a"), web.owned)
        session = emptySet()
        engine.reconcile()
        assertTrue(web.owned.isEmpty())
        assertEquals(setOf("browser.b"), web.suspended.toSet())
    }

    @Test fun addressesAreNormalised() {
        assertEquals("example.com/a", normalizeSite(" https://www.Example.com/a/ "))
        assertNull(normalizeSite("not a site"))
        assertNull(normalizeHost("https://dns.example"))
    }
}
