package com.focus.app.device

import com.focus.app.domain.NewProfileType
import com.focus.app.domain.ProfileState
import com.focus.app.domain.ProfileType
import com.focus.app.domain.ShizukuFailure

private const val END = "focus-end"
private const val READ_SECONDS = 60L
private const val CHANGE_SECONDS = 120L

internal data class ShellUser(val id: Int, val name: String, val type: ProfileType)

internal data class UserDetails(val state: ProfileState, val apps: Int?, val userApps: Int?)

/**
 * The `cmd user`, `am` and `pm` commands for users and profiles, run through Shizuku.
 * Plain Kotlin. All calls block and throw [ShellException].
 */
internal class ProfileShell(private val shell: ShellTransport) {
    fun list(): List<ShellUser> {
        val output = run("cmd user list -v 2>&1", emptyList(), READ_SECONDS)
        // Some builds may not have the verbose form: the plain one gives no type, so none is guessed.
        return parseVerbose(output).ifEmpty { parsePlain(run("pm list users 2>&1", emptyList(), READ_SECONDS)) }
            .ifEmpty { fail("the user list cannot be read: ${output.trim().take(120)}") }
    }

    fun details(ids: List<Int>): Map<Int, UserDetails> {
        val output = run(DETAILS_SCRIPT, ids.map { it.toString() }, READ_SECONDS)
        val values = output.lineSequence().map { it.trim().split(' ', limit = 3) }
            .filter { it.size == 3 }
            .associate { (key, id, value) -> (key to id.toIntOrNull()) to value }
        return ids.associateWith { id ->
            UserDetails(
                state = parseState(values["state" to id].orEmpty()),
                // Every real user has system packages, so zero means the listing failed.
                apps = values["apps" to id]?.toIntOrNull()?.takeIf { it > 0 },
                userApps = values["added" to id]?.toIntOrNull(),
            )
        }
    }

    /** Parent user of every profile, from `dumpsys user`. Empty when the format is not the expected one. */
    fun parents(): Map<Int, Int> = parseParents(run("dumpsys user 2>&1", emptyList(), READ_SECONDS))

    /** Returns the new user id. [parentId] is used for a managed profile only. */
    fun create(type: NewProfileType, name: String, parentId: Int): Int {
        // The name travels as a positional argument and is never part of the script text.
        val script = when (type) {
            NewProfileType.FullUser -> "pm create-user \"$1\" 2>&1"
            NewProfileType.Managed -> "pm create-user --profileOf \"$2\" --managed \"$1\" 2>&1"
            NewProfileType.Clone -> fail("no supported way to create an OEM clone profile")
        }
        val output = run(script, listOf(name, parentId.toString()), CHANGE_SECONDS)
        return CREATED.find(output)?.groupValues?.get(1)?.toIntOrNull() ?: fail(output.trim().take(200))
    }

    fun remove(id: Int) {
        require(id > 0)
        val output = run(REMOVE_SCRIPT, listOf(id.toString()), CHANGE_SECONDS)
        if (output.lineSequence().none { it.trim().startsWith("Success:") }) fail(output.trim().take(200))
    }

    /** The system only queues the switch: check [currentUser] to see whether it happened. */
    fun switchUser(id: Int) {
        require(id >= 0)
        val output = run("am switch-user \"$1\" 2>&1", listOf(id.toString()), CHANGE_SECONDS).trim()
        if (SWITCH_ERRORS.any { it in output }) fail(output.take(200))
    }

    fun currentUser(): Int? = run("am get-current-user 2>&1", emptyList(), READ_SECONDS).trim().toIntOrNull()

    fun startUser(id: Int) {
        require(id > 0)
        val output = run(START_SCRIPT, listOf(id.toString()), CHANGE_SECONDS)
        if (output.lineSequence().none { it.trim().startsWith("Success:") }) fail(output.trim().take(200))
    }

    /** `-f` force-stops, `-w` waits until the user is down. */
    fun stop(id: Int) {
        require(id > 0)
        val output = run("am stop-user -w -f \"$1\" 2>&1", listOf(id.toString()), CHANGE_SECONDS).trim()
        if (SWITCH_ERRORS.any { it in output }) fail(output.take(200))
    }

    private fun run(script: String, args: List<String>, seconds: Long): String {
        val output = shell.run(listOf("sh", "-c", "$script\necho $END", "sh") + args, seconds)
        val lines = output.lines()
        if (lines.none { it.trim() == END }) fail("incomplete or rejected: ${output.trim().take(120)}")
        return lines.filterNot { it.trim() == END }.joinToString("\n")
    }

    private fun fail(message: String): Nothing = throw ShellException(ShizukuFailure.CommandFailed, message)

    companion object {
        private val VERBOSE = Regex("""^\d+: id=(\d+), name=(.*), type=([\w.]+), flags=.*$""")
        private val PLAIN = Regex("""UserInfo\{(\d+):(.*):[0-9a-fA-F]+\}""")
        private val PARENT = Regex("""UserInfo\{(\d+):[^\n]*\}[^\n]*\bparentId=(\d+)""")
        private val CREATED = Regex("""Success: created user id (\d+)""")

        private val DETAILS_SCRIPT = """
            for u in "§@"; do
              echo "state §u §(am get-started-user-state "§u" 2>&1 </dev/null)"
              if o=§(pm list packages --user "§u" 2>/dev/null </dev/null); then
                echo "apps §u §(echo "§o" | grep -c '^package:')"
              fi
              if o=§(pm list packages -3 --user "§u" 2>/dev/null </dev/null); then
                echo "added §u §(echo "§o" | grep -c '^package:')"
              fi
            done
        """.trimIndent().replace('§', '$')

        private val REMOVE_SCRIPT = """
            o=§(pm remove-user --wait "§1" 2>&1)
            case "§o" in
              *"nknown option"*) pm remove-user "§1" 2>&1 ;;
              *) echo "§o" ;;
            esac
        """.trimIndent().replace('§', '$')

        private val SWITCH_ERRORS = listOf("Error", "Exception")

        private val START_SCRIPT = """
            o=§(am start-user -w "§1" 2>&1)
            case "§o" in
              *"nknown option"*) am start-user "§1" 2>&1 ;;
              *) echo "§o" ;;
            esac
        """.trimIndent().replace('§', '$')

        fun parseVerbose(output: String): List<ShellUser> = output.lineSequence().mapNotNull { line ->
            val (id, name, type) = VERBOSE.find(line.trim())?.destructured ?: return@mapNotNull null
            ShellUser(id.toInt(), name, typeOf(type))
        }.toList()

        fun parsePlain(output: String): List<ShellUser> = PLAIN.findAll(output).map {
            val id = it.groupValues[1].toInt()
            ShellUser(id, it.groupValues[2], if (id == 0) ProfileType.Owner else ProfileType.Unknown)
        }.toList()

        fun parseParents(output: String): Map<Int, Int> =
            PARENT.findAll(output).associate { it.groupValues[1].toInt() to it.groupValues[2].toInt() }

        fun typeOf(type: String): ProfileType = when (type) {
            "full.SYSTEM", "system.HEADLESS" -> ProfileType.Owner
            "full.SECONDARY" -> ProfileType.FullUser
            "profile.MANAGED" -> ProfileType.Managed
            "profile.CLONE" -> ProfileType.Clone
            else -> ProfileType.Other
        }

        fun parseState(text: String): ProfileState = when {
            text == "RUNNING_UNLOCKED" -> ProfileState.Unlocked
            text == "RUNNING_LOCKED" || text == "RUNNING_UNLOCKING" || text == "BOOTING" -> ProfileState.Locked
            text == "STOPPING" || text == "SHUTDOWN" || text.startsWith("User is not started") -> ProfileState.Stopped
            else -> ProfileState.Unknown
        }
    }
}
