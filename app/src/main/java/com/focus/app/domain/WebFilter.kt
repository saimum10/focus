package com.focus.app.domain

/** Phase 7: 18+ / website blocking. Needs Device Owner. No filter is complete. */
enum class DnsPreset(val label: String, val host: String?) {
    Cloudflare("Cloudflare Family", "family.cloudflare-dns.com"),
    AdGuard("AdGuard Family", "family.adguard-dns.com"),
    CleanBrowsing("CleanBrowsing Adult", "adult-filter-dns.cleanbrowsing.org"),
    Custom("Custom", null),
}

const val MAX_WEB_LOCK_MINUTES = 30 * 24 * 60
const val MAX_BLOCKED_SITES = 1000
const val WEB_PAUSE_MINUTES = 10

data class WebConfig(
    val preset: DnsPreset = DnsPreset.Cloudflare,
    val customHost: String = "",
    val sites: Set<String> = emptySet(),
    val lockDns: Boolean = false,
    val blockBrowsers: Boolean = false,
    val lockVpn: Boolean = false,
) {
    /** Null when the custom host is not usable. */
    val host: String? get() = preset.host ?: normalizeHost(customHost)

    /** Strict: a locked filter may only get stricter. The DNS server never changes. */
    fun atLeastAsStrictAs(old: WebConfig): Boolean = host == old.host && sites.containsAll(old.sites) &&
        (lockDns || !old.lockDns) && (blockBrowsers || !old.blockBrowsers) && (lockVpn || !old.lockVpn)
}

private val HOST = Regex("^(?=.{4,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z][a-z0-9-]{1,62}$")

fun normalizeHost(text: String): String? = text.trim().lowercase().removeSuffix(".").takeIf { HOST.matches(it) }

/** "https://www.Example.com/a/" becomes "example.com/a", the form Chrome's URLBlocklist takes. */
fun normalizeSite(text: String): String? {
    val url = text.trim().substringAfter("://").substringBefore('#').trimEnd('/')
    if (url.any { it.isWhitespace() }) return null
    val host = normalizeHost(url.substringBefore('/').removePrefix("www.").removePrefix("WWW.")) ?: return null
    val path = url.substringAfter('/', "")
    return if (path.isEmpty()) host else "$host/$path"
}

/** Measured on the monotonic clock within one boot, so changing the time does not shorten it. */
data class Deadline(val wall: Long = 0, val elapsed: Long = 0, val boot: Int = -1) {
    fun remaining(now: WebClock): Long =
        (if (boot == now.boot) elapsed - now.elapsed else wall - now.wall).coerceAtLeast(0)

    companion object {
        fun after(now: WebClock, millis: Long) = Deadline(now.wall + millis, now.elapsed + millis, now.boot)
    }
}

data class WebClock(val wall: Long, val elapsed: Long, val boot: Int)

enum class DnsMode { Off, Automatic, Hostname, Unknown }

data class DnsSetting(val mode: DnsMode, val host: String? = null)

/** What fOCUS has set, or is about to set. Written before the device is changed. */
data class WebState(
    val enabled: Boolean = false,
    val config: WebConfig = WebConfig(),
    val lock: Deadline = Deadline(),
    val pause: Deadline = Deadline(),
    /** The person's DNS setting from before fOCUS; non-null while fOCUS may have changed it. */
    val previousDns: DnsSetting? = null,
    /** The host fOCUS last set, to tell its own setting from a later change. */
    val ownHost: String? = null,
    val restrictions: Set<WebRestriction> = emptySet(),
    val chrome: Boolean = false,
)

enum class WebRestriction { PrivateDns, Vpn, DateTime }

enum class DnsResult { Ok, HostNotServing, Failed }

/** Chrome's managed settings. */
enum class ChromeResult { Applied, NotInstalled, Unsupported, Failed }

enum class WebProblem { DnsHostNotServing, DnsFailed, DnsChangedOutside, Restriction, ChromeMissing, ChromeUnsupported, ChromeFailed }

data class WebStatus(
    val supported: Boolean,
    val enabled: Boolean,
    val config: WebConfig,
    val lockMillis: Long,
    val pauseMillis: Long,
    /** Read from the device: the filtering DNS server is in force right now. */
    val dnsActive: Boolean,
    val problems: Set<WebProblem>,
    /** Browsers fOCUS still holds suspended. */
    val heldBrowsers: Int,
    /** A turn-off could not put everything back yet. */
    val restorePending: Boolean,
    /** The person's DNS was Off; Android only lets an app put back Automatic. */
    val previousWasOff: Boolean = false,
)

enum class WebResult { Done, Unsupported, InvalidHost, Locked, NeedsPin, SessionRunning, PinRejected, PinNotSetUp, StorageError }

interface WebPlatform {
    /** Device Owner on Android 10+. */
    fun supported(): Boolean
    fun now(): WebClock
    fun load(): WebState
    fun save(state: WebState): Boolean
    fun dns(): DnsSetting
    /** Blocks while the system checks the server: never on the main thread. */
    fun setDnsHost(host: String): DnsResult
    fun setDnsAutomatic(): DnsResult
    /** True when the system confirms the requested state. */
    fun setRestriction(restriction: WebRestriction, on: Boolean): Boolean
    /** Null removes what fOCUS set. */
    fun applyChrome(sites: Set<String>?): ChromeResult
    fun browsers(): Set<String>
    fun ownedBrowsers(): Set<String>
    fun saveOwnedBrowsers(packages: Set<String>): Boolean
    fun setSuspended(packages: Set<String>, suspended: Boolean)
    /** Null when not installed. */
    fun isSuspended(packageName: String): Boolean?
    fun wakeAfter(millis: Long)
}

interface WebFilter {
    /** Brings the device up to date with the stored choice and reports what is really there. */
    suspend fun reconcile(): WebStatus
    /** Turns the filter on or changes it. [lockMinutes] above 0 starts or extends Strict. */
    suspend fun apply(config: WebConfig, lockMinutes: Int): WebResult
    suspend fun disable(): WebResult
    /** Puts the person's DNS back for a few minutes (Wi-Fi sign-in pages). Needs the PIN while locked. */
    suspend fun pause(pin: String?): WebResult
    /** Early exit from Strict through the trusted person. */
    suspend fun endLock(pin: String): WebResult
}

interface WebFilterHolder {
    val webFilter: WebFilter
}
