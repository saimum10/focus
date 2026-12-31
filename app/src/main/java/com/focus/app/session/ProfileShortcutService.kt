package com.focus.app.session

import com.focus.app.domain.*
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Creates, checks and disables profile shortcuts. A failure is never reported as success. */
class ProfileShortcutService(
    private val platform: ShortcutPlatform,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ProfileShortcuts {
    override val supported: Boolean
        get() = try {
            platform.supported
        } catch (_: RuntimeException) {
            false
        }

    override suspend fun pin(
        kind: ShortcutKind,
        userId: Int,
        expectedSerial: Long?,
        label: String,
        longLabel: String,
        packageName: String?,
        activity: String?,
        icon: ByteArray?,
    ): PinResult = withContext(io) {
        try {
            if (!platform.supported) return@withContext PinResult.Unsupported
            val serial = platform.serialOf(userId)
            val target = ShortcutTarget(kind, userId, serial, packageName, activity)
            when {
                !target.valid || (expectedSerial != null && expectedSerial != serial) -> PinResult.UnknownProfile
                // Some launchers refuse a second copy, so a pinned one only gets its label and icon renewed.
                target.id in platform.pinnedIds() -> {
                    platform.update(target, label, longLabel, icon)
                    PinResult.AlreadyPinned
                }
                platform.request(target, label, longLabel, icon) -> PinResult.Requested
                else -> PinResult.Failed
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            PinResult.Failed
        }
    }

    override suspend fun isCurrent(target: ShortcutTarget): Boolean = withContext(io) {
        try {
            target.valid && platform.serialOf(target.userId) == target.serial
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun disableFor(serial: Long) = withContext(io) {
        try {
            val ids = platform.pinnedIds().filter { ShortcutTarget.serialOf(it) == serial }
            if (ids.isNotEmpty()) platform.disable(ids)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A shortcut that stays enabled is still refused when tapped: the serial no longer matches.
        }
    }
}
