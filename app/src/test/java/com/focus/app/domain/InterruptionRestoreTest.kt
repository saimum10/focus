package com.focus.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InterruptionRestoreTest {
    //                                  filter, categories, calls, messages, visual, conversations
    private val original = InterruptionSnapshot(1, 0b0110, 2, 1, 0b0001, 1)
    private val applied = InterruptionSnapshot(2, 0b1100, 0, 1, 0b0001, 1)

    @Test
    fun untouchedStateIsRestoredCompletely() {
        val step = InterruptionRestore.plan(original, applied, applied)
        assertEquals(original.copy(filter = applied.filter), step.policy)
        assertEquals(original.filter, step.filter)
    }

    @Test
    fun aChangedFilterIsKept_butTheUntouchedPolicyGoesBack() {
        val step = InterruptionRestore.plan(original, applied, applied.copy(filter = 3))
        assertNull(step.filter)
        assertEquals(original.categories, step.policy!!.categories)
        assertEquals(original.callSenders, step.policy!!.callSenders)
    }

    @Test
    fun aChangedPolicyFieldIsKept_whileTheFilterStaysTheSame() {
        val current = applied.copy(callSenders = 1, messageSenders = 2)
        val step = InterruptionRestore.plan(original, applied, current)
        assertEquals(1, step.policy!!.callSenders)
        assertEquals(2, step.policy!!.messageSenders)
        assertEquals(original.categories, step.policy!!.categories)
        assertEquals(original.filter, step.filter)
    }

    @Test
    fun categoriesAreDecidedBitByBit() {
        // The person switched bit 0 on and bit 3 off; bits 1 and 2 are as fOCUS left them.
        val step = InterruptionRestore.plan(original, applied, applied.copy(categories = 0b0101))
        assertEquals(0b0111, step.policy!!.categories)
    }

    @Test
    fun whenNothingWasAppliedNothingIsWritten() {
        val step = InterruptionRestore.plan(original, applied, original)
        assertNull(step.policy)
        assertNull(step.filter)
    }
}
