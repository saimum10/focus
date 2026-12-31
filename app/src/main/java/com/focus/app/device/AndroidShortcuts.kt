package com.focus.app.device

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import com.focus.app.R
import com.focus.app.domain.ShortcutExtras
import com.focus.app.domain.ShortcutKind
import com.focus.app.domain.ShortcutPlatform
import com.focus.app.domain.ShortcutTarget

private const val PER_USER = 100_000

/** 108dp adaptive icon at 3x. Launchers may crop everything outside the middle two thirds. */
private const val SIZE = 324

/**
 * Pinned shortcuts through the public [ShortcutManager]. Each opens [activity] of fOCUS with the
 * target in its extras; that activity checks the target again before acting.
 */
internal class AndroidShortcuts(context: Context, private val activity: Class<*>) : ShortcutPlatform {
    private val app = context.applicationContext
    private val manager get() = app.getSystemService(ShortcutManager::class.java)

    override val supported: Boolean
        get() = manager?.isRequestPinShortcutSupported == true

    override fun serialOf(userId: Int): Long = app.getSystemService(UserManager::class.java)
        .getSerialNumberForUser(UserHandle.getUserHandleForUid(userId * PER_USER))

    override fun pinnedIds(): Set<String> = manager?.pinnedShortcuts.orEmpty().map { it.id }.toSet()

    override fun request(target: ShortcutTarget, label: String, longLabel: String, icon: ByteArray?): Boolean =
        manager?.requestPinShortcut(info(target, label, longLabel, icon), null) == true

    override fun update(target: ShortcutTarget, label: String, longLabel: String, icon: ByteArray?) {
        manager?.updateShortcuts(listOf(info(target, label, longLabel, icon)))
    }

    override fun disable(ids: List<String>) {
        manager?.disableShortcuts(ids, app.getString(R.string.shortcut_profile_gone))
    }

    private fun info(target: ShortcutTarget, label: String, longLabel: String, icon: ByteArray?): ShortcutInfo {
        val intent = Intent(app, activity)
            .setAction(Intent.ACTION_VIEW)
            .putExtra(ShortcutExtras.KIND, target.kind.name)
            .putExtra(ShortcutExtras.USER, target.userId)
            .putExtra(ShortcutExtras.SERIAL, target.serial)
        target.packageName?.let { intent.putExtra(ShortcutExtras.PACKAGE, it) }
        target.activity?.let { intent.putExtra(ShortcutExtras.ACTIVITY, it) }
        return ShortcutInfo.Builder(app, target.id)
            .setShortLabel(label)
            .setLongLabel(longLabel)
            .setIcon(Icon.createWithAdaptiveBitmap(draw(target, label, icon)))
            .setIntent(intent)
            .build()
    }

    /** A colour per user, a picture of what the shortcut does, and the user id as a badge. */
    private fun draw(target: ShortcutTarget, label: String, icon: ByteArray?): Bitmap {
        val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val color = COLORS[target.userId % COLORS.size]
        canvas.drawColor(color)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = Color.WHITE }
        val middle = SIZE / 2f
        val appIcon = icon?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        when {
            appIcon != null -> canvas.drawBitmap(appIcon, null, RectF(91f, 91f, 233f, 233f), Paint(Paint.FILTER_BITMAP_FLAG))
            target.kind == ShortcutKind.Apps -> for (x in listOf(107f, 169f)) {
                for (y in listOf(107f, 169f)) canvas.drawRoundRect(x, y, x + 48f, y + 48f, 10f, 10f, paint)
            }
            target.kind == ShortcutKind.Switch -> {
                canvas.drawRect(104f, 126f, 186f, 144f, paint)
                canvas.drawPath(triangle(184f, 105f, 222f, 135f, 184f, 165f), paint)
                canvas.drawRect(138f, 180f, 220f, 198f, paint)
                canvas.drawPath(triangle(140f, 159f, 102f, 189f, 140f, 219f), paint)
            }
            else -> {
                paint.textAlign = Paint.Align.CENTER
                paint.textSize = 120f
                paint.typeface = Typeface.DEFAULT_BOLD
                val letter = label.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?"
                canvas.drawText(letter, middle, middle - (paint.ascent() + paint.descent()) / 2, paint)
            }
        }
        drawBadge(canvas, target.userId.toString(), color)
        return bitmap
    }

    private fun drawBadge(canvas: Canvas, text: String, color: Int) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
            textSize = if (text.length > 2) 32f else 40f
        }
        val x = 218f
        val y = 218f
        paint.color = Color.WHITE
        canvas.drawCircle(x, y, 38f, paint)
        paint.color = color
        canvas.drawText(text, x, y - (paint.ascent() + paint.descent()) / 2, paint)
    }

    private fun triangle(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) = Path().apply {
        moveTo(x1, y1)
        lineTo(x2, y2)
        lineTo(x3, y3)
        close()
    }

    private companion object {
        val COLORS = intArrayOf(
            0xFF1565C0.toInt(), 0xFF2E7D32.toInt(), 0xFF6A1B9A.toInt(), 0xFFC62828.toInt(),
            0xFF00695C.toInt(), 0xFFAD1457.toInt(), 0xFF4E342E.toInt(), 0xFF37474F.toInt(),
        )
    }
}
