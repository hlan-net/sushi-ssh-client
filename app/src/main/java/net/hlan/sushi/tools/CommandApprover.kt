package net.hlan.sushi.tools

/**
 * Asks the user whether a command an assistant requested may run.
 *
 * The decision is taken in Sushi, never by the assistant: command output is text the assistant
 * reads, so a command that prints instructions could otherwise talk it into approving the next
 * one. An implementation suspends until the user has decided and returns false when it cannot
 * ask. It must not wait for ever: a request the user never answers is answered false after a
 * time of the implementation's choosing, so that [RemoteTools] can let go of it.
 */
fun interface CommandApprover {
    suspend fun approve(request: CommandApprovalRequest): Boolean
}
