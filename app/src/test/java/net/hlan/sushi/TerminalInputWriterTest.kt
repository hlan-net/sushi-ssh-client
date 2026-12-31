package net.hlan.sushi

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests that terminal input reaches the shell in the order it was typed.
 *
 * The case that matters is Enter pressed right after the last character: with a thread per
 * keystroke the two writes raced, and Enter could win.
 */
class TerminalInputWriterTest {

    private val writer = TerminalInputWriter()

    @After
    fun tearDown() {
        writer.close()
    }

    private fun awaitQueueDrained() {
        val drained = CountDownLatch(1)
        writer.enqueue { drained.countDown() }
        assertTrue("queue did not drain", drained.await(5, TimeUnit.SECONDS))
    }

    /**
     * The first write is held on the "network" while the rest are queued behind it — the
     * situation in which separate threads would let a later write through first.
     */
    @Test
    fun writesQueuedBehindASlowOne_keepTheirOrder() {
        val written = Collections.synchronizedList(mutableListOf<String>())
        val firstWriteStarted = CountDownLatch(1)
        val releaseFirstWrite = CountDownLatch(1)

        writer.enqueue {
            firstWriteStarted.countDown()
            releaseFirstWrite.await(5, TimeUnit.SECONDS)
            written += "l"
        }
        assertTrue(firstWriteStarted.await(5, TimeUnit.SECONDS))
        writer.enqueue { written += "s" }
        writer.enqueue { written += TerminalView.ENTER }
        releaseFirstWrite.countDown()
        awaitQueueDrained()

        assertEquals(listOf("l", "s", "\r"), written)
    }

    @Test
    fun manyWrites_arriveInTheOrderTheyWereQueued() {
        val written = Collections.synchronizedList(mutableListOf<Int>())

        repeat(500) { index -> writer.enqueue { written += index } }
        awaitQueueDrained()

        assertEquals((0 until 500).toList(), written)
    }

    /** A failed write must not take the keyboard down with it. */
    @Test
    fun aWriteThatThrows_doesNotStopTheNextOne() {
        val written = Collections.synchronizedList(mutableListOf<String>())

        writer.enqueue { error("connection reset") }
        writer.enqueue { written += "a" }
        awaitQueueDrained()

        assertEquals(listOf("a"), written)
    }

    /** The activity closes the writer when it is destroyed; a late key press is simply dropped. */
    @Test
    fun enqueueAfterClose_isDroppedWithoutThrowing() {
        val written = Collections.synchronizedList(mutableListOf<String>())
        writer.close()

        writer.enqueue { written += "a" }

        assertTrue(written.isEmpty())
    }
}
