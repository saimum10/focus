package com.focus.app.domain

enum class UsageEventKind { Resumed, Paused, ScreenOff }

/** [activity] identifies one activity (package and class); unused for [UsageEventKind.ScreenOff]. */
data class UsageEvent(val timeMillis: Long, val activity: String, val kind: UsageEventKind)

sealed interface ScreenTimeReading {
    data object NoPermission : ScreenTimeReading
    data object Unavailable : ScreenTimeReading
    data class Today(val millis: Long) : ScreenTimeReading
}

interface ScreenTimeSource {
    suspend fun today(): ScreenTimeReading
}

object ScreenTime {
    /**
     * Time within [from]..[to] during which at least one activity was in the foreground.
     * [events] are in time order and should start well before [from], so that an app already
     * open at [from] is counted. Overlapping activities (split screen) count once.
     */
    fun total(events: List<UsageEvent>, from: Long, to: Long): Long {
        val open = HashSet<String>()
        var since = 0L
        var total = 0L
        fun close(at: Long) {
            total += (minOf(at, to) - maxOf(since, from)).coerceAtLeast(0L)
        }
        for (event in events) {
            when (event.kind) {
                UsageEventKind.Resumed -> {
                    if (open.isEmpty()) since = event.timeMillis
                    open.add(event.activity)
                }
                UsageEventKind.Paused ->
                    if (open.remove(event.activity) && open.isEmpty()) close(event.timeMillis)
                UsageEventKind.ScreenOff -> if (open.isNotEmpty()) {
                    close(event.timeMillis)
                    open.clear()
                }
            }
        }
        if (open.isNotEmpty()) close(to)
        return total
    }
}
