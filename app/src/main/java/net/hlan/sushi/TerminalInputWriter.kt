package net.hlan.sushi

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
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
 * and a Play typed in after connecting, because the user can already be typing by then.
 */
class TerminalInputWriter {

    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "terminal-input").apply { isDaemon = true }
    }

    /**
     * Queues [write] behind everything queued before it. A write that throws does not stop the
     * ones after it, and one queued after [close] is dropped.
     */
    fun enqueue(write: () -> Unit) {
        try {
            executor.execute { runCatching(write) }
        } catch (_: RejectedExecutionException) {
            // Closed: the terminal is gone, and so is anything that could take the input.
        }
    }

    /** Drops what is still queued and takes nothing more. */
    fun close() {
        executor.shutdownNow()
    }
}
