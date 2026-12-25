package net.hlan.sushi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PlayRunner]'s routing of an interactive Play: typed into the terminal session with
 * `sendCommand` instead of run on an exec channel, and kept out of the command history.
 */
class PlayRunnerInteractiveTest {

    /** Records what is typed into the PTY; [FakeTerminalBackend] records what is exec'd. */
    private class RecordingBackend(
        private val sendResult: SshCommandResult = SshCommandResult(true, null, "Command sent"),
        val fake: FakeTerminalBackend = FakeTerminalBackend()
    ) : TerminalBackend by fake {
        val sent = mutableListOf<String>()

        override fun sendCommand(command: String): SshCommandResult {
            sent.add(command)
            return sendResult
        }
    }

    private fun play(
        interactive: Boolean,
        script: String = "claude rc",
        parameters: List<PlayParameter> = emptyList()
    ) =
        Play(
            name = "Start agent",
            description = "",
            scriptTemplate = script,
            parametersJson = PlayParameters.encode(parameters),
            interactive = interactive
        )

    private fun run(
        play: Play,
        backend: TerminalBackend,
        values: Map<String, String> = emptyMap()
    ): Pair<PlayRunResult, List<String>> {
        val lines = mutableListOf<String>()
        val result = PlayRunner.execute(play, backend, values) { lines.add(it) }
        return result to lines
    }

    @Test
    fun interactivePlay_isTypedIntoTheTerminal_notExeced() {
        val backend = RecordingBackend()

        val (result, lines) = run(play(interactive = true), backend)

        assertEquals(listOf("claude rc"), backend.sent)
        assertTrue(backend.fake.executed.isEmpty())
        assertTrue(result.success)
        assertTrue(result.sentToTerminal)
        assertTrue(result.dispatched)
        assertNull(result.exitStatus)
        assertTrue(result.outputLines.isEmpty())
        assertTrue(lines.isEmpty())
    }

    @Test
    fun ordinaryPlay_isExeced_notTyped() {
        val backend = RecordingBackend()

        val (result, _) = run(play(interactive = false), backend)

        assertEquals(listOf("claude rc"), backend.fake.executed)
        assertTrue(backend.sent.isEmpty())
        assertFalse(result.sentToTerminal)
    }

    @Test
    fun interactivePlay_isNeverRecordable_ordinaryPlayIs() {
        val (interactive, _) = run(play(interactive = true), RecordingBackend())
        val (ordinary, _) = run(play(interactive = false), RecordingBackend())

        assertFalse(interactive.isRecordable)
        assertTrue(ordinary.isRecordable)
    }

    @Test
    fun interactivePlay_rendersParametersShellQuoted() {
        val backend = RecordingBackend()
        val directory = PlayParameter("dir", "Directory")

        val play = play(interactive = true, script = "cd {{ dir }} && claude rc", parameters = listOf(directory))
        run(play, backend, mapOf("dir" to "it's here"))

        assertEquals(listOf("cd ${ShellUtils.shellQuote("it's here")} && claude rc"), backend.sent)
    }

    @Test
    fun interactivePlay_missingRequiredValue_sendsNothing() {
        val backend = RecordingBackend()
        val directory = PlayParameter("dir", "Directory")

        val play = play(interactive = true, script = "cd {{ dir }}", parameters = listOf(directory))
        val (result, _) = run(play, backend)

        assertFalse(result.success)
        assertFalse(result.dispatched)
        assertTrue(backend.sent.isEmpty())
    }

    @Test
    fun interactivePlay_whenTheSessionIsGone_failsWithTheBackendsMessage() {
        val backend = RecordingBackend(
            sendResult = SshCommandResult(false, null, "Not connected", dispatched = false)
        )

        val (result, _) = run(play(interactive = true), backend)

        assertFalse(result.success)
        assertEquals("Not connected", result.message)
        assertFalse(result.dispatched)
        assertTrue(result.sentToTerminal)
        assertFalse(result.isRecordable)
    }

    @Test
    fun secretCarryingOrUndispatchedOrdinaryRun_isNotRecordable() {
        val base = PlayRunResult(true, "Play completed", renderedCommand = "uptime", dispatched = true)

        assertTrue(base.isRecordable)
        assertFalse(base.copy(carriesSecretValues = true).isRecordable)
        assertFalse(base.copy(dispatched = false).isRecordable)
        assertFalse(base.copy(renderedCommand = "").isRecordable)
    }
}
