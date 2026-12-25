package net.hlan.sushi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The per-host startup command: what counts as "none", what a connect sends, and that the field
 * keeps the saved-hosts JSON readable in both directions (the rewrite plan's §4.1 data contract).
 */
class StartupCommandTest {

    private val hostListAdapter = SshSettings.hostListAdapter

    /** Records what is typed into the interactive shell; [FakeTerminalBackend] only records exec. */
    private class RecordingBackend(
        private val delegate: TerminalBackend = FakeTerminalBackend()
    ) : TerminalBackend by delegate {
        val sent = mutableListOf<String>()

        override fun sendCommand(command: String): SshCommandResult {
            sent.add(command)
            return SshCommandResult(true, null, "Command sent")
        }
    }

    private fun host(startupCommand: String?) = SshConnectionConfig(
        id = "h1",
        host = "ekho.local",
        port = 22,
        username = "pi",
        password = "",
        startupCommand = startupCommand
    )

    @Test
    fun resolvedStartupCommand_isNullWhenUnsetOrBlank() {
        assertNull(host(null).resolvedStartupCommand())
        assertNull(host("").resolvedStartupCommand())
        assertNull(host("  \t ").resolvedStartupCommand())
    }

    @Test
    fun resolvedStartupCommand_trimsSurroundingWhitespace() {
        assertEquals("tmux attach || tmux new", host("  tmux attach || tmux new \n").resolvedStartupCommand())
    }

    @Test
    fun sendStartupCommand_typesTheTrimmedCommandIntoTheShellOnce() {
        val backend = RecordingBackend()

        val result = backend.sendStartupCommand(host("  tmux attach || tmux new "))

        assertEquals(listOf("tmux attach || tmux new"), backend.sent)
        assertTrue(result?.success == true)
    }

    @Test
    fun sendStartupCommand_sendsNothingWhenTheHostHasNone() {
        val backend = RecordingBackend()

        assertNull(backend.sendStartupCommand(host(null)))
        assertNull(backend.sendStartupCommand(host("   ")))
        assertTrue(backend.sent.isEmpty())
    }

    @Test
    fun hostSavedBeforeTheFieldExisted_parsesWithNoStartupCommand() {
        val json = """[{"kind":"SSH","id":"h1","alias":"","host":"ekho.local","port":22,"username":"pi","password":""}]"""

        val parsed = hostListAdapter.fromJson(json).orEmpty().single()

        assertNull(parsed.startupCommand)
        assertNull(parsed.resolvedStartupCommand())
    }

    @Test
    fun startupCommand_roundTripsThroughTheHostsJson() {
        val json = hostListAdapter.toJson(listOf(host("tmux attach || tmux new")))

        assertEquals("tmux attach || tmux new", hostListAdapter.fromJson(json).orEmpty().single().startupCommand)
    }

    @Test
    fun hostWithoutStartupCommand_writesNoField() {
        assertFalse(hostListAdapter.toJson(listOf(host(null))).contains("startupCommand"))
    }
}
