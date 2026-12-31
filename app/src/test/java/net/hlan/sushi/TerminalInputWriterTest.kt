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

    // --- write: for callers off the UI thread that need the result ---

    @Test
    fun write_returnsWhatTheWriteReturned() {
        assertEquals("sent", writer.write("not sent") { "sent" })
    }

    /** A Play typed from another screen must wait for the keys already on their way. */
    @Test
    fun write_takesItsTurnBehindQueuedInput() {
        val written = Collections.synchronizedList(mutableListOf<String>())
        val releaseFirstWrite = CountDownLatch(1)
        writer.enqueue {
            releaseFirstWrite.await(5, TimeUnit.SECONDS)
            written += "typed"
        }
        val playSent = CountDownLatch(1)
        val play = Thread {
            writer.write(Unit) { written += "play" }
            playSent.countDown()
        }.apply { start() }

        // The Play is parked behind the held write: nothing may have been written yet.
        Thread.sleep(100)
        assertTrue(written.isEmpty())
        releaseFirstWrite.countDown()
        assertTrue(playSent.await(5, TimeUnit.SECONDS))
        play.join()

        assertEquals(listOf("typed", "play"), written)
    }

    @Test
    fun write_thatThrows_returnsTheFallback() {
        assertEquals("not sent", writer.write("not sent") { error("connection reset") })
    }

    @Test
    fun write_afterClose_returnsTheFallback() {
        writer.close()

        assertEquals("not sent", writer.write("not sent") { "sent" })
    }

    /** Closing the terminal must not leave a Play waiting for a turn that never comes. */
    @Test
    fun close_releasesAWriteStillWaitingForItsTurn() {
        val firstWriteStarted = CountDownLatch(1)
        val neverReleased = CountDownLatch(1)
        writer.enqueue {
            firstWriteStarted.countDown()
            neverReleased.await()
        }
        assertTrue(firstWriteStarted.await(5, TimeUnit.SECONDS))
        val result = Collections.synchronizedList(mutableListOf<String>())
        val waiter = Thread { result += writer.write("not sent") { "sent" } }.apply { start() }
        Thread.sleep(100)

        writer.close()
        waiter.join(5_000)

        assertEquals(listOf("not sent"), result)
    }

    /** The startup command and a Play run on the writer's thread; waiting there would deadlock. */
    @Test
    fun write_fromTheWritersOwnThread_runsInPlace() {
        val result = Collections.synchronizedList(mutableListOf<String>())

        writer.enqueue { result += writer.write("not sent") { "sent" } }
        awaitQueueDrained()

        assertEquals(listOf("sent"), result)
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
