package com.focus.app.domain

/** Minutes per weekday (Monday first), 0 = no limit. [next] starts on the following day. */
data class LimitState(val now: List<Int> = List(7) { 0 }, val next: List<Int> = now, val day: Long = 0) {
    fun rolled(today: Long) = if (today > day) LimitState(next, next, today) else this

    /** Strict: a stricter value applies at once, a looser one from the next day. */
    fun set(weekday: Int, minutes: Int): LimitState {
        val old = now[weekday]
        val stricter = minutes > 0 && (old == 0 || minutes < old)
        return copy(
            now = if (stricter) now.toMutableList().also { it[weekday] = minutes } else now,
            next = next.toMutableList().also { it[weekday] = minutes },
        )
    }
}

data class LimitEvent(val time: Long, val key: String, val pkg: String, val resumed: Boolean?)

/** Time with any counted activity in front. A null [UsageEvent.resumed] is screen off. */
fun foregroundMillis(events: List<LimitEvent>, excluded: Set<String>, from: Long, to: Long): Long {
    val open = HashSet<String>()
    var since = 0L
    var total = 0L
    for (e in events) {
        val was = open.isNotEmpty()
        when {
            e.resumed == null -> open.clear()
            e.resumed && e.pkg !in excluded -> open.add(e.key)
            else -> open.remove(e.key)
        }
        if (!was && open.isNotEmpty()) since = e.time
        if (was && open.isEmpty()) total += (e.time.coerceAtMost(to) - since.coerceAtLeast(from)).coerceAtLeast(0)
    }
    if (open.isNotEmpty()) total += (to - since.coerceAtLeast(from)).coerceAtLeast(0)
    return total
}

data class LimitStatus(
    val usedMillis: Long?, val minutes: Int, val blocked: Boolean, val canBlock: Boolean, val next: List<Int>,
) {
    val configured get() = minutes > 0 || next.any { it > 0 }
}

/** [wall] cannot be moved by changing the clock within one boot. */
data class TrustedTime(val wall: Long, val day: Long, val dayStart: Long)

interface LimitPlatform {
    fun time(): TrustedTime
    fun load(): LimitState
    fun save(state: LimitState): Boolean
    fun owned(): Set<String>
    fun saveOwned(packages: Set<String>): Boolean
    /** Null without Usage access. */
    fun events(from: Long, to: Long): List<LimitEvent>?
    fun canBlock(): Boolean
    fun setSuspended(packages: Set<String>, suspended: Boolean)
    /** Null when not installed. */
    fun isSuspended(packageName: String): Boolean?
    fun warn(day: Long, minutesLeft: Int)
}

interface DailyLimit {
    /** Brings the block up to date and reports it. */
    suspend fun tick(): LimitStatus
    suspend fun set(weekday: Int, minutes: Int): Boolean
}

interface LimitHolder {
    val dailyLimit: DailyLimit
}
