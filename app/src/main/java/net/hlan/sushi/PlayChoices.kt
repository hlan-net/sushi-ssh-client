package net.hlan.sushi

/**
 * The choices a Play parameter offers when it has a [PlayParameter.choicesCommand]: the lines the
 * command prints on the target, with the value last used on that host first.
 */
object PlayChoices {
    /** A discovery command slower than this leaves the field as free text. */
    const val TIMEOUT_MS = 10_000L

    /** More lines than this are not a list anyone picks from. */
    const val MAX_CHOICES = 200

    sealed interface Result {
        /** The command ran; [choices] may be empty. */
        data class Found(val choices: List<String>) : Result

        /** The command could not be run, failed or timed out; nothing it printed is a choice. */
        data object Failed : Result
    }

    /**
     * Runs [command] over [backend]'s exec channel, which leaves the interactive session alone.
     * Blocks for up to [timeoutMs]; call it off the main thread.
     */
    fun load(
        backend: TerminalBackend,
        command: String,
        lastUsed: String?,
        timeoutMs: Long = TIMEOUT_MS
    ): Result {
        val result = runCatching { backend.execCommand(command, timeoutMs) }.getOrNull()
        return if (result?.success == true) {
            Result.Found(parse(result.message, lastUsed))
        } else {
            Result.Failed
        }
    }

    /**
     * One choice per non-blank output line, trimmed, in the command's order and without
     * repeats, at most [MAX_CHOICES] of them. [lastUsed] goes first whether or not the command
     * still lists it — a typed value the discovery does not find is remembered too.
     */
    internal fun parse(output: String, lastUsed: String?): List<String> {
        val discovered = output.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }
        return (lastUsedOnly(lastUsed).asSequence() + discovered)
            .distinct()
            .take(MAX_CHOICES)
            .toList()
    }

    /** What there is to offer before the command has answered, or when it never does. */
    fun lastUsedOnly(lastUsed: String?): List<String> =
        listOfNotNull(lastUsed?.trim()?.takeIf { it.isNotEmpty() })
}
