package com.focus.app.device

import com.focus.app.domain.DebugLog
import com.focus.app.domain.ShizukuFailure

/**
 * The shell commands of the optional Shizuku backend (`pm suspend` / `pm unsuspend` and friends)
 * and the reading of their results. Plain Kotlin: [shell] carries the commands (the Shizuku user
 * service) and [packageSuspended] is the package manager's own answer, so it is covered by JVM tests.
 *
 * Every script must end with [END_MARKER]; anything else counts as a failed command. A state that
 * cannot be read is "unknown", which is never reported as blocked anew, nor as released.
 *
 * All methods block: call them off the main thread. They throw [ShellException].
 */
internal class ShizukuShell(
    private val shell: ShellTransport,
    /** The Android user fOCUS runs in. Every command acts on this user, never on another one. */
    private val userId: Int,
    private val packageSuspended: (String) -> Boolean?,
) {
    /** Packages `pm` confirmed suspended in this process, used only while their state cannot be read. */
    private val confirmedSuspended = HashSet<String>()

    /** Why the last command failed; null after one that worked. */
    @Volatile var lastFailure: ShizukuFailure? = null
        private set

    private fun note(text: String) = DebugLog.add("shizuku", text)

    /** Suspends or un-suspends [packages]. Returns those the system did not confirm in the wanted state. */
    fun setSuspended(packages: Set<String>, suspended: Boolean): Set<String> {
        val valid = packages.filter { PACKAGE_NAME.matches(it) }
        val invalid = packages - valid.toSet()
        if (valid.isEmpty()) return invalid
        val verb = if (suspended) "suspend" else "unsuspend"
        val script = "for p in \"\$@\"; do pm $verb --user $userId \"\$p\" 2>&1 </dev/null; done"
        val output = run(verb, script, valid, SUSPEND_TIMEOUT_SECONDS)
        val wanted = "new suspended state: $suspended"
        val said = output.lineSequence().map { it.trim() }
            .filter { it.startsWith("Package ") && it.endsWith(wanted) }
            .mapTo(HashSet()) { it.removePrefix("Package ").substringBefore(' ') }
        // The state itself decides. pm's English line counts only where the state cannot be read.
        val states = readStates(valid)
        val confirmed = valid.filterTo(HashSet()) { states[it] == suspended || (states[it] == null && it in said) }
        synchronized(confirmedSuspended) {
            if (suspended) confirmedSuspended += confirmed else confirmedSuspended -= confirmed
        }
        val unconfirmed = valid.filterNot { it in confirmed }
        note(
            "$verb: ${confirmed.size} of ${valid.size} confirmed" +
                (if (unconfirmed.isNotEmpty()) "; not confirmed (first 5): ${unconfirmed.take(5).joinToString()}" else ""),
        )
        return invalid + unconfirmed
    }

    /** Force-stops [packages] for [userId] with `am force-stop`. Best effort: nothing is reported back. */
    fun forceStop(packages: Set<String>) {
        val valid = packages.filter { PACKAGE_NAME.matches(it) }
        if (valid.isEmpty()) return
        run("stop", "for p in \"\$@\"; do am force-stop --user $userId \"\$p\" >/dev/null 2>&1 </dev/null; done", valid, STOP_TIMEOUT_SECONDS)
    }

    /** Removes a system app for [userId], or brings it back. The caller reads the result back. */
    fun systemPackage(name: String, restore: Boolean) {
        require(PACKAGE_NAME.matches(name))
        val verb = if (restore) "cmd package install-existing --user $userId" else "pm uninstall --user $userId"
        run("package", "$verb \"$1\" 2>&1", listOf(name), BLOCK_TIMEOUT_SECONDS)
    }

    /** Process ids of [packages], including their `package:name` processes. */
    fun processIds(packages: Set<String>): Map<String, Set<Int>> {
        val lines = run("ps", "ps -A -o PID,NAME 2>/dev/null", emptyList(), VERIFY_TIMEOUT_SECONDS)
            .lines().map { it.trim() }
        // Without the header the listing failed, and "no process" must not be guessed from that.
        if (lines.none { it.startsWith("PID") }) {
            throw ShellException(ShizukuFailure.CommandFailed, "process list cannot be read")
        }
        val result = packages.associateWith { HashSet<Int>() }
        for (line in lines) {
            val pid = line.substringBefore(' ').toIntOrNull() ?: continue
            result[line.substringAfter(' ').trim().substringBefore(':')]?.add(pid)
        }
        return result
    }

    /** The subset of [packages] that is confirmed suspended for [userId]. */
    fun suspendedAmong(packages: Set<String>): Set<String> {
        val valid = packages.filter { PACKAGE_NAME.matches(it) }
        val states = readStates(valid)
        return synchronized(confirmedSuspended) {
            valid.filterTo(HashSet()) { states[it] == true || (states[it] == null && it in confirmedSuspended) }
        }
    }

    /** The subset of [packages] not confirmed free: suspended, or unreadable. */
    fun notConfirmedReleased(packages: Set<String>): Set<String> {
        val valid = packages.filter { PACKAGE_NAME.matches(it) }
        val states = readStates(valid)
        return valid.filterTo(HashSet()) { states[it] != false }
    }

    /** true / false, or null when unknown. An uninstalled package is not suspended. */
    private fun readStates(packages: List<String>): Map<String, Boolean?> {
        val states = HashMap<String, Boolean?>()
        for (name in packages) states[name] = packageSuspended(name)
        val unseen = packages.filter { states[it] == null }
        if (unseen.isNotEmpty()) {
            val output = run("verify", VERIFY_SCRIPT, unseen, VERIFY_TIMEOUT_SECONDS)
            for (line in output.lineSequence()) {
                val parts = line.trim().split(' ')
                if (parts.size != 2 || parts[0] !in unseen) continue
                states[parts[0]] = when (parts[1]) {
                    "suspended=true" -> true
                    "suspended=false", "absent" -> false
                    else -> null
                }
            }
        }
        synchronized(confirmedSuspended) {
            states.forEach { (name, state) ->
                if (state == true) confirmedSuspended += name else if (state == false) confirmedSuspended -= name
            }
        }
        return states
    }

    /**
     * Sets the `no_uninstall_apps` (no uninstalling) and `no_control_apps` (no force stop, no clearing data,
     * no disabling from Settings) user restrictions with `pm set-user-restriction`.
     * Blocking counts only if BOTH commands succeeded and `dumpsys user` lists BOTH restrictions on [userId],
     * so a silent failure of one of them is never reported as protection.
     * Un-blocking counts if both commands succeeded or neither restriction is listed (nothing to undo).
     */
    fun setUninstallBlocked(blocked: Boolean, keys: Set<String> = PROTECTION_KEYS): Boolean {
        if (keys.isEmpty()) return true
        val value = if (blocked) "1" else "0"
        // Keys are the two constants above, never outside input.
        val script = keys.joinToString("") { key ->
            val tag = if (key == "no_uninstall_apps") "uninstall" else "control"
            "pm set-user-restriction --user $userId $key $value >/dev/null 2>&1; echo \"$tag=\$?\"; "
        } +
            RESTRICTION_LISTING_SCRIPT
        val output = run("uninstall-block", script, emptyList(), BLOCK_TIMEOUT_SECONDS)
        val lines = output.lines().map { it.trim() }
        val listed = ownRestrictions(output)
        val listingRead = listed != null
        val uninstallOk = "no_uninstall_apps" !in keys || "uninstall=0" in lines
        val controlOk = "no_control_apps" !in keys || "control=0" in lines
        val uninstallListed = listed?.contains("no_uninstall_apps") == true
        val controlListed = listed?.contains("no_control_apps") == true
        note(
            "protection ${if (blocked) "on" else "off"}: no_uninstall_apps ok=$uninstallOk listed=$uninstallListed; " +
                "no_control_apps ok=$controlOk listed=$controlListed",
        )
        return if (blocked) {
            uninstallOk && uninstallListed && controlOk && controlListed
        } else {
            (uninstallOk && controlOk) || (listingRead && !uninstallListed && !controlListed)
        }
    }

    /** Which protection restrictions are set on [userId] now. Throws if the listing cannot be read. */
    fun listedRestrictions(): Set<String> =
        ownRestrictions(run("protection-baseline", RESTRICTION_LISTING_SCRIPT, emptyList(), BLOCK_TIMEOUT_SECONDS))
            ?: throw ShellException(ShizukuFailure.CommandFailed, "user restrictions cannot be read")

    /** Whether the system lists BOTH protection restrictions right now; null when that cannot be read. */
    fun uninstallBlockListed(): Boolean? =
        ownRestrictions(run("protection-check", RESTRICTION_LISTING_SCRIPT, emptyList(), BLOCK_TIMEOUT_SECONDS))
            ?.containsAll(PROTECTION_KEYS)

    /**
     * The protection restrictions in the `Restrictions:` section of [userId]'s own block of `dumpsys user`,
     * which is what `pm set-user-restriction` changes. Other users, device policy and guest sections do not
     * count. Null when the block or the section is not there, so "absent" is never guessed.
     */
    private fun ownRestrictions(dump: String): Set<String>? {
        fun indent(line: String) = line.length - line.trimStart().length
        val lines = dump.lines()
        val start = lines.indexOfFirst { it.trimStart().startsWith("UserInfo{$userId:") }
        if (start < 0) return null
        val user = lines.drop(start + 1).takeWhile { it.isBlank() || indent(it) > indent(lines[start]) }
        val title = user.indexOfFirst { it.trim() == "Restrictions:" }
        if (title < 0) return null
        return user.drop(title + 1)
            .takeWhile { indent(it) > indent(user[title]) }
            .map { it.trim() }
            .filterTo(HashSet()) { it in PROTECTION_KEYS }
    }

    /**
     * Starts a detached shell timer that un-suspends [packages] by itself after [remainingSeconds].
     *
     * The timer is a plain shell script running as the shell user (started through Shizuku with
     * `setsid nohup`), so it does not depend on fOCUS or on Shizuku staying installed or running.
     * It counts against `/proc/uptime` (the boot clock, which keeps counting in deep sleep), so a
     * changed wall clock or time zone cannot shorten it. A reboot ends it (the shell has no
     * boot hook); suspensions made with `pm suspend` survive a reboot, see README.
     *
     * Replaces any timer that is already running. True only if the script is confirmed alive.
     * [restrictions] are the user restrictions fOCUS itself set; the timer lifts them at expiry too.
     */
    fun startUnblockTimer(packages: Set<String>, remainingSeconds: Long, restrictions: Set<String> = emptySet()): Boolean {
        val valid = packages.filter { PACKAGE_NAME.matches(it) }
        if (valid.isEmpty() || remainingSeconds <= 0L) return false
        val keys = restrictions.filter { it in PROTECTION_KEYS }.joinToString(",").ifEmpty { "-" }
        val output = run("timer-start", timerScript(TIMER_START_SCRIPT), listOf(remainingSeconds.toString(), keys, userId.toString()) + valid, TIMER_TIMEOUT_SECONDS)
        val started = output.lineSequence().any { it.trim() == "started" }
        note("timer start: ${valid.size} apps, ${remainingSeconds}s, confirmed=$started")
        return started
    }

    /** Stops the shell timer and removes its files. True when no timer is left (also when none was running). */
    fun cancelUnblockTimer(): Boolean {
        val output = run("timer-cancel", timerScript(TIMER_CANCEL_SCRIPT), emptyList(), TIMER_TIMEOUT_SECONDS)
        val cancelled = output.lineSequence().any { it.trim() == "cancelled" }
        note("timer cancel: confirmed=$cancelled")
        return cancelled
    }

    /** Whether the shell timer is alive right now; null when the answer cannot be understood. */
    fun unblockTimerRunning(): Boolean? {
        val lines = run("timer-check", timerScript(TIMER_CHECK_SCRIPT), emptyList(), TIMER_TIMEOUT_SECONDS).lines().map { it.trim() }
        return when {
            "running" in lines -> true
            "stopped" in lines -> false
            else -> null
        }
    }

    /** The shell user is shared by all Android users, so each one needs its own timer directory. */
    private fun timerScript(text: String): String {
        val script = shellScript(text)
        return if (userId == 0) script else script.replace(TIMER_DIR, "${TIMER_DIR}_$userId")
    }

    private fun run(label: String, script: String, args: List<String>, timeoutSeconds: Long): String {
        val started = System.nanoTime()
        fun elapsedMillis(): Long = (System.nanoTime() - started) / 1_000_000
        note("$label: start, ${args.size} args, limit ${timeoutSeconds}s")
        try {
            val output = shell.run(listOf("sh", "-c", "$script\necho $END_MARKER", "sh") + args, timeoutSeconds)
            if (output.lineSequence().none { it.trim() == END_MARKER }) {
                throw ShellException(ShizukuFailure.CommandFailed, "incomplete or rejected: ${output.trim().take(120)}")
            }
            lastFailure = null
            note("$label: finished in ${elapsedMillis()} ms")
            return output
        } catch (e: ShellException) {
            lastFailure = e.failure
            note("$label: ${e.failure} after ${elapsedMillis()} ms: ${e.message}")
            throw e
        }
    }

    companion object {
        val PROTECTION_KEYS = setOf("no_uninstall_apps", "no_control_apps")
        const val END_MARKER = "focus-end"
        const val STOP_TIMEOUT_SECONDS = 30L
        const val SUSPEND_TIMEOUT_SECONDS = 120L
        const val VERIFY_TIMEOUT_SECONDS = 60L
        const val BLOCK_TIMEOUT_SECONDS = 30L
        const val TIMER_TIMEOUT_SECONDS = 20L

        /** Prints `<package> suspended=true|false`, `<package> absent` or `<package> unknown`. */
        const val VERIFY_SCRIPT = "for p in \"\$@\"; do " +
            "d=\$(dumpsys package \"\$p\" 2>/dev/null </dev/null); " +
            "if echo \"\$d\" | grep -q 'Unable to find package'; then echo \"\$p absent\"; " +
            "else o=\$(echo \"\$d\" | grep -o 'suspended=[a-z]*' | head -n 1); echo \"\$p \${o:-unknown}\"; fi; done"

        /** The whole user list; [ownRestrictions] picks this user's part out of it. */
        const val RESTRICTION_LISTING_SCRIPT = "dumpsys user 2>/dev/null </dev/null"

        /** Where the shell timer keeps its files (end, pkgs, pid, run.sh). The shell user can write here. */
        const val TIMER_DIR = "/data/local/tmp/focus_timer"

        /**
         * The scripts below are written with `§` where the shell needs a dollar sign, so Kotlin does not
         * treat it as a string template; [shellScript] swaps it back. `$TIMER_DIR` is a Kotlin template.
         */
        fun shellScript(text: String): String = text.trimIndent().replace('§', '$')

        /**
         * args: seconds, restriction keys (comma separated, or `-`), user id, then package names. Prints `started`
         * once the background script is alive. Each start writes a new token; an older script that is
         * still around sees it and exits without doing anything.
         */
        val TIMER_START_SCRIPT = """
            D=$TIMER_DIR
            S="§1"
            K="§2"
            U="§3"
            shift 3
            mkdir -p "§D" || { echo mkdirfailed; exit 1; }
            P=§(cat "§D/pid" 2>/dev/null)
            if [ -n "§P" ] && tr '\0' ' ' 2>/dev/null < /proc/§P/cmdline | grep -q focus_timer; then kill "§P" 2>/dev/null; fi
            rm -f "§D/pid" "§D/left"
            NOW=§(cut -d. -f1 /proc/uptime)
            T="§(cut -d' ' -f1 /proc/uptime)-§§"
            echo "§T" > "§D/token"
            echo §((NOW + S)) > "§D/end"
            : > "§D/keys"
            [ "§K" = "-" ] || echo "§K" | tr ',' ' ' > "§D/keys"
            : > "§D/pkgs"
            for p in "§@"; do echo "§p" >> "§D/pkgs"; done
            cat > "§D/run.sh" <<'EOF'
            D="§1"
            T="§2"
            U="§3"
            echo §§ > "§D/pid"
            mine() { [ "§(cat "§D/token" 2>/dev/null)" = "§T" ]; }
            while :; do
              mine && [ -f "§D/end" ] || exit 0
              END=§(cat "§D/end")
              NOW=§(cut -d. -f1 /proc/uptime)
              [ "§NOW" -ge "§END" ] && break
              LEFT=§((END - NOW))
              [ "§LEFT" -gt 20 ] && LEFT=20
              sleep "§LEFT"
            done
            TRY=0
            while [ "§TRY" -lt 5 ] && mine; do
              : > "§D/left"
              while read -r p; do
                [ -n "§p" ] || continue
                out=§(pm unsuspend --user "§U" "§p" 2>&1 </dev/null)
                now=§(dumpsys package "§p" 2>/dev/null </dev/null | grep -o 'suspended=[a-z]*' | head -n 1)
                case "§now" in
                  suspended=false) ;;
                  suspended=true) echo "§p" >> "§D/left" ;;
                  *) case "§out" in *"new suspended state: false"*) ;; *) echo "§p" >> "§D/left" ;; esac ;;
                esac
              done < "§D/pkgs"
              FAILED=0
              for k in §(cat "§D/keys" 2>/dev/null); do
                pm set-user-restriction --user "§U" "§k" 0 >/dev/null 2>&1 </dev/null || FAILED=1
              done
              [ -s "§D/left" ] || [ "§FAILED" = 1 ] || break
              mv "§D/left" "§D/pkgs"
              TRY=§((TRY + 1))
              sleep 5
            done
            mine && rm -f "§D/end" "§D/pid" "§D/pkgs" "§D/left" "§D/keys" "§D/token"
            EOF
            setsid nohup sh "§D/run.sh" "§D" "§T" "§U" </dev/null >/dev/null 2>&1 &
            I=0
            R=notstarted
            while [ "§I" -lt 6 ]; do
              sleep 0.5
              P=§(cat "§D/pid" 2>/dev/null)
              if [ -n "§P" ] && kill -0 "§P" 2>/dev/null; then R=started; break; fi
              I=§((I + 1))
            done
            echo "§R"
        """

        /**
         * Removes the end and token files first (the script exits on its own without them), then kills it.
         * Prints `cancelled`, or `stillrunning` when the process is still there afterwards.
         */
        val TIMER_CANCEL_SCRIPT = """
            D=$TIMER_DIR
            rm -f "§D/end" "§D/token"
            P=§(cat "§D/pid" 2>/dev/null)
            alive() { [ -n "§P" ] && tr '\0' ' ' 2>/dev/null < /proc/§P/cmdline | grep -q focus_timer; }
            if alive; then kill "§P" 2>/dev/null; sleep 1; fi
            if alive; then echo stillrunning; else rm -f "§D/pid" "§D/pkgs" "§D/left" "§D/keys"; echo cancelled; fi
        """

        val TIMER_CHECK_SCRIPT = """
            D=$TIMER_DIR
            P=§(cat "§D/pid" 2>/dev/null)
            if [ -f "§D/end" ] && [ -n "§P" ] && kill -0 "§P" 2>/dev/null; then echo running; else echo stopped; fi
        """
        val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")
    }
}
