package net.hlan.sushi

import java.util.Locale

/**
 * Safety classifier for shell commands.
 * 
 * Classifies commands into three categories:
 * - SAFE: Can be auto-executed (read-only operations)
 * - CONFIRM: Requires user confirmation (write operations, service restarts)
 * - BLOCKED: Never allowed (system shutdown, destructive operations)
 */
object CommandSafety {

    enum class SafetyLevel {
        SAFE,       // Auto-execute
        CONFIRM,    // Ask user first
        BLOCKED     // Never allow
    }

    // Shell interpreters are blocked as the target of a pipe or any chained segment because
    // piping arbitrary data into a shell (e.g. `curl … | bash`) is unrestricted code execution.
    private val shellInterpreters = setOf(
        "bash", "sh", "zsh", "fish", "ksh", "dash", "csh", "tcsh",
        "python", "python2", "python3", "perl", "ruby", "node", "nodejs"
    )

    // Redirections that cannot write a file: discarding a stream (`2>/dev/null`, `&>/dev/null`)
    // and duplicating a descriptor (`2>&1`). Removed before the checks below so that the `>` and
    // `&` in them are not mistaken for a file write or a background operator.
    private val harmlessRedirect = Regex("[0-9&]?>>?\\s*/dev/null(?![^\\s;|&)])|[0-9]?>&[0-9]")

    // Constructs the per-segment first-word check cannot see into: command substitution
    // (`$(…)`, backticks), process substitution (`<(…)`, `>(…)`) and writing to a file (`>`,
    // `>>`). `echo $(rm -r ~/x)` and `cat a > /etc/b` both start with a read-only command.
    private val opaqueConstruct = Regex("\\$\\(|`|<\\(|>")

    // `&&`, `||`, `;`, `|`, a lone `&` (background) and a newline all start a new command.
    private val segmentSeparator = Regex("&&|\\|\\||[;|&\\n]")

    private val whitespace = Regex("\\s+")

    private val findActions = setOf(
        "-exec", "-execdir", "-ok", "-okdir", "-delete",
        "-fprint", "-fprint0", "-fprintf", "-fls"
    )
    private val interfaceListingOptions = setOf("-a", "-s", "-v", "--help", "--version")

    // Commands whose arguments decide whether they only read; see isSafe.
    private val argumentInspected = setOf(
        "env", "find", "sort", "date", "hostname", "ip", "ifconfig", "iwconfig", "journalctl",
        "history"
    )
    private val shellQuoting = "'\"\\"
    private val shellExpansion = "\${"
    private val ipMutations = setOf(
        "add", "del", "delete", "set", "flush", "change", "replace", "append", "prepend",
        // `ip netns exec <ns> <command>` runs a command; `ip ... restore` loads saved state.
        "exec", "restore"
    )

    /**
     * Classify a command's safety level.
     *
     * Blocked patterns are matched against the full command string so that
     * multi-token patterns (e.g. the fork-bomb `:(){ :|:& };:`) remain
     * detectable even though they contain shell operators.
     *
     * After the blocked check the command is split on `;`, `&&`, `||`, `|`, a lone `&`
     * and newlines so that a safe-looking first segment cannot hide a non-safe second one
     * (e.g. `ls && apt-get install foo` → CONFIRM, not SAFE).
     * Any segment whose first word is a shell interpreter is BLOCKED regardless
     * of how it was reached (catches `curl … | bash` patterns).
     *
     * SAFE means auto-executed, so it is granted narrowly: a command that substitutes another
     * command's output, writes to a file, or passes a read-only tool an argument that makes it
     * run or change something (`find -delete`, `env <command>`, `ip link set …`) is CONFIRM.
     * The classification is a heuristic over the command text, not a shell parser — quoted
     * operators are treated as operators, which errs towards asking.
     *
     * @param command The shell command to classify
     * @return SafetyLevel indicating whether the command is safe, needs confirmation, or is blocked
     */
    fun classify(command: String): SafetyLevel {
        val normalized = command.trim().lowercase(Locale.ROOT)

        // Blocked check runs on the whole string first (highest priority).
        if (isBlocked(normalized)) return SafetyLevel.BLOCKED

        // Split on common shell operators and inspect each segment.
        val withoutHarmlessRedirects = harmlessRedirect.replace(normalized, " ")
        val segments = withoutHarmlessRedirects
            .split(segmentSeparator)
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        for (segment in segments) {
            // A segment that is itself blocked (catches e.g. `echo x; shutdown now`).
            if (isBlocked(segment)) return SafetyLevel.BLOCKED
            // Shell interpreter as pipe/chain target → unrestricted code execution.
            val firstWord = segment.split(Regex("\\s+")).firstOrNull() ?: continue
            if (firstWord in shellInterpreters) return SafetyLevel.BLOCKED
        }

        if (opaqueConstruct.containsMatchIn(withoutHarmlessRedirects)) return SafetyLevel.CONFIRM
        if (segments.any { !isSafe(it) }) return SafetyLevel.CONFIRM
        return SafetyLevel.SAFE
    }

    /**
     * Check if a command matches blocked patterns.
     * These commands are NEVER allowed by the app.
     */
    private fun isBlocked(command: String): Boolean {
        val blockedPatterns = listOf(
            // System shutdown/reboot
            "shutdown",
            "reboot",
            "poweroff",
            "halt",
            "init 0",
            "init 6",
            "systemctl reboot",
            "systemctl poweroff",
            "systemctl halt",
            
            // Dangerous file operations
            "rm -rf /",
            "rm -rf /*",
            "rm -r /",
            "rm --recursive /",
            
            // Disk operations
            "mkfs",
            "mkfs.",
            "dd if=/dev/",
            "dd if=/dev/zero",
            "dd if=/dev/random",
            "fdisk",
            "parted",
            "gdisk",
            
            // Boot/system critical
            "rm -rf /boot",
            "rm -rf /etc",
            "rm -rf /bin",
            "rm -rf /sbin",
            "rm -rf /lib",
            "rm -rf /usr",
            
            // Fork bombs and malicious patterns
            ":(){ :|:& };:",
            "while true; do; done",
            
            // Package manager destructive operations
            "apt-get autoremove --purge",
            "dnf autoremove",
            "yum autoremove"
        )

        // The shell removes quotes and backslashes before it runs a word, so `re'boot'` and
        // `shut\down` are the same commands as their plain spellings; match those too.
        val unquoted = command.filterNot { it == '\'' || it == '"' || it == '\\' }
        return blockedPatterns.any { pattern ->
            command.contains(pattern) || unquoted.contains(pattern)
        }
    }

    /**
     * Check if a command matches safe patterns.
     * These commands can be auto-executed without confirmation.
     */
    private fun isSafe(command: String): Boolean {
        // Extract the first word (command name)
        val firstWord = command.split(Regex("\\s+")).firstOrNull() ?: return false

        // Safe commands (read-only operations)
        val safeCommands = setOf(
            "ls", "ll", "dir",
            "pwd",
            "cat", "less", "more", "head", "tail",
            "grep", "egrep", "fgrep",
            "find",
            "which", "whereis", "whatis", "man",
            "echo",
            "date",
            "uptime",
            "whoami", "id",
            "hostname",
            "uname",
            "df", "du",
            "free",
            "top", "htop", "ps",
            "netstat", "ss", "ip",
            "ifconfig", "iwconfig",
            "ping", "traceroute",
            "nslookup", "dig", "host",
            "file",
            "stat",
            "wc",
            "sort", "uniq",
            "diff",
            "env", "printenv",
            "history"
        )

        // Arguments are inspected in the form the shell hands them to the command: without
        // quotes and backslashes, so `'-delete'` is read as `-delete`. An argument the shell
        // would expand first (`$name`, `{a,b}`) has no fixed form to inspect.
        val rawArgs = command.split(whitespace).drop(1)
        val args = rawArgs.map { arg -> arg.filterNot { it in shellQuoting } }
        if (runsUntilInterrupted(firstWord, args)) return false
        if (firstWord in argumentInspected && rawArgs.any { arg -> arg.any { it in shellExpansion } }) {
            return false
        }

        if (safeCommands.contains(firstWord)) {
            return !hasUnsafeArguments(firstWord, args)
        }
        val unquoted = (listOf(firstWord) + args).joinToString(" ")

        // Safe command patterns
        val safePatterns = listOf(
            // systemctl status (but not start/stop/restart)
            Regex("^systemctl\\s+status"),
            Regex("^systemctl\\s+list-units"),
            Regex("^systemctl\\s+is-active"),
            Regex("^systemctl\\s+is-enabled"),
            
            // journalctl (read logs; --vacuum-*, --rotate and --flush change the journal)
            Regex("^journalctl(?!.*\\s--(?:vacuum|rotate|flush))"),
            
            // Raspberry Pi monitoring commands
            Regex("^vcgencmd\\s+measure_temp"),
            Regex("^vcgencmd\\s+measure_volts"),
            Regex("^vcgencmd\\s+get_throttled"),
            Regex("^vcgencmd\\s+get_config(\\s+[a-zA-Z0-9_-]+)*$"),
            Regex("^vcgencmd\\s+get_mem"),
            Regex("^pinout"),
            Regex("^gpio\\s+readall"),
            Regex("^gpio\\s+read"),
            
            // Package manager queries (not install/remove)
            Regex("^apt\\s+list"),
            Regex("^apt\\s+search"),
            Regex("^apt\\s+show"),
            Regex("^apt-cache"),
            Regex("^dpkg\\s+-l"),
            Regex("^dpkg\\s+--list"),
            Regex("^rpm\\s+-q"),
            Regex("^yum\\s+list"),
            Regex("^dnf\\s+list"),
            
            // Docker read-only
            Regex("^docker\\s+ps"),
            Regex("^docker\\s+images"),
            Regex("^docker\\s+logs"),
            Regex("^docker\\s+inspect")
        )

        return safePatterns.any { pattern -> pattern.containsMatchIn(unquoted) }
    }

    /**
     * Whether [args] turn the otherwise read-only [command] into one that runs another command
     * or changes the system, so it must not be auto-executed.
     */
    private fun hasUnsafeArguments(command: String, args: List<String>): Boolean = when (command) {
        // `env FOO=1 some-command` runs some-command; only printing the environment is safe.
        "env" -> args.isNotEmpty()
        "find" -> args.any { it in findActions }
        // The command line is lower-cased before it gets here, so option letters are matched
        // without their case and a doubtful token counts as unsafe.
        // sort: -k and -t (and -T) take an operand, so what follows them in a token is not a
        // flag. -S does too, but it cannot be told from -s here and is left out.
        // --compress-program names a helper that sort runs. Long options may be abbreviated.
        "sort" -> args.any {
            hasShortOption(it, 'o', "kt") || isLongOption(it, "--output") ||
                isLongOption(it, "--compress-program")
        }
        // Bare `history` and `history 20` list. Every option either changes the history list or
        // file (-c, -d, -w, -a, -r, -n, -s) or expands its arguments (-p).
        "history" -> args.any { it.startsWith("-") }
        // date: -d, -f, -I and -r take an operand.
        "date" -> args.any { hasShortOption(it, 's', "dfir") || it.startsWith("--set") }
        // `hostname <name>` sets the name, as do -b/--boot and -F/--file, whether the file
        // operand of -F is attached (`-F/etc/hostname`) or its own argument. Lower-cased, an
        // attached -F reads as -f followed by something that is not a cluster of flags.
        "hostname" -> args.any {
            !it.startsWith("-") || hasShortOption(it, 'b') || hasAttachedOperand(it, 'f', "adfisyv") ||
                it == "--boot" || it.startsWith("--file")
        }
        // -b/-batch <file> runs every command in the file (-br is -brief and stays safe).
        "ip" -> args.any {
            it in ipMutations || (it.length >= 2 && ("-batch".startsWith(it) || "--batch".startsWith(it)))
        }
        // Beyond naming one interface, arguments configure it (`ifconfig eth0 down`), and so
        // does every option other than the ones that only choose what is listed.
        "ifconfig", "iwconfig" -> args.count { !it.startsWith("-") } > 1 ||
            args.any { it.startsWith("-") && it !in interfaceListingOptions }
        else -> false
    }

    /**
     * Whether [command] with [args] never exits on its own. Auto-execution runs on an exec
     * channel with nobody to press Ctrl-C, so such a command only blocks the conversation until
     * the timeout and then returns nothing: `tail -f`, `journalctl -f`, `docker logs -f`, `ping`
     * without a count, and `top` unless it is in batch mode with an iteration limit.
     */
    private fun runsUntilInterrupted(command: String, args: List<String>): Boolean = when (command) {
        "tail", "journalctl" -> args.any { it.startsWith("--follow") || isShortFlagWith(it, 'f') }
        "docker" -> args.firstOrNull() == "logs" &&
            args.any { it.startsWith("--follow") || isShortFlagWith(it, 'f') }
        "ping" -> args.none { it.startsWith("--count") || isShortFlagWith(it, 'c') }
        "top" -> !(args.any { isShortFlagWith(it, 'b') } && args.any { isShortFlagWith(it, 'n') })
        else -> false
    }

    /** `-f`, and clusters that include it such as `-xef` or `-fn20`; not `--long-options`. */
    private fun isShortFlagWith(arg: String, flag: Char): Boolean =
        arg.length >= 2 && arg[0] == '-' && arg[1] != '-' && flag in arg

    /**
     * Whether [arg] is a short-option token that sets [flag]: alone (`-o`), in a cluster (`-ro`)
     * or with its operand attached (`-oFILE`). Reading stops at the first of [operandFlags],
     * because the rest of the token is then that option's operand: `-t,o` is not `-o`.
     */
    private fun hasShortOption(arg: String, flag: Char, operandFlags: String = ""): Boolean {
        if (arg.length < 2 || arg[0] != '-' || arg[1] == '-') return false
        for (index in 1 until arg.length) {
            val c = arg[index]
            if (c == flag) return true
            if (c in operandFlags) return false
        }
        return false
    }

    /**
     * Whether [arg] is the long option [name], written in full or as a prefix of at least one
     * letter (`--out`), with or without an attached `=value`.
     */
    private fun isLongOption(arg: String, name: String): Boolean {
        val given = arg.substringBefore('=')
        return given.length >= 3 && given.startsWith("--") && name.startsWith(given)
    }

    /**
     * Whether [arg] is a short-option token in which [flag] is followed by text that is not
     * just more of the operand-less [otherFlags]: `-f/etc/hostname`, but not `-f` or `-fs`.
     */
    private fun hasAttachedOperand(arg: String, flag: Char, otherFlags: String): Boolean {
        if (arg.length < 3 || arg[0] != '-' || arg[1] == '-') return false
        val at = arg.indexOf(flag, 1)
        if (at < 0) return false
        return arg.substring(at + 1).any { it != flag && it !in otherFlags }
    }

    /**
     * Get a human-readable explanation of why a command was classified as it was.
     */
    fun explainClassification(command: String): String {
        val level = classify(command)
        return when (level) {
            SafetyLevel.SAFE -> "This is a safe read-only command that can be executed automatically."
            SafetyLevel.CONFIRM -> "This command may modify the system and requires your confirmation."
            SafetyLevel.BLOCKED -> "This command is blocked for safety. It could damage the system or cause data loss."
        }
    }
}
