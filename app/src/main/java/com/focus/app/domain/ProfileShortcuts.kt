package com.focus.app.domain

/** What a home screen shortcut does. */
enum class ShortcutKind { Switch, Apps, Dashboard, App }

private const val PROFILE = "profile"
private const val APP = "app"
private const val SERIAL = "serial"

/**
 * What one shortcut points at. The [serial] is never reused by Android, unlike [userId], so a shortcut
 * of a deleted profile can never act on a newer profile that got the same id.
 */
data class ShortcutTarget(
    val kind: ShortcutKind,
    val userId: Int,
    val serial: Long,
    /** Only for [ShortcutKind.App]. */
    val packageName: String? = null,
    val activity: String? = null,
) {
    /** Package and class names cannot contain ':', so the parts stay apart. */
    val id: String
        get() = if (kind == ShortcutKind.App) {
            "$APP:$packageName:user:$userId:$SERIAL:$serial:${activity.orEmpty()}"
        } else {
            "$PROFILE:${kind.name}:user:$userId:$SERIAL:$serial"
        }

    val valid: Boolean
        get() = userId >= 0 && serial >= 0 && (kind != ShortcutKind.App || !packageName.isNullOrEmpty())

    companion object {
        /** The serial number inside a shortcut id of fOCUS, or null for any other id. */
        fun serialOf(id: String): Long? {
            val parts = id.split(':')
            if (parts.first() != PROFILE && parts.first() != APP) return null
            val at = parts.indexOf(SERIAL)
            return if (at < 0) null else parts.getOrNull(at + 1)?.toLongOrNull()
        }
    }
}

/** Intent extras of a shortcut: written when it is pinned, read when it is tapped. */
object ShortcutExtras {
    const val KIND = "com.focus.app.shortcut.KIND"
    const val USER = "com.focus.app.shortcut.USER"
    const val SERIAL = "com.focus.app.shortcut.SERIAL"
    const val PACKAGE = "com.focus.app.shortcut.PACKAGE"
    const val ACTIVITY = "com.focus.app.shortcut.ACTIVITY"
}

/** Null when the values do not describe a shortcut of fOCUS. */
fun shortcutTarget(kind: String?, userId: Int, serial: Long, packageName: String?, activity: String?): ShortcutTarget? {
    val known = ShortcutKind.entries.firstOrNull { it.name == kind } ?: return null
    return ShortcutTarget(known, userId, serial, packageName, activity).takeIf { it.valid }
}

enum class PinResult {
    /** The launcher was asked. Only the launcher decides whether it appears. */
    Requested,
    AlreadyPinned,
    Unsupported,
    /** The profile is gone, or the system does not say which one it is. */
    UnknownProfile,
    Failed,
}

/** What shortcuts need from Android. */
interface ShortcutPlatform {
    val supported: Boolean
    /** Negative when the user is not there or the system does not tell. */
    fun serialOf(userId: Int): Long
    fun pinnedIds(): Set<String>
    /** True when the launcher accepted the request. */
    fun request(target: ShortcutTarget, label: String, longLabel: String, icon: ByteArray?): Boolean
    fun update(target: ShortcutTarget, label: String, longLabel: String, icon: ByteArray?)
    fun disable(ids: List<String>)
}

/**
 * Home screen shortcuts, on the launcher of the user fOCUS runs in. Android gives an app no way to
 * put a shortcut on the launcher of another user.
 */
interface ProfileShortcuts {
    val supported: Boolean

    /** [expectedSerial] is the profile the person saw. Null when the screen only knows the user id. */
    suspend fun pin(
        kind: ShortcutKind,
        userId: Int,
        expectedSerial: Long?,
        label: String,
        longLabel: String,
        packageName: String? = null,
        activity: String? = null,
        /** PNG bytes of the app icon, for [ShortcutKind.App]. */
        icon: ByteArray? = null,
    ): PinResult

    /** True when [target] still points at the profile it was made for. */
    suspend fun isCurrent(target: ShortcutTarget): Boolean

    /** Greys out the shortcuts of a profile that was deleted. */
    suspend fun disableFor(serial: Long)
}
