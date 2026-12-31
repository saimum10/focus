package com.focus.app.domain

/** What is known about the phone maker's app cloner. Nothing here comes from an OEM API. */
data class OemStatus(
    val oplusDevice: Boolean,
    /** Version of the maker's cloner app, or null when it is not installed or not visible. */
    val clonerVersion: String?,
)

/** A read-only report of what the phone exposes, for finding a supported OEM API later. */
sealed interface OemReport {
    data class Ready(val sections: List<OemSection>) : OemReport {
        fun text() = sections.joinToString("\n\n") { "== ${it.title} ==\n${it.body}" }
    }

    data object NeedsShizuku : OemReport
    data class Failed(val reason: String) : OemReport
}

data class OemSection(val title: String, val body: String)

interface OemIntegration {
    fun status(): OemStatus
    suspend fun inspect(): OemReport
    /** False when no screen could be opened. */
    fun openClonerSettings(): Boolean
}

/**
 * The launcher activities of a clone profile. The Oplus launcher asks package by package
 * (`OplusLauncherAppsCompat`), so that is done here too, together with the one bulk call.
 * A package that is refused is skipped; a refused bulk call matters only if nothing else was found.
 */
fun <T> cloneActivities(
    packages: Collection<String>,
    bulk: () -> List<T>,
    ofPackage: (String) -> List<T>,
    key: (T) -> String,
): List<T> {
    var refused: RuntimeException? = null
    val all = try {
        bulk()
    } catch (e: RuntimeException) {
        refused = e
        emptyList()
    }
    val each = packages.flatMap {
        try {
            ofPackage(it)
        } catch (_: RuntimeException) {
            emptyList()
        }
    }
    val found = (all + each).distinctBy(key)
    if (found.isEmpty()) refused?.let { throw it }
    return found
}
