package net.hlan.sushi

/**
 * Keeps secrets in the command history out of a cloud prompt.
 *
 * Regexes for known token shapes cannot make arbitrary output safe — `DATABASE_URL=…` or an AWS
 * secret key has no reliable prefix — so the rule is **fail-closed on the source, best-effort on
 * the rest**:
 * 1. [readsSecretSource] names the commands whose output is never sent: the ones that read a
 *    source that exists to hold secrets (`env`, `cat .env`, `kubectl get secret` …). Their
 *    output is replaced whole by [WITHHELD_OUTPUT].
 * 2. [redact] replaces the secret shapes that can be recognised (`AKIA…`, `ghp_…`, `Bearer …`,
 *    `password=…`, PEM blocks) in everything else, the command line included.
 *
 * Step 2 is best effort and says so: a secret with no recognisable shape, printed by a command
 * that step 1 does not know, passes through.
 *
 * Kept free of Android dependencies so it is unit-tested against fixtures directly.
 */
object SecretRedactor {

    /** Stands in the prompt for the output of a command [readsSecretSource] matched. */
    const val WITHHELD_OUTPUT = "[output withheld: may contain secrets]"

    /** Stands in for one secret [redact] recognised. */
    const val REDACTED = "[redacted]"

    /**
     * Whether [command] reads a source that exists to hold secrets, so that its output must not
     * leave the device however harmless it looks.
     *
     * Deliberately wide. The command is split into words on whitespace, quotes and shell
     * operators, and a secret-bearing word *anywhere* matches — `sudo sh -c 'cat .env'`,
     * `ssh -i ~/.ssh/id_ed25519 host uptime` and `grep token app.log` all do — because telling a
     * word that is read from one that is merely mentioned would take a shell parser, and a
     * withheld `uptime` costs the model one re-run while a leaked `.env` cannot be taken back.
     */
    fun readsSecretSource(command: String): Boolean {
        val segments = command.split(SEGMENT_SEPARATOR).map { segment ->
            segment.split(WORD_SEPARATOR).filter { it.isNotEmpty() }
        }
        return segments.any { words ->
            val lowered = words.map { it.lowercase() }
            dumpsShellVariables(lowered) ||
                readsShellHistory(lowered) ||
                // `sh -c 'export -p'`, `bash -lc set`: what follows `-c` is a command of its own.
                lowered.indices.any { index ->
                    SHELL_COMMAND_FLAG.matches(lowered[index]) && dumpsShellVariables(lowered.drop(index + 1))
                } ||
                lowered.any { isSecretWord(it) } ||
                runsSecretSubcommand(lowered)
        }
    }

    /**
     * Whether a program in [words] is followed, anywhere later in the same command, by one of
     * its secret-bearing subcommands — later rather than next, so global options in between
     * (`docker --context prod inspect web`) do not hide it. The program is compared by
     * basename, so `/usr/bin/aws configure` is `aws configure`.
     */
    private fun runsSecretSubcommand(words: List<String>): Boolean =
        words.withIndex().any { (index, word) ->
            val subcommands = SECRET_SUBCOMMANDS[word.substringAfterLast('/')] ?: return@any false
            words.drop(index + 1).any { it in subcommands }
        }

    /**
     * Replace the secrets in [text] that have a recognisable shape with [REDACTED], keeping the
     * name they were assigned to so the line still reads (`DB_PASSWORD=[redacted]`).
     *
     * Idempotent, and safe on text cut off mid-secret: a PEM block with no `END` line is
     * redacted to the end of the text.
     */
    fun redact(text: String): String {
        if (text.isBlank()) return text
        return REPLACEMENTS.fold(text) { current, (pattern, replacement) ->
            pattern.replace(current, replacement)
        }
    }

    /**
     * `set`, `export`, `declare` and `typeset` print every shell variable when given no name to
     * assign — bare, or with only option flags (`export -p`, `declare -x`). Unlike the other
     * rules this one needs the word in command position ([words] are lowercased): `set -e` before a script and
     * `export PATH=…` are everywhere and print nothing.
     */
    private fun dumpsShellVariables(words: List<String>): Boolean {
        val commandWords = words.dropWhile { word ->
            word in COMMAND_PREFIXES || word.startsWith("-") || ASSIGNMENT.matches(word)
        }
        val program = commandWords.firstOrNull() ?: return false
        val arguments = commandWords.drop(1)
        return when (program) {
            "set" -> arguments.isEmpty()
            "export", "declare", "typeset" -> arguments.all { it.startsWith("-") }
            else -> false
        }
    }

    /**
     * Whether [words] name the shell's own history (`history`, `fc`). The word anywhere is
     * enough — behind `sudo -u alice`, inside `sh -c '…'`, after `ssh host` — because finding
     * the command position would take parsing every wrapper's options. The exception is a
     * program in command position that has a `history` subcommand of its own
     * (`kubectl rollout history`), unless it is also told to run a command (`kubectl exec`).
     */
    private fun readsShellHistory(words: List<String>): Boolean =
        words.any { it in HISTORY_BUILTINS } && !(
            words.firstOrNull()?.substringAfterLast('/') in HISTORY_SUBCOMMAND_PROGRAMS &&
                // `kubectl exec web -- history` runs a shell's history after all.
                words.none { it in RUNS_A_COMMAND }
            )

    private fun isSecretWord(word: String): Boolean {
        // `--from-file=./prod.env` and `FOO=$(cat .env)` carry the path after the `=`.
        val candidates = listOf(word, word.substringAfterLast('=')).distinct()
        return candidates.any { candidate ->
            val name = candidate.trimEnd('/').substringAfterLast('/')
            name in SECRET_PROGRAMS ||
                name in SECRET_FILE_NAMES ||
                SECRET_NAME_PARTS.any { it in candidate } ||
                SECRET_PATH_PARTS.any { it in candidate } ||
                // By path component, so the directory itself (`tar cf - ~/.aws`) matches too.
                candidate.split('/').any { it in SECRET_DIRECTORIES } ||
                SECRET_SUFFIXES.any { name.endsWith(it) } ||
                ".env" in name ||
                (name.startsWith("id_") && !name.endsWith(".pub")) ||
                name.endsWith("_history")
        }
    }

    /** `|`, `;`, `&`, newlines, subshells and backticks each start a new command. */
    private val SEGMENT_SEPARATOR = Regex("""[|;&\n`()]+""")

    /** Quotes and redirections separate words too, so `"cat .env"` and `<.env` are seen. */
    private val WORD_SEPARATOR = Regex("""[\s"'<>{}$]+""")

    private val SHELL_COMMAND_FLAG = Regex("""-[a-z]*c""")

    private val ASSIGNMENT = Regex("""[A-Za-z_][A-Za-z0-9_]*=.*""")

    /** The shell's own history: every command typed, inline passwords and tokens included. */
    private val HISTORY_BUILTINS = setOf("history", "fc")

    /** Programs whose `history` subcommand is about something other than typed commands. */
    /** Subcommands and separators after which a program runs a command given to it. */
    private val RUNS_A_COMMAND = setOf("exec", "run", "debug", "--")

    private val HISTORY_SUBCOMMAND_PROGRAMS = setOf("kubectl", "helm", "dnf", "yum", "zpool")

    /** Words that may stand before the program without being it. */
    private val COMMAND_PREFIXES = setOf("sudo", "doas", "nohup", "time", "command", "builtin", "exec")

    /** Programs whose whole purpose is to print secrets or the environment that holds them. */
    private val SECRET_PROGRAMS = setOf(
        "env", "printenv", "vault", "pass", "gopass", "secret-tool", "keyctl"
    )

    /** Program to the subcommands of it whose output carries credentials. */
    private val SECRET_SUBCOMMANDS = mapOf(
        "aws" to setOf("configure"),
        "docker" to setOf("inspect", "config"),
        "podman" to setOf("inspect"),
        "docker-compose" to setOf("config"),
        "gcloud" to setOf("auth"),
        "gh" to setOf("auth"),
        "git" to setOf("credential"),
        "systemctl" to setOf("show"),
        "op" to setOf("read", "item"),
        "bw" to setOf("get", "list")
    )

    private val SECRET_FILE_NAMES = setOf(
        "shadow", "gshadow", "shadow-", "gshadow-", "environ",
        ".netrc", ".pgpass", ".my.cnf", ".npmrc", ".pypirc", ".htpasswd", "htpasswd",
        ".git-credentials", "wp-config.php", "kubeconfig", "master.key"
    )

    private val SECRET_NAME_PARTS = listOf(
        "secret", "credential", "token", "password", "apikey", "api_key", "api-key",
        "private_key", "private-key", "privatekey"
    )

    private val SECRET_DIRECTORIES = setOf(".ssh", ".aws", ".gnupg", ".kube")

    private val SECRET_PATH_PARTS = listOf(
        ".config/gcloud", ".docker/config.json",
        "/etc/ssl/private", "/run/secrets"
    )

    private val SECRET_SUFFIXES = listOf(
        ".env", ".pem", ".key", ".p12", ".pfx", ".jks", ".keystore", ".kdbx", ".ovpn", ".tfstate", ".tfvars"
    )

    /** A name that says its value is a secret, as it appears left of `=` or `:`. */
    private const val SECRET_KEY =
        """[A-Za-z0-9_.-]*(?:password|passwd|passphrase|secret|token|api[_-]?key|access[_-]?key|private[_-]?key|credential)[A-Za-z0-9_.-]*"""

    /** A value: quoted — a backslash-escaped quote does not end it — or up to the next whitespace. */
    private const val VALUE = """(?:"(?:[^"\\\n]|\\.)*"|'(?:[^'\\\n]|\\.)*'|[^\s"',;]+)"""

    private val REPLACEMENTS: List<Pair<Regex, String>> = listOf(
        // PEM private key, complete or cut off by the output summary.
        Regex("""-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\s\S]*?(?:-----END [A-Z0-9 ]*PRIVATE KEY-----|\z)""") to
            REDACTED,
        // user:password@ in a URL — keep the scheme and user, they say what was connected to.
        Regex("""\b([a-zA-Z][a-zA-Z0-9+.-]*://[^\s/:@]*):[^\s/@]+@""") to "$1:$REDACTED@",
        // Token shapes with a fixed prefix.
        Regex("""\b(?:AKIA|ASIA)[0-9A-Z]{16}\b""") to REDACTED,
        Regex("""\bgh[pousr]_[A-Za-z0-9]{20,}""") to REDACTED,
        Regex("""\bgithub_pat_[A-Za-z0-9_]{20,}""") to REDACTED,
        Regex("""\bglpat-[A-Za-z0-9_-]{16,}""") to REDACTED,
        Regex("""\bsk-[A-Za-z0-9_-]{20,}""") to REDACTED,
        Regex("""\bAIza[0-9A-Za-z_-]{35,}""") to REDACTED,
        Regex("""\bxox[abeoprs]-[A-Za-z0-9-]{10,}""") to REDACTED,
        Regex("""\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}""") to REDACTED,
        // Authorization headers.
        Regex("""(?i)\b(authorization\s*[:=]\s*(?:[a-z]+\s+)?)[^\s"']+""") to "$1$REDACTED",
        Regex("""(?i)\b(bearer\s+)[A-Za-z0-9._~+/=-]{16,}""") to "$1$REDACTED",
        // NAME=value, NAME: value, "name": "value" where the name says it is a secret.
        Regex("""(?i)($SECRET_KEY["']?\s*[=:]\s*)(?!\[redacted])$VALUE""") to "$1$REDACTED",
        // --password value, --token=value.
        Regex(
            """(?i)(--?(?:password|passwd|passphrase|pass|token|secret|api-?key|access-key)(?:=|\s+))(?!\[redacted])$VALUE"""
        ) to "$1$REDACTED",
        // Client flags that take the password inline.
        Regex("""\b(sshpass\s+-p\s*)(?!\[redacted])$VALUE""") to "$1$REDACTED",
        Regex("""\b((?:mysql|mysqldump|mysqladmin|mariadb)\b[^|;&\n]*?\s-p)(?!\[redacted])[^\s-][^\s]*""") to
            "$1$REDACTED",
        Regex("""\b((?:curl|wget)\b[^|;&\n]*?\s(?:-u|--user)\s+[^\s:]+:)(?!\[redacted])[^\s]+""") to
            "$1$REDACTED"
    )
}
