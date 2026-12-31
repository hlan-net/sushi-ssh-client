package net.hlan.sushi.terminal

import net.hlan.sushi.SshCommandResult
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Sends terminal input off the main thread, strictly in the order it was typed.
 *
 * One worker thread, so a write that blocks on the network holds back the writes behind it
 * instead of being overtaken by them — which is what a thread per keystroke allowed.
 *
 * @param send writes one piece of input to the session and reports whether it got there.
 * @param onFailure receives the message of a write that failed, on the worker thread.
 */
class OrderedInputSender(
    private val send: (String) -> SshCommandResult,
    private val onFailure: (String) -> Unit,
) {
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "TerminalInput").apply { isDaemon = true }
    }

    fun submit(input: String) {
        if (input.isEmpty()) return
        // close() can run between any check here and the hand-over, so the rejection itself is
        // what says the sender is closed.
        runCatching {
            worker.execute {
                val result = runCatching { send(input) }
                    .getOrElse { SshCommandResult(false, null, it.message.orEmpty()) }
                if (!result.success) onFailure(result.message)
            }
        }
    }

    /** Drops input that has not been sent yet; input being written is not interrupted. */
    fun close() {
        worker.shutdownNow()
    }
}
