package com.focus.app.device

import com.focus.app.domain.OemSection
import com.focus.app.domain.ShizukuFailure

private const val END = "focus-end"
private const val SECONDS = 60L
private const val JAR_SECONDS = 180L
private const val MAX_SECTION = 8_000

/**
 * Read-only commands, run through Shizuku, that show what an Oplus phone exposes about its app
 * cloner. Nothing is changed and no OEM method is called. Plain Kotlin; all calls block.
 */
internal class OemInspector(private val shell: ShellTransport) {
    private class Check(val title: String, val script: String, val seconds: Long = SECONDS)

    /** Throws [ShellException] only when the shell cannot be reached at all. */
    fun report(): List<OemSection> = CHECKS.map { check ->
        OemSection(
            check.title,
            try {
                run(check.script, check.seconds).ifBlank { "(nothing found)" }
            } catch (e: ShellException) {
                if (e.failure == ShizukuFailure.ServiceUnavailable) throw e
                "(failed: ${e.message})"
            },
        )
    }

    private fun run(script: String, seconds: Long): String {
        val output = shell.run(listOf("sh", "-c", "$script\necho $END", "sh"), seconds)
        val lines = output.lines()
        if (lines.none { it.trim() == END }) {
            throw ShellException(ShizukuFailure.CommandFailed, "incomplete or rejected")
        }
        val text = lines.filterNot { it.trim() == END }.joinToString("\n").trim()
        return if (text.length > MAX_SECTION) text.take(MAX_SECTION) + "\n(cut)" else text
    }

    private companion object {
        val CHECKS = listOf(
            Check("Phone", "getprop ro.product.model; getprop ro.build.version.release; getprop ro.build.display.id"),
            Check("Users", "dumpsys user 2>&1 | grep -E 'UserInfo\\{|Type:|mStartWithParent|mShowIn|mDeleteAppWithParent'"),
            Check("Cloner package", "pm path com.oplus.multiapp 2>&1"),
            Check("Cloner details", "dumpsys package com.oplus.multiapp 2>&1 | head -n 300"),
            Check("Features", "pm list features 2>&1 | grep -i -e multiapp -e multi_app -e clone"),
            Check("System services", "service list 2>&1 | grep -i -e multiapp -e multi_app -e clone"),
            Check("Permissions", "pm list permissions -f 2>&1 | grep -i -A 3 -e multiapp -e multi_app"),
            Check(
                "Settings keys",
                "for n in system secure global; do settings list \$n 2>/dev/null </dev/null | " +
                    "grep -i -e multiapp -e multi_app | sed \"s/^/\$n: /\"; done",
            ),
            // A mention is not a definition: it only narrows down which file to study next.
            Check(
                "Jars mentioning OplusMultiAppManager",
                "for j in /system/framework/*.jar /system_ext/framework/*.jar /product/framework/*.jar; do " +
                    "[ -f \"\$j\" ] || continue; " +
                    "unzip -p \"\$j\" 'classes*.dex' 2>/dev/null </dev/null | " +
                    "grep -a -q -F 'Lcom/oplus/multiapp/OplusMultiAppManager;' && echo \"\$j\"; done",
                JAR_SECONDS,
            ),
        )
    }
}
