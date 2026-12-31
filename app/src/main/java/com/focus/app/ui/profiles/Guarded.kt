package com.focus.app.ui.profiles

import kotlinx.coroutines.CancellationException

/** Turns an unexpected error into a result the screen can show. */
internal suspend fun <T> guarded(failed: (String) -> T, work: suspend () -> T): T = try {
    work()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    failed(e.message ?: e.javaClass.simpleName)
}
