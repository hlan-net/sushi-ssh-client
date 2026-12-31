package net.hlan.sushi.tools

/**
 * What a [RemoteTools] command call hands back to the assistant.
 *
 * @param requestId Set while [status] is [CommandToolStatus.PENDING]: the id to pass to
 * [RemoteTools.commandResult].
 * @param exitStatus The command's exit status when it ran and reported one.
 * @param output The command's output after [net.hlan.sushi.SecretRedactor] and the length cap,
 * or a sentence the assistant can relay when the command did not run.
 */
data class CommandToolResult(
    val status: CommandToolStatus,
    val output: String = "",
    val exitStatus: Int? = null,
    val requestId: String? = null
)
