package net.hlan.sushi

import java.io.OutputStream
import java.io.Reader
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

/**
 * Collects the output of one command without growing with it: the first [headLimit] characters
 * and the last [tailLimit] are kept, and whatever arrived in between is counted and dropped.
 *
 * [TerminalBackend.execCommand] returns its output as one string, so a command that prints
 * without end (`yes`, a `cat` of a large log) used to grow the buffer until the timeout or the
 * heap ran out. The start is kept because that is where a command says what it is doing, the
 * end because that is where it says how it went.
 *
 * Safe to append to from one thread while another reads the result.
 */
class BoundedOutputBuffer(
    private val headLimit: Int = DEFAULT_HEAD_CHARS,
    private val tailLimit: Int = DEFAULT_TAIL_CHARS,
) {
    private val head = StringBuilder()

    // Ring holding the newest characters past the head. Allocated on the first overflow, so
    // the ordinary short command pays nothing for it.
    private var tail: CharArray? = null
    private var tailStart = 0
    private var tailSize = 0
    private var total = 0L

    init {
        require(headLimit >= 0 && tailLimit >= 0) { "limits must not be negative" }
    }

    /** Characters that were appended but are in neither the kept start nor the kept end. */
    val omittedChars: Long
        @Synchronized get() = total - head.length - tailSize

    val truncated: Boolean
        get() = omittedChars > 0

    @Synchronized
    fun append(chunk: CharSequence) {
        total += chunk.length
        val toHead = minOf(headLimit - head.length, chunk.length)
        if (toHead > 0) head.append(chunk, 0, toHead)
        if (toHead == chunk.length || tailLimit == 0) return

        val ring = tail ?: CharArray(tailLimit).also { tail = it }
        // Only the last tailLimit characters of the rest can survive; skip the others outright.
        val from = maxOf(toHead, chunk.length - tailLimit)
        for (i in from until chunk.length) {
            ring[(tailStart + tailSize) % tailLimit] = chunk[i]
            if (tailSize < tailLimit) tailSize++ else tailStart = (tailStart + 1) % tailLimit
        }
    }

    /**
     * Reads [reader] to its end, handing every chunk to [onChunk] in full and as it arrives —
     * the bound applies to what is kept here, not to what a live listener sees.
     */
    fun readFrom(reader: Reader, onChunk: ((String) -> Unit)? = null) {
        val buf = CharArray(READ_CHUNK_CHARS)
        while (true) {
            val n = reader.read(buf)
            if (n < 0) break
            val chunk = String(buf, 0, n)
            append(chunk)
            onChunk?.invoke(chunk)
        }
    }

    /**
     * A stream that decodes UTF-8 bytes into this buffer, for output that arrives as bytes.
     * A character split between two writes is completed by the second one. Close the stream
     * once the output has ended: a character still incomplete then becomes U+FFFD, as it
     * would when decoding the bytes in one go. Closing twice is harmless.
     */
    fun asUtf8OutputStream(): OutputStream = object : OutputStream() {
        private val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        private var pending = ByteArray(0)

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        @Synchronized
        override fun write(b: ByteArray, off: Int, len: Int) {
            val input = ByteBuffer.allocate(pending.size + len)
            input.put(pending).put(b, off, len).flip()
            // UTF-8 never decodes to more chars than it has bytes.
            val decoded = CharBuffer.allocate(input.remaining())
            decoder.decode(input, decoded, false)
            pending = ByteArray(input.remaining()).also { input.get(it) }
            decoded.flip()
            append(decoded)
        }

        @Synchronized
        override fun close() {
            if (pending.isEmpty()) return
            val decoded = CharBuffer.allocate(pending.size)
            decoder.decode(ByteBuffer.wrap(pending), decoded, true)
            decoder.flush(decoded)
            decoder.reset()
            pending = ByteArray(0)
            decoded.flip()
            append(decoded)
        }
    }

    /** What [toString] and [truncated] say at one moment, for a buffer still being written. */
    data class Snapshot(val text: String, val truncated: Boolean)

    @Synchronized
    fun snapshot(): Snapshot = Snapshot(toString(), truncated)

    /** The kept start and end, with a line between them saying how much was left out. */
    @Synchronized
    override fun toString(): String {
        val end = StringBuilder(tailSize)
        tail?.let { ring ->
            for (i in 0 until tailSize) end.append(ring[(tailStart + i) % tailLimit])
        }
        if (omittedChars == 0L) return head.toString() + end

        // A cut can land inside a surrogate pair; half a character is dropped, not shown.
        var start: CharSequence = head
        var dropped = 0
        if (start.isNotEmpty() && Character.isHighSurrogate(start[start.length - 1])) {
            start = start.subSequence(0, start.length - 1)
            dropped++
        }
        if (end.isNotEmpty() && Character.isLowSurrogate(end[0])) {
            end.deleteCharAt(0)
            dropped++
        }
        return buildString(start.length + end.length + 64) {
            append(start)
            append("\n[… ").append(omittedChars + dropped).append(" characters omitted …]\n")
            append(end)
        }
    }

    companion object {
        /** About half a megabyte of heap each: a `String` holds two bytes per character. */
        const val DEFAULT_HEAD_CHARS = 256 * 1024
        const val DEFAULT_TAIL_CHARS = 256 * 1024
        private const val READ_CHUNK_CHARS = 4096
    }
}
