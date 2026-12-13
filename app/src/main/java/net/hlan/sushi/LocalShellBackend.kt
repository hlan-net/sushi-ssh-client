package net.hlan.sushi

import android.content.Context
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class LocalShellBackend(private val context: Context) : TerminalBackend {
    // Written by connect()/disconnect() and read by whichever thread sends input or resizes.
    @Volatile
    private var nativeHandle: Long = 0L

    @Volatile
    private var readerThread: Thread? = null

    // Held by the reader thread for the length of each native read and by disconnect() while it
    // frees the native session, so the session is never freed under a read or read after it.
    private val readLock = ReentrantLock()

    override fun connect(
        onLine: (String) -> Unit,
        streamMode: Boolean,
        onConnectionClosed: (() -> Unit)?,
    ): SshConnectResult {
        val shell = System.getenv("SHELL").takeUnless { it.isNullOrBlank() }
            ?: "/system/bin/sh"
        val handle = nativeStart(shell, arrayOf(shell, "-i"), defaultEnv())
        if (handle == 0L) {
            return SshConnectResult(false, "PTY allocation failed")
        }
        nativeHandle = handle
        startReader(onLine, streamMode, onConnectionClosed)
        return SshConnectResult(true, "Connected to local shell")
    }

    override fun isConnected(): Boolean = nativeHandle != 0L

    override fun sendText(text: String): SshCommandResult {
        val h = nativeHandle
        if (h == 0L) return SshCommandResult(false, null, "Not connected", dispatched = false)
        if (text.isEmpty()) return SshCommandResult(true, null, "No input")
        return runCatching {
            val n = nativeWrite(h, text.toByteArray(Charsets.UTF_8))
            if (n < 0) SshCommandResult(false, null, "Write failed")
            else SshCommandResult(true, null, "Input sent")
        }.getOrElse { e ->
            SshCommandResult(false, null, e.message ?: "Write error")
        }
    }

    override fun sendCommand(command: String): SshCommandResult {
        val payload = if (command.endsWith("\n")) command else "$command\n"
        return sendText(payload)
    }

    override fun sendCtrlC() {
        val h = nativeHandle
        if (h != 0L) runCatching { nativeWrite(h, byteArrayOf(3)) }
    }

    override fun sendCtrlD() {
        val h = nativeHandle
        if (h != 0L) runCatching { nativeWrite(h, byteArrayOf(4)) }
    }

    override fun resizePty(col: Int, row: Int, widthPx: Int, heightPx: Int) {
        val h = nativeHandle
        if (h != 0L) runCatching { nativeResize(h, col, row, widthPx, heightPx) }
    }

    @Synchronized
    override fun disconnect() {
        val h = nativeHandle
        nativeHandle = 0L
        // Cleared before the session is freed: a reader only reads while it is still the
        // registered one, so this one stops and a later connect() gets a reader of its own.
        readerThread = null
        if (h != 0L) {
            runCatching {
                // The reader may be blocked in nativeRead holding readLock; the interrupt makes
                // that read return so the lock can be taken here.
                nativeInterrupt(h)
                readLock.withLock { nativeClose(h) }
            }
        }
    }

    /**
     * Runs [command] in a fresh subprocess (not the interactive PTY) and captures its output.
     * This mirrors how [SshClient.execCommand] opens a separate exec channel so that the
     * interactive terminal session is not affected.
     *
     * Output is read in a daemon thread so [timeoutMs] is enforced with [Process.waitFor]
     * rather than blocking on [InputStream.read] — matching the pattern in [SshClient.execCommand].
     */
    override fun execCommand(
        command: String,
        timeoutMs: Long,
        onChunk: ((String) -> Unit)?
    ): SshCommandResult {
        // Flipped once the subprocess exists: from that point the command has run, so a later
        // failure still counts as dispatched (mirrors [SshClient.execCommand]).
        var dispatched = false
        return runCatching {
            val process = ProcessBuilder("sh", "-c", command)
                .redirectErrorStream(true)
                .start()
            dispatched = true

            // StringBuffer (not StringBuilder) because the reader thread keeps appending after
            // process.waitFor() returns; if readerThread.join(500) times out while a read is
            // still in flight, the calling thread's toString() below would otherwise race with it.
            val outputBuilder = StringBuffer()
            val readerThread = Thread {
                try {
                    val reader = process.inputStream.bufferedReader()
                    val buf = CharArray(4096)
                    while (true) {
                        val n = reader.read(buf)
                        if (n < 0) break
                        val chunk = String(buf, 0, n)
                        outputBuilder.append(chunk)
                        onChunk?.invoke(chunk)
                    }
                } catch (_: Exception) { }
            }.apply {
                isDaemon = true
                name = "LocalExecReader"
                start()
            }

            val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                readerThread.join(500)
                return SshCommandResult(
                    false,
                    null,
                    "Command timed out after ${timeoutMs}ms",
                    dispatched = true
                )
            }

            readerThread.join(500)
            val exitCode = process.exitValue()
            SshCommandResult(exitCode == 0, exitCode, outputBuilder.toString().trim())
        }.getOrElse { e ->
            SshCommandResult(false, null, e.message ?: "Exec failed", dispatched = dispatched)
        }
    }

    private fun startReader(
        onLine: (String) -> Unit,
        streamMode: Boolean,
        onConnectionClosed: (() -> Unit)?,
    ) {
        val h = nativeHandle
        val reader = Thread {
            val buf = ByteArray(4096)
            // CharsetDecoder accumulates bytes across read() calls so that
            // multi-byte UTF-8 sequences split at a read boundary are decoded
            // correctly instead of producing replacement characters.
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE)
            val charBuf = CharBuffer.allocate(8192)
            val lineBuffer = StringBuilder()
            var pending = ByteArray(0)
            try {
                while (true) {
                    val n = readLock.withLock {
                        if (readerThread === Thread.currentThread()) nativeRead(h, buf) else -1
                    }
                    if (n <= 0) break
                    pending = decodeIntoBuffer(pending, buf, n, decoder, charBuf)
                    if (!charBuf.hasRemaining()) continue
                    dispatchOutput(charBuf.toString(), streamMode, lineBuffer, onLine)
                }
                flushDecoder(pending, decoder, charBuf, streamMode, lineBuffer, onLine)
            } finally {
                onConnectionClosed?.invoke()
            }
        }.apply {
            isDaemon = true
            name = "LocalShellReader"
        }
        // Registered before it starts: the reader checks this field before every read.
        readerThread = reader
        reader.start()
    }

    private fun decodeIntoBuffer(
        pending: ByteArray,
        buf: ByteArray,
        n: Int,
        decoder: CharsetDecoder,
        charBuf: CharBuffer,
    ): ByteArray {
        val input = if (pending.isEmpty()) buf.copyOf(n) else pending + buf.copyOf(n)
        val inBuf = ByteBuffer.wrap(input)
        charBuf.clear()
        decoder.decode(inBuf, charBuf, false)
        charBuf.flip()
        return if (inBuf.hasRemaining()) ByteArray(inBuf.remaining()).also { inBuf.get(it) } else ByteArray(0)
    }

    private fun dispatchOutput(
        chunk: String,
        streamMode: Boolean,
        lineBuffer: StringBuilder,
        onLine: (String) -> Unit,
    ) {
        if (streamMode) {
            onLine(chunk)
        } else {
            lineBuffer.append(chunk)
            val text = lineBuffer.toString()
            val lastNl = text.lastIndexOf('\n')
            if (lastNl >= 0) {
                onLine(text.substring(0, lastNl + 1))
                lineBuffer.setLength(0)
                lineBuffer.append(text.substring(lastNl + 1))
            }
        }
    }

    private fun flushDecoder(
        pending: ByteArray,
        decoder: CharsetDecoder,
        charBuf: CharBuffer,
        streamMode: Boolean,
        lineBuffer: StringBuilder,
        onLine: (String) -> Unit,
    ) {
        charBuf.clear()
        decoder.decode(ByteBuffer.wrap(pending), charBuf, true)
        decoder.flush(charBuf)
        charBuf.flip()
        if (charBuf.hasRemaining()) {
            val tail = charBuf.toString()
            if (streamMode) onLine(tail) else lineBuffer.append(tail)
        }
        if (!streamMode && lineBuffer.isNotEmpty()) {
            onLine(lineBuffer.toString())
        }
    }

    private fun defaultEnv(): Array<String> = listOf(
        "HOME=${System.getenv("HOME") ?: context.filesDir.absolutePath}",
        "PATH=${System.getenv("PATH") ?: "/system/bin:/system/xbin"}",
        "ANDROID_DATA=${System.getenv("ANDROID_DATA") ?: "/data"}",
        "ANDROID_ROOT=${System.getenv("ANDROID_ROOT") ?: "/system"}",
        "TMPDIR=${context.cacheDir.absolutePath}",
        "TERM=xterm-256color",
    ).toTypedArray()

    companion object {
        init {
            System.loadLibrary("sushi-pty")
        }

        @JvmStatic external fun nativeStart(cmd: String, argv: Array<String>, envp: Array<String>): Long
        @JvmStatic external fun nativeRead(handle: Long, buf: ByteArray): Int
        @JvmStatic external fun nativeWrite(handle: Long, data: ByteArray): Int
        @JvmStatic external fun nativeResize(handle: Long, col: Int, row: Int, widthPx: Int, heightPx: Int)
        @JvmStatic external fun nativeInterrupt(handle: Long)
        @JvmStatic external fun nativeClose(handle: Long)
    }
}
