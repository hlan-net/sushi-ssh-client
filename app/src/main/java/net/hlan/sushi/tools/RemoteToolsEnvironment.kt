package net.hlan.sushi.tools

import net.hlan.sushi.SshCommandResult
import net.hlan.sushi.SshConnectionConfig
import net.hlan.sushi.TerminalBackend

/**
 * What [RemoteTools] needs from the rest of the app, behind an interface so the tools are
 * tested on the JVM without a saved host or an SSH session.
 */
interface RemoteToolsEnvironment {

    /** The saved hosts the user has opened to assistants. Empty when the feature is off. */
    fun allowedHosts(): List<SshConnectionConfig>

    /** The backend of the open connection to [hostId], or null when there is none. */
    fun connectedBackend(hostId: String): TerminalBackend?

    /** Store a command that reached the shell in the command history, with its raw result. */
    fun recordCommand(host: SshConnectionConfig, command: String, result: SshCommandResult)

    /** A new id for a command request, unique among the pending ones. */
    fun newRequestId(): String = java.util.UUID.randomUUID().toString()

    /** The current time in milliseconds; what uncollected results are aged by. */
    fun now(): Long = System.currentTimeMillis()
}
