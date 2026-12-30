package com.focus.app.device

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import com.focus.app.domain.*

class AndroidReelsBlocker(context: Context) : ReelsBlocker {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("reels", Context.MODE_PRIVATE)

    private fun boot() = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, 0)

    private fun names(key: String) = prefs.getStringSet(key, null).orEmpty()
        .mapNotNullTo(HashSet()) { n -> ReelsPlatform.entries.firstOrNull { it.name == n } }

    private fun load() = ReelsState(
        names("platforms"), prefs.getLong("wall", 0), prefs.getLong("elapsed", 0), prefs.getInt("boot", -1),
    )

    override fun serviceEnabled(): Boolean {
        val mine = ComponentName(app, ReelsBlockService::class.java)
        return Settings.Secure.getString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == mine }
    }

    override fun remainingMillis() =
        load().remaining(System.currentTimeMillis(), SystemClock.elapsedRealtime(), boot())

    override fun active(): Set<ReelsPlatform> = if (remainingMillis() > 0) load().platforms else emptySet()

    override fun detected(): Set<ReelsPlatform> = names("detected")

    fun markDetected(platform: ReelsPlatform) {
        prefs.edit().putStringSet("detected", (detected() + platform).map { it.name }.toSet()).apply()
    }

    override fun start(platforms: Set<ReelsPlatform>, minutes: Int): Boolean {
        val next = load().extend(
            platforms, minutes, System.currentTimeMillis(), SystemClock.elapsedRealtime(), boot(),
        )
        return prefs.edit().putStringSet("platforms", next.platforms.map { it.name }.toSet())
            .putLong("wall", next.endWall).putLong("elapsed", next.endElapsed).putInt("boot", next.boot).commit()
    }
}

/** Looks only for the markers below. Nothing on screen is stored or logged. */
class ReelsBlockService : AccessibilityService() {
    private val blocker by lazy { AndroidReelsBlocker(this) }
    private val limiter = BackLimiter()
    private var quietUntil = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val now = SystemClock.elapsedRealtime()
        if (now < quietUntil) return
        val pkg = event?.packageName?.toString() ?: return
        val platform = ReelsPlatform.entries.firstOrNull { pkg in it.packages } ?: return
        if (platform !in blocker.active() || !shows(platform, pkg)) return
        quietUntil = now + 1_200
        blocker.markDetected(platform)
        val home = platform == ReelsPlatform.TikTok || limiter.goHome(now)
        performGlobalAction(if (home) GLOBAL_ACTION_HOME else GLOBAL_ACTION_BACK)
    }

    /** The one place for detector rules: app updates can rename these view ids. */
    private fun shows(platform: ReelsPlatform, pkg: String): Boolean {
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() != pkg) return false
        fun nodes(id: String) = root.findAccessibilityNodeInfosByViewId("$pkg:id/$id")
        return when (platform) {
            ReelsPlatform.TikTok -> true
            ReelsPlatform.YouTube -> nodes("reel_recycler").any { it.isVisibleToUser }
            ReelsPlatform.Instagram -> nodes("clips_viewer_view_pager").any { it.isVisibleToUser }
            // Not while the person is still typing in the address bar.
            ReelsPlatform.Chrome -> nodes("url_bar").any { !it.isFocused && isShortVideoUrl(it.text?.toString().orEmpty()) }
        }
    }

    override fun onInterrupt() = Unit
}
