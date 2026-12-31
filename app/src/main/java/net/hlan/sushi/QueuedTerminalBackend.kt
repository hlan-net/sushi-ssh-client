package net.hlan.sushi

/**
 * [delegate] with everything typed into its shell going through [writer]'s queue.
 *
 * This is the backend the terminal screen publishes in [TerminalSessionHolder], so a Play run
 * from the Plays tab is typed into the session in turn with the terminal's own input instead of
 * around it — two writers on one PTY can otherwise land inside each other's text.
 *
 * The sends wait for their turn and report the delegate's result, so they belong on a
 * background thread, where [PlayRunner] already calls them. Everything else — the exec channel
 * above all, which never touches the PTY — goes straight to [delegate].
 */
class QueuedTerminalBackend(
    private val delegate: TerminalBackend,
    private val writer: TerminalInputWriter,
) : TerminalBackend by delegate {

    override fun sendText(text: String): SshCommandResult =
        writer.write(NOT_SENT) { delegate.sendText(text) }

    override fun sendCommand(command: String): SshCommandResult =
        writer.write(NOT_SENT) { delegate.sendCommand(command) }

    override fun sendCtrlC() = writer.enqueue { delegate.sendCtrlC() }

    override fun sendCtrlD() = writer.enqueue { delegate.sendCtrlD() }

    private companion object {
        /** The terminal closed before the input's turn came. */
        val NOT_SENT = SshCommandResult(false, null, "Not connected", dispatched = false)
    }
}
