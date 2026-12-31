package net.hlan.sushi

import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException

/**
 * Writes terminal input to the shell in the order it was typed.
 *
 * Each keystroke used to get a thread of its own, and nothing orders the first writes of
 * separate threads: Enter pressed right after the last character could reach the server before
 * it, running the command without its ending. Here one thread drains one queue, so a write
 * starts only after the one before it has finished — and the caller still never blocks, which
 * matters because the caller is the UI thread and a write can wait on the network.
 *
 * Everything that goes to the shell's input belongs on this queue: control keys, because
 * Ctrl+C sent around it could overtake the text typed just before it, and the startup command
 * and a Play typed in after connecting, because the user can already be typing by then. Code
 * outside the terminal screen reaches the same queue through [QueuedTerminalBackend].
 */
class TerminalInputWriter {

    @Volatile
    private var writerThread: Thread? = null

    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "terminal-input").apply {
            isDaemon = true
            writerThread = this
        }
    }

    /**
     * Queues [write] behind everything queued before it and returns at once. A write that
     * throws does not stop the ones after it, and one queued after [close] is dropped.
     */
    fun enqueue(write: () -> Unit) {
        try {
            executor.execute { runCatching(write) }
        } catch (_: RejectedExecutionException) {
            // Closed: the terminal is gone, and so is anything that could take the input.
        }
    }

    /**
     * Queues [write] like [enqueue] and waits for its result — for a caller on a background
     * thread that needs to know whether its input was sent. Returns [ifNotWritten] when the
     * write never ran or failed: the writer was closed before its turn came, or it threw.
     *
     * Called from the writer's own thread it runs [write] in place; waiting there for a turn in
     * the queue would wait for itself.
     */
    fun <T> write(ifNotWritten: T, write: () -> T): T {
        if (Thread.currentThread() === writerThread) {
            return runCatching(write).getOrDefault(ifNotWritten)
        }
        val pending: Future<T> = try {
            executor.submit(Callable { write() })
        } catch (_: RejectedExecutionException) {
            return ifNotWritten
        }
        return try {
            pending.get()
        } catch (_: ExecutionException) {
            ifNotWritten
        } catch (_: CancellationException) {
            ifNotWritten
        }
    }

    /** Drops what is still queued, releases whoever waits on it in [write], takes nothing more. */
    fun close() {
        executor.shutdownNow().forEach { dropped -> (dropped as? Future<*>)?.cancel(false) }
    }
}
