package net.hlan.sushi

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Instrumented tests for LocalShellBackend. These run entirely on-device via the
 * real PTY shim (libsushi-pty.so) with no network required — suitable for CI
 * emulators and for regression-testing after ProGuard minification.
 *
 * A per-test [Timeout] rule ensures that a hung PTY call (e.g. [LocalShellBackend.connect]
 * blocking indefinitely on the API 37 ps16k emulator or Android 14 targets) fails the
 * individual test within [TEST_TIMEOUT_SECONDS] seconds rather than stalling the whole suite.
 *
 * [connectReturnsSuccessAndIsConnectedIsTrue] is a must-pass smoke test that asserts on
 * connect failure so a broad PTY regression shows up as FAILED (not silently SKIPPED).
 * Other PTY-specific tests call [assumePtyAvailable] and are skipped on targets where the
 * native shim cannot open a pseudoterminal.
 */
@RunWith(AndroidJUnit4::class)
class LocalShellBackendTest {

    @get:Rule
    val timeout: Timeout = Timeout(TEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private var backend: LocalShellBackend? = null

    @After
    fun teardown() {
        backend?.disconnect()
        backend = null
    }

    @Test
    fun nativeLibraryLoads() {
        // Accessing LocalShellBackend triggers System.loadLibrary("sushi-pty") in
        // the companion object init block. This is the ProGuard smoke-test: if the
        // keep rules are wrong the class or its native methods are stripped and
        // this line throws UnsatisfiedLinkError.
        backend = LocalShellBackend(context)
        assertNotNull(backend)
    }

    /**
     * Smoke test: [LocalShellBackend.connect] must succeed on this target.
     * Unlike PTY-specific tests this one uses [assertTrue] (not [Assume]) so a
     * regression that breaks [connect] broadly will surface as a FAILED test
     * rather than silently turning the whole class into SKIPPED.
     */
    @Test
    fun connectReturnsSuccessAndIsConnectedIsTrue() {
        backend = LocalShellBackend(context)
        val result = backend!!.connect(onLine = {}, streamMode = true)
        assertTrue("connect() should succeed on this target: ${result.message}", result.success)
        assertTrue("isConnected() should be true after connect", backend!!.isConnected())
    }

    @Test
    fun disconnectClearsConnectedState() {
        assumePtyAvailable()
        assertTrue(backend!!.isConnected())
        backend!!.disconnect()
        assertFalse("isConnected() should be false after disconnect", backend!!.isConnected())
    }

    @Test
    fun disconnectWhileOutputIsStreamingEndsTheReaderWithoutReportingAClose() {
        val closed = CountDownLatch(1)
        val chunks = AtomicInteger(0)
        backend = LocalShellBackend(context)
        val result = backend!!.connect(
            onLine = { chunks.incrementAndGet() },
            streamMode = true,
            onConnectionClosed = { closed.countDown() },
        )
        Assume.assumeTrue("PTY unavailable on this target — skipping: ${result.message}", result.success)
        Thread.sleep(300) // wait for shell to be ready
        backend!!.sendCommand("while true; do echo sushi; done")
        Thread.sleep(300) // the reader is now busy with a steady stream

        backend!!.disconnect()

        assertFalse(backend!!.isConnected())
        Thread.sleep(300) // a chunk already read when disconnect() ran may still be delivered
        val afterDisconnect = chunks.get()
        assertFalse(
            "disconnect() is the caller's own doing and should not be reported as a close",
            closed.await(1, TimeUnit.SECONDS)
        )
        assertTrue("the reader should deliver nothing more", chunks.get() == afterDisconnect)
    }

    @Test
    fun disconnectEndsAWriteTheShellIsNotTaking() {
        assumePtyAvailable()
        val shell = backend!!
        Thread.sleep(300) // wait for shell to be ready
        shell.sendCommand("sleep 600") // the foreground command never reads its input
        Thread.sleep(300)
        var result: SshCommandResult? = null
        val writer = Thread { result = shell.sendText("x\n".repeat(512 * 1024)) }
        writer.start()
        Thread.sleep(1_000)
        Assume.assumeTrue("the PTY took the whole payload on this target", writer.isAlive)

        shell.disconnect()

        writer.join(5_000)
        assertFalse("the pending write should end with the session", writer.isAlive)
        assertFalse("input the shell did not take is not reported as sent", result!!.success)
    }

    @Test
    fun shellExitReportsTheClose() {
        val closed = CountDownLatch(1)
        backend = LocalShellBackend(context)
        val result = backend!!.connect(
            onLine = {},
            streamMode = true,
            onConnectionClosed = { closed.countDown() },
        )
        Assume.assumeTrue("PTY unavailable on this target — skipping: ${result.message}", result.success)
        Thread.sleep(300) // wait for shell to be ready

        backend!!.sendCommand("exit")

        assertTrue("a shell that ends on its own should be reported", closed.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun inputAndResizeDuringConnectAndDisconnectCyclesDoNotCrash() {
        assumePtyAvailable()
        val running = AtomicBoolean(true)
        val shell = backend!!
        val senders = listOf(
            Thread {
                while (running.get()) {
                    shell.sendText("\n")
                    Thread.sleep(1)
                }
            },
            Thread {
                while (running.get()) {
                    shell.resizePty(col = 80, row = 24, widthPx = 800, heightPx = 480)
                    Thread.sleep(1)
                }
            },
            Thread {
                while (running.get()) {
                    shell.sendCtrlC()
                    Thread.sleep(1)
                }
            },
        )
        for (sender in senders) sender.start()
        try {
            for (cycle in 1..3) {
                Thread.sleep(50)
                shell.disconnect()
                val result = shell.connect(onLine = {}, streamMode = true)
                assertTrue("connect() $cycle should succeed: ${result.message}", result.success)
            }
        } finally {
            running.set(false)
            for (sender in senders) sender.join(5_000)
        }
        assertTrue(shell.isConnected())
    }

    @Test
    fun reconnectOnTheSameBackendReceivesOutputAgain() {
        val lines = Collections.synchronizedList(mutableListOf<String>())
        assumePtyAvailable(onLine = { lines.add(it) })
        Thread.sleep(300)
        backend!!.disconnect()

        val result = backend!!.connect(onLine = { lines.add(it) }, streamMode = true)
        assertTrue("second connect() should succeed: ${result.message}", result.success)
        val marker = "SUSHI_PTY_RECONNECT_${System.currentTimeMillis()}"
        Thread.sleep(300)
        backend!!.sendCommand("echo $marker")

        waitUntil(timeoutMs = 5_000, message = "Output should contain marker '$marker'") {
            synchronized(lines) { lines.any { it.contains(marker) } }
        }
    }

    @Test
    fun echoCommandOutputIsReceived() {
        val lines = Collections.synchronizedList(mutableListOf<String>())
        assumePtyAvailable(onLine = { lines.add(it) })

        val marker = "SUSHI_PTY_TEST_${System.currentTimeMillis()}"
        Thread.sleep(300) // wait for shell to be ready
        backend!!.sendCommand("echo $marker")

        waitUntil(timeoutMs = 5_000, message = "Output should contain marker '$marker'") {
            synchronized(lines) { lines.any { it.contains(marker) } }
        }
    }

    @Test
    fun resizePtyDoesNotCrash() {
        assumePtyAvailable()
        // Should not throw — verifies that TIOCSWINSZ ioctl reaches the kernel
        backend!!.resizePty(col = 120, row = 40, widthPx = 1200, heightPx = 800)
        backend!!.resizePty(col = 80, row = 24, widthPx = 800, heightPx = 480)
    }

    @Test
    fun sendCtrlCDoesNotCrash() {
        assumePtyAvailable()
        Thread.sleep(200)
        backend!!.sendCtrlC()
    }

    @Test
    fun sendTextReturnsSuccess() {
        assumePtyAvailable()
        Thread.sleep(200)
        val result = backend!!.sendText("ls\n")
        assertTrue("sendText should return success: ${result.message}", result.success)
    }

    @Test
    fun termEnvIsXterm256color() {
        val lines = Collections.synchronizedList(mutableListOf<String>())
        assumePtyAvailable(onLine = { lines.add(it) })

        Thread.sleep(300)
        backend!!.sendCommand("echo TERM=\$TERM")

        waitUntil(timeoutMs = 5_000, message = "TERM should be xterm-256color") {
            synchronized(lines) { lines.any { it.contains("xterm-256color") } }
        }
    }

    @Test
    fun sendTextOnDisconnectedBackendReturnsFailure() {
        backend = LocalShellBackend(context)
        // Never connected — nativeHandle is 0
        val result = backend!!.sendText("hello")
        assertFalse("sendText without connect should return failure", result.success)
    }

    /**
     * Attempts to connect a [LocalShellBackend] and skips the calling test (via
     * [Assume]) if the PTY is unavailable on this target (e.g. [LocalShellBackend.connect]
     * returns failure). On success [backend] is set so the caller can proceed without a
     * redundant connect call.
     *
     * This is intentionally a blocking call; the per-test [Timeout] rule enforces the
     * upper bound so a hung [connect][LocalShellBackend.connect] will still fail the test
     * rather than stalling the entire suite.
     */
    private fun assumePtyAvailable(onLine: (String) -> Unit = {}) {
        backend = LocalShellBackend(context)
        val result = backend!!.connect(onLine = onLine, streamMode = true)
        Assume.assumeTrue("PTY unavailable on this target — skipping: ${result.message}", result.success)
    }

    private fun waitUntil(timeoutMs: Long, message: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(100)
        }
        throw AssertionError(message)
    }

    companion object {
        private const val TEST_TIMEOUT_SECONDS = 15L
    }
}
