package net.hlan.sushi

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests that input sent through the backend published in [TerminalSessionHolder] shares the
 * terminal's queue — a Play run from the Plays tab types in turn with the keys, not around them.
 */
class QueuedTerminalBackendTest {

    private val writer = TerminalInputWriter()
    private val sent = Collections.synchronizedList(mutableListOf<String>())
    private val shell = object : TerminalBackend by FakeTerminalBackend() {
        override fun sendText(text: String): SshCommandResult {
            sent += "text:$text"
            return SshCommandResult(true, null, "Input sent")
        }

        override fun sendCommand(command: String): SshCommandResult {
            sent += "command:$command"
            return SshCommandResult(true, null, "Command sent")
        }

        override fun sendCtrlC() {
            sent += "ctrl-c"
        }

        override fun sendCtrlD() {
            sent += "ctrl-d"
        }
    }
    private val backend = QueuedTerminalBackend(shell, writer)

    @After
    fun tearDown() {
        writer.close()
    }

    @Test
    fun sends_reachTheShellAndReportItsResult() {
        assertEquals("Input sent", backend.sendText("ls").message)
        assertEquals("Command sent", backend.sendCommand("uptime").message)
        backend.sendCtrlC()
        backend.sendCtrlD()
        // sendText waits for its turn, so by its return the control keys before it are through.
        backend.sendText("done")

        assertEquals(listOf("text:ls", "command:uptime", "ctrl-c", "ctrl-d", "text:done"), sent)
    }

    @Test
    fun aCommand_waitsBehindInputTheTerminalHasQueued() {
        val releaseTyping = CountDownLatch(1)
        writer.enqueue {
            releaseTyping.await(5, TimeUnit.SECONDS)
            shell.sendText("typed")
        }
        val playSent = CountDownLatch(1)
        Thread {
            backend.sendCommand("play")
            playSent.countDown()
        }.start()

        Thread.sleep(100)
        assertTrue(sent.isEmpty())
        releaseTyping.countDown()
        assertTrue(playSent.await(5, TimeUnit.SECONDS))

        assertEquals(listOf("text:typed", "command:play"), sent)
    }

    /** A Play sent after the terminal closed must be told so, not reported as typed. */
    @Test
    fun afterTheTerminalCloses_aCommandIsReportedAsNotSent() {
        writer.close()

        val result = backend.sendCommand("uptime")

        assertFalse(result.success)
        assertFalse(result.dispatched)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun everythingElse_goesStraightToTheShell() {
        assertTrue(backend.isConnected())
        assertEquals("ok: uptime", backend.execCommand("uptime", 1_000L, null).message)
    }
}
