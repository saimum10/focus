package com.focus.app.device

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.RestrictionEntry
import android.content.RestrictionsManager
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import com.focus.app.domain.*
import org.json.JSONArray

private const val CHROME = "com.android.chrome"
private const val BLOCKLIST = "URLBlocklist"
private const val INCOGNITO = "IncognitoModeAvailability"
private const val DOH = "DnsOverHttpsMode"
private const val WAKE_REQUEST = 71 // AlarmWakeScheduler uses 0

/** The DPM side of website blocking. All calls block: never use it on the main thread for DNS. */
class AndroidWebPlatform(context: Context, private val control: AndroidDeviceControl) : WebPlatform {
    private val app = context.applicationContext
    private val dpm = app.getSystemService(DevicePolicyManager::class.java)
    private val admin = ComponentName(app, FocusDeviceAdminReceiver::class.java)
    private val prefs = app.getSharedPreferences("webfilter", Context.MODE_PRIVATE)

    override fun supported() = Build.VERSION.SDK_INT >= 29 && control.isOwner()

    override fun now() = WebClock(
        System.currentTimeMillis(),
        SystemClock.elapsedRealtime(),
        Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, 0),
    )

    private fun names(key: String) = prefs.getStringSet(key, null).orEmpty().toSet()

    private fun deadline(key: String) =
        Deadline(prefs.getLong("$key.wall", 0), prefs.getLong("$key.elapsed", 0), prefs.getInt("$key.boot", -1))

    override fun load(): WebState {
        val preset = DnsPreset.entries.firstOrNull { it.name == prefs.getString("preset", null) }
        val mode = DnsMode.entries.firstOrNull { it.name == prefs.getString("previousMode", null) }
        return WebState(
            enabled = prefs.getBoolean("enabled", false),
            config = WebConfig(
                preset = preset ?: DnsPreset.Cloudflare,
                customHost = prefs.getString("customHost", "").orEmpty(),
                sites = names("sites"),
                lockDns = prefs.getBoolean("lockDns", false),
                blockBrowsers = prefs.getBoolean("blockBrowsers", false),
                lockVpn = prefs.getBoolean("lockVpn", false),
            ),
            lock = deadline("lock"),
            pause = deadline("pause"),
            previousDns = mode?.let { DnsSetting(it, prefs.getString("previousHost", null)) },
            ownHost = prefs.getString("ownHost", null),
            restrictions = names("restrictions")
                .mapNotNullTo(HashSet()) { n -> WebRestriction.entries.firstOrNull { it.name == n } },
            chrome = prefs.getBoolean("chrome", false),
        )
    }

    override fun save(state: WebState): Boolean {
        val edit = prefs.edit()
        fun put(key: String, value: Deadline) {
            edit.putLong("$key.wall", value.wall).putLong("$key.elapsed", value.elapsed).putInt("$key.boot", value.boot)
        }
        put("lock", state.lock)
        put("pause", state.pause)
        return edit.putBoolean("enabled", state.enabled)
            .putString("preset", state.config.preset.name)
            .putString("customHost", state.config.customHost)
            .putStringSet("sites", state.config.sites)
            .putBoolean("lockDns", state.config.lockDns)
            .putBoolean("blockBrowsers", state.config.blockBrowsers)
            .putBoolean("lockVpn", state.config.lockVpn)
            .putString("previousMode", state.previousDns?.mode?.name)
            .putString("previousHost", state.previousDns?.host)
            .putString("ownHost", state.ownHost)
            .putStringSet("restrictions", state.restrictions.map { it.name }.toSet())
            .putBoolean("chrome", state.chrome)
            .commit()
    }

    // ---- Private DNS --------------------------------------------------------------------

    override fun dns(): DnsSetting {
        val manager = dpm
        if (manager == null || Build.VERSION.SDK_INT < 29) return DnsSetting(DnsMode.Unknown)
        return runCatching {
            when (manager.getGlobalPrivateDnsMode(admin)) {
                DevicePolicyManager.PRIVATE_DNS_MODE_OFF -> DnsSetting(DnsMode.Off)
                DevicePolicyManager.PRIVATE_DNS_MODE_OPPORTUNISTIC -> DnsSetting(DnsMode.Automatic)
                DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME ->
                    DnsSetting(DnsMode.Hostname, manager.getGlobalPrivateDnsHost(admin))
                else -> DnsSetting(DnsMode.Unknown)
            }
        }.getOrDefault(DnsSetting(DnsMode.Unknown))
    }

    override fun setDnsHost(host: String): DnsResult {
        val manager = dpm
        if (manager == null || Build.VERSION.SDK_INT < 29) return DnsResult.Failed
        return runCatching {
            when (manager.setGlobalPrivateDnsModeSpecifiedHost(admin, host)) {
                DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR -> DnsResult.Ok
                DevicePolicyManager.PRIVATE_DNS_SET_ERROR_HOST_NOT_SERVING -> DnsResult.HostNotServing
                else -> DnsResult.Failed
            }
        }.getOrDefault(DnsResult.Failed)
    }

    override fun setDnsAutomatic(): DnsResult {
        val manager = dpm
        if (manager == null || Build.VERSION.SDK_INT < 29) return DnsResult.Failed
        return runCatching {
            if (manager.setGlobalPrivateDnsModeOpportunistic(admin) == DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR) {
                DnsResult.Ok
            } else {
                DnsResult.Failed
            }
        }.getOrDefault(DnsResult.Failed)
    }

    // ---- User restrictions ----------------------------------------------------------------

    override fun setRestriction(restriction: WebRestriction, on: Boolean): Boolean {
        val manager = dpm ?: return false
        if (Build.VERSION.SDK_INT < 29) return false
        val key = when (restriction) {
            WebRestriction.PrivateDns -> UserManager.DISALLOW_CONFIG_PRIVATE_DNS
            WebRestriction.Vpn -> UserManager.DISALLOW_CONFIG_VPN
            WebRestriction.DateTime -> UserManager.DISALLOW_CONFIG_DATE_TIME
        }
        return runCatching {
            if (on) manager.addUserRestriction(admin, key) else manager.clearUserRestriction(admin, key)
            manager.getUserRestrictions(admin).getBoolean(key) == on
        }.getOrDefault(false)
    }

    // ---- Chrome managed configuration -----------------------------------------------------

    @Suppress("DEPRECATION")
    private fun Bundle.snapshot(): Map<String, Any?> =
        keySet().associateWith { key -> get(key).let { if (it is Array<*>) it.toList() else it } }

    override fun applyChrome(sites: Set<String>?): ChromeResult {
        val manager = dpm ?: return ChromeResult.Failed
        return runCatching {
            val installed = try {
                app.packageManager.getPackageInfo(CHROME, 0)
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
            if (!installed) return@runCatching ChromeResult.NotInstalled
            val current = manager.getApplicationRestrictions(admin, CHROME)
            val next = Bundle(current)
            listOf(BLOCKLIST, INCOGNITO, DOH).forEach(next::remove)
            var missing = false
            if (sites != null) {
                // The keys and their types come from the installed Chrome, not from memory.
                val schema = app.getSystemService(RestrictionsManager::class.java)
                    ?.getManifestRestrictions(CHROME).orEmpty().associate { it.key to it.type }
                missing = listOf(BLOCKLIST, INCOGNITO, DOH).any { it !in schema }
                if (BLOCKLIST in schema && sites.isNotEmpty()) {
                    val list = sites.sorted()
                    if (schema[BLOCKLIST] == RestrictionEntry.TYPE_MULTI_SELECT) {
                        next.putStringArray(BLOCKLIST, list.toTypedArray())
                    } else {
                        next.putString(BLOCKLIST, JSONArray(list).toString())
                    }
                }
                if (INCOGNITO in schema) {
                    if (schema[INCOGNITO] == RestrictionEntry.TYPE_INTEGER) {
                        next.putInt(INCOGNITO, 1)
                    } else {
                        next.putString(INCOGNITO, "1")
                    }
                }
                if (DOH in schema) next.putString(DOH, "off")
            }
            if (next.snapshot() != current.snapshot()) {
                manager.setApplicationRestrictions(admin, CHROME, next)
                if (manager.getApplicationRestrictions(admin, CHROME).snapshot() != next.snapshot()) {
                    return@runCatching ChromeResult.Failed
                }
            }
            if (missing) ChromeResult.Unsupported else ChromeResult.Applied
        }.getOrDefault(ChromeResult.Failed)
    }

    // ---- Other browsers -------------------------------------------------------------------

    override fun browsers(): Set<String> {
        val view = Intent(Intent.ACTION_VIEW, Uri.parse("http://example.invalid"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        @Suppress("DEPRECATION")
        val found = app.packageManager.queryIntentActivities(view, PackageManager.MATCH_ALL)
        return found.map { it.activityInfo.packageName }.toSet() -
            setOf(CHROME, app.packageName, "com.android.captiveportallogin", "com.google.android.captiveportallogin")
    }

    override fun ownedBrowsers() = names("browsers")

    override fun saveOwnedBrowsers(packages: Set<String>) = prefs.edit().putStringSet("browsers", packages).commit()

    override fun setSuspended(packages: Set<String>, suspended: Boolean) {
        runCatching { control.setSuspended(packages, suspended) }
    }

    override fun isSuspended(packageName: String): Boolean? = runCatching {
        app.packageManager.getApplicationInfo(packageName, 0).flags and ApplicationInfo.FLAG_SUSPENDED != 0
    }.getOrNull()

    // ---- Wake-up --------------------------------------------------------------------------

    /** Not exact: the system may be a few minutes late. Opening fOCUS always catches up. */
    override fun wakeAfter(millis: Long) {
        val alarms = app.getSystemService(AlarmManager::class.java) ?: return
        val intent = PendingIntent.getBroadcast(
            app,
            WAKE_REQUEST,
            Intent(app, BootRecoveryReceiver::class.java).setAction(BootRecoveryReceiver.ACTION_WAKE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        if (millis <= 0) {
            alarms.cancel(intent)
        } else {
            alarms.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + millis, intent,
            )
        }
    }
}
