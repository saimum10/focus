package com.focus.app.domain

/**
 * Decides what to write back when fOCUS may still change the global Do Not Disturb state (Android 14 and older).
 * Each part is restored only if it is still exactly what fOCUS set; anything changed since is the person's choice.
 * [InterruptionSnapshot.categories] and [InterruptionSnapshot.visualEffects] are bit masks, so they are
 * decided bit by bit; the other fields are single values.
 */
object InterruptionRestore {
    /** Null means: leave that part as it is now. Only the policy fields of [policy] are meaningful. */
    data class Step(val policy: InterruptionSnapshot?, val filter: Int?)

    fun plan(original: InterruptionSnapshot, applied: InterruptionSnapshot, current: InterruptionSnapshot): Step {
        val merged = current.copy(
            categories = bits(original.categories, applied.categories, current.categories),
            callSenders = value(original.callSenders, applied.callSenders, current.callSenders),
            messageSenders = value(original.messageSenders, applied.messageSenders, current.messageSenders),
            visualEffects = bits(original.visualEffects, applied.visualEffects, current.visualEffects),
            conversationSenders = value(original.conversationSenders, applied.conversationSenders, current.conversationSenders),
        )
        val filter = original.filter.takeIf { current.filter == applied.filter && it != current.filter }
        return Step(policy = merged.takeIf { it != current }, filter = filter)
    }

    private fun value(original: Int, applied: Int, current: Int): Int = if (current == applied) original else current

    private fun bits(original: Int, applied: Int, current: Int): Int {
        val changedByPerson = applied xor current
        return (original and changedByPerson.inv()) or (current and changedByPerson)
    }
}
