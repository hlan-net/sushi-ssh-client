package net.hlan.sushi.terminal

import net.hlan.sushi.SshCommandResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class OrderedInputSenderTest {

    private var sender: OrderedInputSender? = null

    @After
    fun tearDown() {
        sender?.close()
    }

    /**
     * The first write is held up, as on a slow network, while the rest are submitted behind it.
     * A thread per write would let the later ones finish first.
     */
    @Test
    fun inputArrivesInTheOrderItWasSubmitted_evenWhenAnEarlyWriteIsSlow() {
        val sent = Collections.synchronizedList(mutableListOf<String>())
        val firstMayFinish = CountDownLatch(1)
        val allSent = CountDownLatch(4)
        val ordered = OrderedInputSender(
            send = { input ->
                if (input == "l") firstMayFinish.await(5, TimeUnit.SECONDS)
                sent += input
                allSent.countDown()
                SshCommandResult(true, null, "")
            },
            onFailure = {},
        ).also { sender = it }

        ordered.submit("l")
        ordered.submit("s")
        ordered.submit(" -l")
        ordered.submit("\r")
        firstMayFinish.countDown()

        assertTrue(allSent.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("l", "s", " -l", "\r"), sent)
    }

    @Test
    fun failedWrite_isReportedAndDoesNotStopTheOnesBehindIt() {
        val failures = Collections.synchronizedList(mutableListOf<String>())
        val sent = Collections.synchronizedList(mutableListOf<String>())
        val done = CountDownLatch(2)
        val ordered = OrderedInputSender(
            send = { input ->
                if (input == "a") {
                    SshCommandResult(false, null, "Write failed")
                } else {
                    sent += input
                    done.countDown()
                    SshCommandResult(true, null, "")
                }
            },
            onFailure = {
                failures += it
                done.countDown()
            },
        ).also { sender = it }

        ordered.submit("a")
        ordered.submit("b")

        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("Write failed"), failures)
        assertEquals(listOf("b"), sent)
    }

    @Test
    fun aWriteThatThrows_isReportedAsAFailure() {
        val failures = Collections.synchronizedList(mutableListOf<String>())
        val reported = CountDownLatch(1)
        val ordered = OrderedInputSender(
            send = { throw IllegalStateException("channel closed") },
            onFailure = {
                failures += it
                reported.countDown()
            },
        ).also { sender = it }

        ordered.submit("x")

        assertTrue(reported.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("channel closed"), failures)
    }

    @Test
    fun emptyInputAndInputAfterClose_areNotSent() {
        val sent = Collections.synchronizedList(mutableListOf<String>())
        val ordered = OrderedInputSender(
            send = { input ->
                sent += input
                SshCommandResult(true, null, "")
            },
            onFailure = {},
        ).also { sender = it }

        ordered.submit("")
        ordered.close()
        ordered.submit("late")

        Thread.sleep(100)
        assertTrue(sent.isEmpty())
    }
}
