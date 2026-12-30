package com.focus.app.data

import com.focus.app.domain.DeploymentLevel
import com.focus.app.domain.InterruptionSnapshot
import com.focus.app.domain.RestrictionJournalEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RestrictionJournalCodecTest {
    private val codec = RestrictionJournalCodec

    @Test
    fun everyFieldSurvivesARoundTrip() {
        val entry = RestrictionJournalEntry(
            suspended = setOf("com.a"),
            lockTaskSet = true,
            interruption = InterruptionSnapshot(1, 2, 3, 4, 5, 6),
            interruptionApplied = InterruptionSnapshot(2, 8, 0, 4, 5, 6),
            uninstallBlocked = true,
            backend = DeploymentLevel.DeviceOwner,
            sessionEndWallMillis = 10L,
            lastReleaseAttemptMillis = 20L,
        )
        assertEquals(entry, codec.decode(codec.encode(entry)))
    }

    @Test
    fun aVersionOneRecordIsStillRead() {
        val old = mapOf<String, Any>(codec.SUSPENDED to setOf("com.a"), codec.LOCK_TASK to false)
        assertEquals(RestrictionJournalEntry(setOf("com.a")), codec.decode(old))
    }

    @Test
    fun aVersionTwoRecordHasNoAppliedState() {
        val old = mapOf<String, Any>(codec.VERSION_KEY to 2, codec.INTERRUPTION to "1,2,3,4,5,6")
        assertEquals(RestrictionJournalEntry(interruption = InterruptionSnapshot(1, 2, 3, 4, 5, 6)), codec.decode(old))
    }

    @Test
    fun nothingStoredAndAnEmptyEntryAreNull() {
        assertNull(codec.decode(emptyMap()))
        assertNull(codec.decode(codec.encode(RestrictionJournalEntry())))
    }

    @Test
    fun whatCannotBeUnderstoodIsDamaged_neverEmpty() {
        listOf<Map<String, Any>>(
            mapOf(codec.VERSION_KEY to codec.VERSION + 1),
            mapOf(codec.INTERRUPTION to "not numbers"),
            mapOf(codec.SUSPENDED to "not a set"),
            mapOf(codec.INTERRUPTION_APPLIED to "1,2"),
            mapOf(codec.BACKEND to "Root"),
            mapOf(codec.DAMAGED to true),
        ).forEach { assertTrue(it.toString(), codec.decode(it)!!.damaged) }
    }
}
