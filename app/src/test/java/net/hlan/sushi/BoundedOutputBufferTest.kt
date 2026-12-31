package net.hlan.sushi

import java.io.Reader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BoundedOutputBufferTest {

    /** A stream that never holds its content: [total] characters, made up as they are read. */
    private class EndlessReader(private val total: Long) : Reader() {
        private var served = 0L

        override fun read(cbuf: CharArray, off: Int, len: Int): Int {
            if (served >= total) return -1
            val n = minOf(len.toLong(), total - served).toInt()
            for (i in 0 until n) cbuf[off + i] = ('a' + ((served + i) % 26).toInt())
            served += n
            return n
        }

        override fun close() = Unit
    }

    @Test
    fun outputWithinLimits_isReturnedUnchanged() {
        val buffer = BoundedOutputBuffer(headLimit = 8, tailLimit = 8)
        buffer.append("hello ")
        buffer.append("world")

        assertEquals("hello world", buffer.toString())
        assertFalse(buffer.truncated)
        assertEquals(0L, buffer.omittedChars)
    }

    @Test
    fun outputExactlyAtLimits_isNotTruncated() {
        val buffer = BoundedOutputBuffer(headLimit = 4, tailLimit = 4)
        buffer.append("abcdefgh")

        assertEquals("abcdefgh", buffer.toString())
        assertFalse(buffer.truncated)
    }

    @Test
    fun outputPastLimits_keepsStartAndEndAndSaysWhatWasLeftOut() {
        val buffer = BoundedOutputBuffer(headLimit = 4, tailLimit = 4)
        buffer.append("abcdefghijkl")

        assertEquals("abcd\n[… 4 characters omitted …]\nijkl", buffer.toString())
        assertTrue(buffer.truncated)
        assertEquals(4L, buffer.omittedChars)
    }

    @Test
    fun chunkBoundaries_doNotChangeTheResult() {
        val text = (0 until 1000).joinToString("") { ('a' + it % 26).toString() }
        val whole = BoundedOutputBuffer(headLimit = 10, tailLimit = 7).apply { append(text) }

        for (size in listOf(1, 3, 7, 10, 11, 64)) {
            val pieces = BoundedOutputBuffer(headLimit = 10, tailLimit = 7)
            text.chunked(size).forEach(pieces::append)
            assertEquals("chunks of $size", whole.toString(), pieces.toString())
        }
        assertEquals(text.take(10), whole.toString().substringBefore('\n'))
        assertEquals(text.takeLast(7), whole.toString().substringAfterLast('\n'))
    }

    @Test
    fun zeroTailLimit_keepsOnlyTheStart() {
        val buffer = BoundedOutputBuffer(headLimit = 3, tailLimit = 0)
        buffer.append("abcdef")

        assertEquals("abc\n[… 3 characters omitted …]\n", buffer.toString())
    }

    @Test
    fun cutInsideSurrogatePair_dropsTheHalves() {
        val emoji = "\uD83C\uDF63" // one character, two chars
        val buffer = BoundedOutputBuffer(headLimit = 2, tailLimit = 2)
        buffer.append("a${emoji}xxx${emoji}b")

        assertEquals("a\n[… 7 characters omitted …]\nb", buffer.toString())
    }

    @Test
    fun readFrom_endlessStream_keepsMemoryBoundedButForwardsEveryChunk() {
        val total = 50_000_000L
        val buffer = BoundedOutputBuffer(headLimit = 1000, tailLimit = 1000)
        var forwarded = 0L

        buffer.readFrom(EndlessReader(total)) { forwarded += it.length }

        assertEquals(total, forwarded)
        assertEquals(total - 2000, buffer.omittedChars)
        val kept = buffer.toString()
        assertTrue("kept ${kept.length} chars", kept.length < 2100)
        assertTrue(kept.startsWith("abcdefgh"))
        // The last character of the stream is the last one kept.
        assertEquals('a' + ((total - 1) % 26).toInt(), kept.last())
    }

    @Test
    fun readFrom_withoutListener_collectsOutput() {
        val buffer = BoundedOutputBuffer()
        buffer.readFrom("line one\nline two\n".reader())

        assertEquals("line one\nline two\n", buffer.toString())
    }

    @Test
    fun utf8Stream_joinsACharacterSplitBetweenWrites() {
        val buffer = BoundedOutputBuffer()
        val bytes = "päätä 🍣".toByteArray(Charsets.UTF_8)

        buffer.asUtf8OutputStream().use { out ->
            bytes.forEach { out.write(it.toInt()) }
        }

        assertEquals("päätä 🍣", buffer.toString())
    }

    @Test
    fun utf8Stream_close_turnsAnIncompleteLastCharacterIntoReplacement() {
        val buffer = BoundedOutputBuffer()
        val out = buffer.asUtf8OutputStream()
        out.write("ok".toByteArray(Charsets.UTF_8))
        out.write(0xC3) // first byte of a two-byte character, never completed

        assertEquals("ok", buffer.toString())
        out.close()
        out.close()

        assertEquals("ok\uFFFD", buffer.toString())
    }

    @Test
    fun snapshot_carriesTextAndFlagTogether() {
        val buffer = BoundedOutputBuffer(headLimit = 2, tailLimit = 2)
        buffer.append("abcd")
        assertEquals(BoundedOutputBuffer.Snapshot("abcd", false), buffer.snapshot())

        buffer.append("e")
        assertEquals(
            BoundedOutputBuffer.Snapshot("ab\n[… 1 characters omitted …]\nde", true),
            buffer.snapshot()
        )
    }

    @Test
    fun utf8Stream_isBoundedLikeAppend() {
        val buffer = BoundedOutputBuffer(headLimit = 4, tailLimit = 4)
        val out = buffer.asUtf8OutputStream()
        repeat(1000) { out.write("0123456789".toByteArray(Charsets.UTF_8)) }

        assertEquals("0123\n[… 9992 characters omitted …]\n6789", buffer.toString())
        assertTrue(buffer.truncated)
    }
}
