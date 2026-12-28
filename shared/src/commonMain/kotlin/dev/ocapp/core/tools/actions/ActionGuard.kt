package dev.ocapp.core.tools.actions

/**
 * The small hard denylist for actions on the phone: things that would wreck the device, the app
 * or its keys. Everything else is allowed without asking. The bridge checks resolved paths again
 * (symlinks, ".."), so this is the first of two layers.
 */
object ActionGuard {
    private val bannedCommands = setOf("sudo", "su", "reboot", "shutdown", "poweroff", "halt", "init", "tsu")

    /** Paths no tool may touch: keys, the bridge's own token and the app's private data. */
    private val secretPath = Regex(
        """(^|/|\s|=|~)(\.ssh(/|$|\s)|\.env(\.\w+)?($|\s|/)|\.ocapp-bridge(/|$|\s)|\.gnupg(/|$|\s))|/data/(data|user/\d+)/dev\.ocapp""",
    )

    /** Recursive delete of a root-like target (root, home, the system, all shared storage, or the working directory itself). */
    private val wipe = Regex(
        "(^|[;&|`(]|\\s)rm\\s+(-[a-zA-Z-]*\\s+)*-[a-zA-Z]*[rR][a-zA-Z]*\\s+(-[a-zA-Z-]*\\s+)*" +
            "\"?(/|/\\*|~|~/|~/\\*|\\\$HOME|\\\$HOME/|\\\$HOME/\\*|/data|/system|/sdcard|/sdcard/|/sdcard/\\*|/storage(/emulated(/0)?)?/?|\\.|\\./|\\*|\\.\\*)\"?(\\s|$|[;&|)])",
    )
    private val deviceWrite = Regex("""(^|\s|[;&|])(dd\s[^;&|]*of=/dev/|mkfs(\.\w+)?\s|>\s*/dev/(block|sd|mmc))""")

    /** Why [argv] is refused, or null when it may run. Also scans the script given to sh -c / bash -c. */
    fun checkCommand(argv: List<String>): String? {
        if (argv.isEmpty()) return "Empty command"
        val prog = argv.first().substringAfterLast('/')
        if (prog in bannedCommands) return "Blocked: '$prog' isn't allowed (no root or power commands)"
        return checkText(argv.joinToString(" "))
    }

    private fun checkText(text: String): String? {
        val words = text.split(Regex("""[\s;&|()`]+""")).map { it.substringAfterLast('/') }
        words.firstOrNull { it in bannedCommands && it != "init" }?.let { return "Blocked: '$it' isn't allowed (no root or power commands)" }
        if (wipe.containsMatchIn(text)) return "Blocked: recursive delete of a top-level folder, your home or the working directory"
        if (deviceWrite.containsMatchIn(text)) return "Blocked: writing raw devices or formatting isn't allowed"
        if (secretPath.containsMatchIn(text)) return "Blocked: that touches keys or private app data (.ssh, .env, the bridge token, the app's own data)"
        return null
    }

    /** Why [path] may not be read or written, or null when it's fine. */
    fun checkPath(path: String): String? {
        val p = path.trim()
        if (p.isEmpty()) return "Empty path"
        if (secretPath.containsMatchIn(p)) return "Blocked: that path holds keys or private app data"
        return null
    }
}

/** Scrubs secrets from anything a command printed before the model or the database sees it. */
class Redactor(private val secrets: () -> List<String>) {
    private val assignment = Regex("""(?im)^([A-Z0-9_]*(KEY|TOKEN|SECRET|PASSWORD|PASSWD)[A-Z0-9_]*\s*[=:]\s*)(\S.*)$""")

    fun scrub(text: String): String {
        var out = assignment.replace(text) { it.groupValues[1] + "[hidden]" }
        for (s in secrets()) if (s.length >= 8) out = out.replace(s, "[hidden]")
        return out
    }
}
