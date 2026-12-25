package net.hlan.sushi

data class PlayRunResult(
    val success: Boolean,
    val message: String,
    val outputLines: List<String> = emptyList(),
    val renderedCommand: String = "",
    /** Exit status of the rendered command, or null when it never produced one (timeout). */
    val exitStatus: Int? = null,
    /**
     * Whether [renderedCommand] has the value of a `secret` parameter substituted into it — the
     * managed "change user password" play renders the typed password straight into
     * `echo user:pass | sudo chpasswd`, for example.
     *
     * Such a command must not be persisted or shown outside the run that produced it: the
     * command history is an unencrypted local database whose entries are searchable, copyable
     * to the clipboard, and re-runnable. Callers record a run only when this is false.
     */
    val carriesSecretValues: Boolean = false,
    /**
     * Whether the rendered command actually reached a shell — see [SshCommandResult.dispatched].
     * False when the play was rejected before execution, or the backend could not start it at
     * all; callers must not record such a run as a command that ran.
     */
    val dispatched: Boolean = false,
    /**
     * Whether the command was typed into the live terminal session — an interactive Play — rather
     * than run on an exec channel. Its output is the terminal's output, so [outputLines] is empty
     * and [exitStatus] null, and [success] says only that it was sent.
     */
    val sentToTerminal: Boolean = false
) {
    /**
     * Whether this run belongs in the command history: a command that reached a shell, carries
     * no secret, and was not typed into the terminal. An interactive Play is left out for the
     * reason the terminal's own keystrokes are — and because what it starts may print a
     * credential, as an agent's pairing link is.
     */
    val isRecordable: Boolean
        get() = renderedCommand.isNotBlank() && dispatched && !carriesSecretValues && !sentToTerminal
}

object PlayRunner {
    private val placeholderRegex = Regex("\\{\\{\\s*([A-Za-z0-9_]+)\\s*\\}\\}")

    /**
     * Execute [play] against [backend].
     *
     * The backend is provided by the caller; PlayRunner does not create or own the connection.
     * For SSH hosts the caller passes a connected [SshClient]; for LOCAL hosts a
     * [LocalShellBackend]. Each case uses [TerminalBackend.execCommand] which runs the
     * rendered script in an isolated channel/subprocess so the interactive PTY session is
     * not affected.
     *
     * An [interactive][Play.interactive] Play is the exception: its rendered script is typed
     * into [backend]'s PTY with [TerminalBackend.sendCommand], so the caller passes the live
     * terminal session. [timeoutSec] and [onLine] do not apply to it.
     *
     * @param play The play to execute.
     * @param backend A [TerminalBackend] that has been connected (or can exec without connecting,
     *   as [LocalShellBackend] does via ProcessBuilder).
     * @param values Parameter values keyed by [PlayParameter.key].
     * @param timeoutSec Maximum seconds to wait for the script to finish.
     * @param onLine Called for each line of script output (delivered after completion).
     */
    fun execute(
        play: Play,
        backend: TerminalBackend,
        values: Map<String, String>,
        timeoutSec: Long = 30,
        onLine: (String) -> Unit
    ): PlayRunResult {
        val parameters = PlayParameters.decode(play.parametersJson).ifEmpty {
            PlayParameters.inferFromTemplate(play.scriptTemplate)
        }

        // Resolve effective values: caller-supplied → parameter default → empty.
        // Required parameters with no value (and no default) are rejected before execution.
        val effectiveValues = parameters.associate { parameter ->
            val supplied = values[parameter.key].orEmpty()
            val effective = supplied.ifBlank { parameter.default.orEmpty() }
            parameter.key to effective
        }

        parameters.forEach { parameter ->
            if (parameter.required && effectiveValues[parameter.key].isNullOrBlank()) {
                return PlayRunResult(false, "Missing required value: ${parameter.label}")
            }
        }

        val rendered = renderTemplate(play.scriptTemplate, effectiveValues)
        if (rendered.isBlank()) {
            return PlayRunResult(false, "Rendered command is empty")
        }

        val carriesSecretValues = carriesSecretValues(parameters, effectiveValues)

        if (play.interactive) {
            val sent = backend.sendCommand(rendered)
            return PlayRunResult(
                success = sent.success,
                message = if (sent.success) "Sent to terminal" else sent.message.ifBlank { "Play failed" },
                renderedCommand = rendered,
                carriesSecretValues = carriesSecretValues,
                dispatched = sent.success && sent.dispatched,
                sentToTerminal = true
            )
        }

        val result = backend.execCommand(rendered, timeoutSec * 1_000L)
        val lines = result.message.lines().filter { it.isNotEmpty() }
        lines.forEach { onLine(it) }

        return if (result.success) {
            PlayRunResult(
                true,
                "Play completed",
                outputLines = lines,
                renderedCommand = rendered,
                exitStatus = result.exitStatus,
                carriesSecretValues = carriesSecretValues,
                dispatched = result.dispatched
            )
        } else {
            PlayRunResult(
                false,
                result.message.ifBlank { "Play failed" },
                outputLines = lines,
                renderedCommand = rendered,
                exitStatus = result.exitStatus,
                carriesSecretValues = carriesSecretValues,
                dispatched = result.dispatched
            )
        }
    }

    /**
     * Whether rendering [parameters] with [effectiveValues] substitutes a secret into the
     * command — the test for [PlayRunResult.carriesSecretValues].
     *
     * Empty, not blank: [ShellUtils.shellQuote] renders a whitespace-only value as `' '`, so the
     * secret does reach the command and must not reach the history. Only a secret with nothing
     * at all to substitute leaves the command free of it. (A *required* whitespace-only secret is
     * rejected before execution by the blank check above; an optional one is not.)
     */
    internal fun carriesSecretValues(
        parameters: List<PlayParameter>,
        effectiveValues: Map<String, String>
    ): Boolean = parameters.any { parameter ->
        parameter.secret && !effectiveValues[parameter.key].isNullOrEmpty()
    }

    private fun renderTemplate(template: String, values: Map<String, String>): String {
        return placeholderRegex.replace(template) { match ->
            val key = match.groupValues[1]
            val value = values[key].orEmpty()
            ShellUtils.shellQuote(value)
        }
    }
}
