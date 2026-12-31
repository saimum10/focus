package com.focus.app.domain

/** A second Android user ("space") made by fOCUS as Device Owner. Android 9+. */
interface SecondSpace {
    fun state(): SpaceState

    /** Null on success, otherwise what the system said. Blocks: call off the main thread. */
    fun create(): String?

    fun enter(id: Long): Boolean

    /** Deletes the space and everything in it. */
    fun delete(id: Long): Boolean

    /** From inside a space, back to the main user. */
    fun returnToMain(): Boolean

    /** Blocks (or allows again) switching away from this user, the system's switcher included. */
    fun lockSwitching(locked: Boolean)
}

data class SpaceState(
    val canManage: Boolean = false,
    val insideSpace: Boolean = false,
    val spaces: List<Long> = emptyList(),
)
