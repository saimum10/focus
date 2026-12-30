package com.focus.app.data

import com.focus.app.domain.DeploymentLevel
import com.focus.app.domain.InterruptionSnapshot
import com.focus.app.domain.RestrictionJournalEntry

/**
 * Versioned key/value form of the restriction journal. Pure, so it runs in JVM tests.
 * Version 1 (no version key) and version 2 are what earlier builds wrote and are still read.
 * Version 3 added the Do Not Disturb state fOCUS itself set.
 * Anything that cannot be understood becomes a `damaged` entry, never an empty one.
 */
object RestrictionJournalCodec {
    const val VERSION = 3

    const val VERSION_KEY = "version"
    const val SUSPENDED = "suspended"
    const val LOCK_TASK = "lock_task_set"
    const val INTERRUPTION = "interruption"
    const val INTERRUPTION_APPLIED = "interruption_applied"
    const val UNINSTALL_BLOCKED = "uninstall_blocked"
    const val BACKEND = "backend"
    const val SESSION_END = "session_end"
    const val LAST_RELEASE = "last_release"
    const val DAMAGED = "damaged"

    fun encode(entry: RestrictionJournalEntry): Map<String, Any> = buildMap {
        put(VERSION_KEY, VERSION)
        put(SUSPENDED, entry.suspended)
        put(LOCK_TASK, entry.lockTaskSet)
        put(UNINSTALL_BLOCKED, entry.uninstallBlocked)
        entry.interruption?.let { put(INTERRUPTION, it.toStorage()) }
        entry.interruptionApplied?.let { put(INTERRUPTION_APPLIED, it.toStorage()) }
        entry.backend?.let { put(BACKEND, it.name) }
        entry.sessionEndWallMillis?.let { put(SESSION_END, it) }
        entry.lastReleaseAttemptMillis?.let { put(LAST_RELEASE, it) }
        if (entry.damaged) put(DAMAGED, true)
    }

    /** Null when nothing is stored. */
    fun decode(values: Map<String, Any>): RestrictionJournalEntry? {
        if (values.isEmpty()) return null
        var damaged = values[DAMAGED] == true
        val version = values[VERSION_KEY] ?: 1
        if (version !is Int || version > VERSION) damaged = true

        fun <T : Any> read(key: String, convert: (Any) -> T?): T? {
            val raw = values[key] ?: return null
            return convert(raw) ?: run { damaged = true; null }
        }

        val suspended = read(SUSPENDED) { raw -> (raw as? Set<*>)?.filterIsInstance<String>()?.toSet() }
        val lockTask = read(LOCK_TASK) { it as? Boolean }
        val uninstall = read(UNINSTALL_BLOCKED) { it as? Boolean }
        val interruption = read(INTERRUPTION) { raw -> (raw as? String)?.let { InterruptionSnapshot.fromStorage(it) } }
        val applied = read(INTERRUPTION_APPLIED) { raw -> (raw as? String)?.let { InterruptionSnapshot.fromStorage(it) } }
        val backend = read(BACKEND) { raw -> DeploymentLevel.entries.firstOrNull { it.name == raw } }
        val sessionEnd = read(SESSION_END) { it as? Long }
        val lastRelease = read(LAST_RELEASE) { it as? Long }

        val entry = RestrictionJournalEntry(
            suspended = suspended ?: emptySet(),
            lockTaskSet = lockTask ?: false,
            interruption = interruption,
            interruptionApplied = applied,
            uninstallBlocked = uninstall ?: false,
            backend = backend,
            sessionEndWallMillis = sessionEnd,
            lastReleaseAttemptMillis = lastRelease,
            damaged = damaged,
        )
        return if (entry.isEmpty) null else entry
    }
}
