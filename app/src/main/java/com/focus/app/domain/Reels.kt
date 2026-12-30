package com.focus.app.domain

/** Detector targets. Facebook and X are absent: no reliable way to recognise their video screens yet. */
enum class ReelsPlatform(val label: String, val packages: Set<String>) {
    YouTube("YouTube Shorts", setOf("com.google.android.youtube")),
    Instagram("Instagram Reels", setOf("com.instagram.android")),
    TikTok("TikTok (whole app)", setOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill")),
    Chrome("Chrome: Shorts, Reels, TikTok links", setOf("com.android.chrome")),
}

const val MAX_REELS_MINUTES = 30 * 24 * 60

data class ReelsState(
    val platforms: Set<ReelsPlatform> = emptySet(),
    val endWall: Long = 0,
    val endElapsed: Long = 0,
    val boot: Int = -1,
) {
    /** Within one boot only the monotonic clock counts, so changing the time does not help. */
    fun remaining(wall: Long, elapsed: Long, bootNow: Int): Long =
        (if (boot == bootNow) endElapsed - elapsed else endWall - wall).coerceAtLeast(0)

    /** Strict: a running block can only gain platforms or time. */
    fun extend(add: Set<ReelsPlatform>, minutes: Int, wall: Long, elapsed: Long, bootNow: Int): ReelsState {
        val left = remaining(wall, elapsed, bootNow)
        val next = maxOf(left, minutes.coerceIn(1, MAX_REELS_MINUTES) * 60_000L)
        return ReelsState((if (left > 0) platforms else emptySet()) + add, wall + next, elapsed + next, bootNow)
    }
}

fun isShortVideoUrl(text: String): Boolean {
    val url = text.trim().lowercase().substringAfter("://")
    val host = url.substringBefore('/')
    if ('.' !in host || ' ' in url) return false
    if (host == "tiktok.com" || host.endsWith(".tiktok.com")) return true
    val first = url.substringAfter('/', "").substringBefore('/').substringBefore('?')
    return first == "shorts" || first == "reel" || first == "reels"
}

/** True on the third attempt within a minute: then Home instead of Back. */
class BackLimiter {
    private val times = ArrayDeque<Long>()

    fun goHome(now: Long): Boolean {
        times.addLast(now)
        while (now - times.first() > 60_000L) times.removeFirst()
        return (times.size >= 3).also { if (it) times.clear() }
    }
}

interface ReelsBlocker {
    fun serviceEnabled(): Boolean
    fun remainingMillis(): Long
    fun active(): Set<ReelsPlatform>
    /** Platforms whose screen was really recognised on this phone. */
    fun detected(): Set<ReelsPlatform>
    fun start(platforms: Set<ReelsPlatform>, minutes: Int): Boolean
}
