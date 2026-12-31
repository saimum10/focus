package com.focus.app.domain

/** What fOCUS needs around the other Android users it makes as Device Owner. Android 9+. */
interface SecondSpace {
    fun state(): SpaceState

    /** Changes the name fOCUS shows for a space. Android's own name for that user stays. */
    fun rename(id: Long, name: String)

    /** From inside a space, back to the main user. */
    fun returnToMain(): Boolean

    /** Blocks (or allows again) switching away from this user, the system's switcher included. */
    fun lockSwitching(locked: Boolean)
}

data class SpaceState(
    val canManage: Boolean = false,
    val insideSpace: Boolean = false,
    val spaces: List<Long> = emptyList(),
    /** Missing for a space made before fOCUS kept names. */
    val names: Map<Long, String> = emptyMap(),
)
